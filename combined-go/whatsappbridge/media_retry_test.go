package whatsappbridge

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"path/filepath"
	"testing"
	"time"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/proto/waMmsRetry"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
	"go.mau.fi/whatsmeow/util/gcmutil"
	"go.mau.fi/whatsmeow/util/hkdfutil"
	"google.golang.org/protobuf/proto"
)

func TestRestOnlyForExpiredDownloads(t *testing.T) {
	for _, err := range []error{whatsmeow.ErrMediaDownloadFailedWith403, whatsmeow.ErrMediaDownloadFailedWith404, whatsmeow.ErrMediaDownloadFailedWith410} {
		if !expiredAttachment(fmt.Errorf("download: %w", err)) {
			t.Fatalf("not classified: %v", err)
		}
	}
	if expiredAttachment(context.DeadlineExceeded) {
		t.Fatal("temporary failure classified as expired")
	}
	b := &Bridge{mediaFailures: map[string]*mediaFailure{"item": {handle: "old", until: time.Now().Add(time.Minute), err: whatsmeow.ErrMediaDownloadFailedWith403}}}
	if _, err := b.downloadAttachment("item", "item", "old", nil); !errors.Is(err, whatsmeow.ErrMediaDownloadFailedWith403) {
		t.Fatal(err)
	}
	// An expired cache entry or a changed handle gets as far as the client.
	if _, err := b.downloadAttachment("item", "item", "new", nil); !errors.Is(err, whatsmeow.ErrClientIsNil) {
		t.Fatal(err)
	}
	b.mediaFailures["item"].until = time.Now().Add(-time.Minute)
	if _, err := b.downloadAttachment("item", "item", "old", nil); !errors.Is(err, whatsmeow.ErrClientIsNil) {
		t.Fatal(err)
	}
}

func TestRetryReplacesOnlyTheCurrentHandle(t *testing.T) {
	const id = "item"
	chat := types.NewJID("chat", types.DefaultUserServer)
	mediaKey := bytes.Repeat([]byte{1}, 32)
	for _, tc := range []struct {
		key string
		msg whatsmeow.DownloadableMessage
	}{
		{id, &waE2E.ImageMessage{URL: proto.String("old"), MediaKey: mediaKey}},
		{videoKey(id), &waE2E.VideoMessage{URL: proto.String("old"), MediaKey: mediaKey}},
		{audioKey(id), &waE2E.AudioMessage{URL: proto.String("old"), MediaKey: mediaKey}},
	} {
		b := &Bridge{imgPath: filepath.Join(t.TempDir(), "images"), imgStore: make(map[string]string)}
		b.rememberImage(tc.key, tc.msg)
		f := &mediaFailure{handle: b.imgStore[tc.key], message: tc.msg, chat: chat, updated: make(chan struct{})}
		b.mediaFailures = map[string]*mediaFailure{tc.key: f}
		plain, err := proto.Marshal(&waMmsRetry.MediaRetryNotification{Result: waMmsRetry.MediaRetryNotification_SUCCESS.Enum(), DirectPath: proto.String("/new")})
		if err != nil {
			t.Fatal(err)
		}
		iv := bytes.Repeat([]byte{2}, 12)
		key := hkdfutil.SHA256(mediaKey, nil, []byte("WhatsApp Media Retry Notification"), 32)
		encrypted, err := gcmutil.Encrypt(key, iv, plain, []byte(id))
		if err != nil {
			t.Fatal(err)
		}
		e := &events.MediaRetry{MessageID: id, ChatID: types.NewJID("other", types.DefaultUserServer), IV: iv, Ciphertext: encrypted}
		b.mediaRetry(e)
		if f.refreshed != nil {
			t.Fatal("unrelated chat changed a handle")
		}
		e.ChatID = chat
		b.imgStore[tc.key] = "replacement"
		b.mediaRetry(e)
		if f.refreshed != nil {
			t.Fatal("stale receipt changed a replacement handle")
		}
		b.imgStore[tc.key] = f.handle
		b.mediaRetry(e)
		b.mediaRetry(e)
		select {
		case <-f.updated:
		default:
			t.Fatal("request was not woken")
		}
		if f.refreshed.GetDirectPath() != "/new" || f.refreshed.(interface{ GetURL() string }).GetURL() != "" {
			t.Fatal("stale download address")
		}
		stored := &Bridge{imgPath: b.imgPath}
		stored.loadImages()
		if stored.imgStore[tc.key] == f.handle || stored.imgStore[tc.key] != b.imgStore[tc.key] {
			t.Fatal("refreshed handle was not saved")
		}
	}
}
