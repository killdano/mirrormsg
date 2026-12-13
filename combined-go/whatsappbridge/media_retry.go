package whatsappbridge

import (
	"encoding/base64"
	"errors"
	"time"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/proto/waMmsRetry"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
	"google.golang.org/protobuf/proto"
)

const mediaRest = 10 * time.Minute
const maxMediaFailures = 64

type mediaFailure struct {
	handle string
	until  time.Time
	err    error
	// The receipt answers asynchronously. Later watch requests use the updated
	// handle even if the original request has already returned.
	message   whatsmeow.DownloadableMessage
	chat      types.JID
	updated   chan struct{}
	refreshed whatsmeow.DownloadableMessage
}

func expiredAttachment(err error) bool {
	return errors.Is(err, whatsmeow.ErrMediaDownloadFailedWith403) ||
		errors.Is(err, whatsmeow.ErrMediaDownloadFailedWith404) ||
		errors.Is(err, whatsmeow.ErrMediaDownloadFailedWith410)
}

// Old handles contain no routing information. The persisted message row does.
func (b *Bridge) mediaSource(id string) *types.MessageInfo {
	b.chatsMu.Lock()
	defer b.chatsMu.Unlock()
	for _, chat := range b.chats {
		for _, row := range chat.Messages {
			if row == nil || row.ID != id {
				continue
			}
			jid, err := types.ParseJID(chat.JID)
			if err != nil || jid.IsEmpty() {
				return nil
			}
			sender, _ := types.ParseJID(row.Sender)
			group := jid.Server == types.GroupServer || jid.Server == types.BroadcastServer
			if group && sender.IsEmpty() {
				return nil
			}
			return &types.MessageInfo{ID: id, MessageSource: types.MessageSource{
				Chat: jid, Sender: sender, IsFromMe: row.FromMe, IsGroup: group,
			}}
		}
	}
	return nil
}

func (b *Bridge) downloadAttachment(id, key, handle string, msg whatsmeow.DownloadableMessage) ([]byte, error) {
	b.imgMu.Lock()
	last := b.mediaFailures[key]
	b.imgMu.Unlock()
	if last != nil && last.handle == handle && time.Now().Before(last.until) {
		return nil, last.err
	}

	data, err := b.client.Download(b.ctx, msg)
	if !expiredAttachment(err) {
		return data, err
	}

	info := b.mediaSource(id)
	now := time.Now()
	b.imgMu.Lock()
	if b.imgStore[key] != handle {
		b.imgMu.Unlock()
		return nil, err
	}
	last = b.mediaFailures[key]
	active := last != nil && now.Before(last.until)
	if active && last.handle == handle {
		b.imgMu.Unlock()
		return nil, err
	}
	if b.mediaFailures == nil {
		b.mediaFailures = make(map[string]*mediaFailure)
	}
	if len(b.mediaFailures) >= maxMediaFailures && last == nil {
		var oldestKey string
		var oldest time.Time
		for k, f := range b.mediaFailures {
			if oldest.IsZero() || f.until.Before(oldest) {
				oldestKey, oldest = k, f.until
			}
		}
		delete(b.mediaFailures, oldestKey)
	}
	f := &mediaFailure{handle: handle, until: now.Add(mediaRest), err: err}
	if info != nil && !active {
		f.message, f.chat, f.updated = msg, info.Chat, make(chan struct{})
	}
	b.mediaFailures[key] = f
	b.imgMu.Unlock()
	if f.updated == nil {
		return nil, err
	}
	if sendErr := b.client.SendMediaRetryReceipt(b.ctx, info, msg.GetMediaKey()); sendErr != nil {
		return nil, err
	}
	select {
	case <-f.updated:
		if f.refreshed != nil {
			return b.client.Download(b.ctx, f.refreshed)
		}
	case <-time.After(3 * time.Second):
	case <-b.ctx.Done():
	}
	return nil, err
}

// Only replace the handle that triggered the receipt. A concurrent history
// update can already have installed a newer one. Download prefers URL over
// DirectPath, so the stale URL must be cleared as well.
func (b *Bridge) mediaRetry(e *events.MediaRetry) {
	b.imgMu.Lock()
	for _, key := range []string{e.MessageID, videoKey(e.MessageID), audioKey(e.MessageID)} {
		f := b.mediaFailures[key]
		if f == nil || f.message == nil || f.chat != e.ChatID || b.imgStore[key] != f.handle {
			continue
		}
		reply, err := whatsmeow.DecryptMediaRetryNotification(e, f.message.GetMediaKey())
		if err != nil || reply.GetResult() != waMmsRetry.MediaRetryNotification_SUCCESS || reply.GetDirectPath() == "" {
			continue
		}
		m := proto.Clone(f.message.(proto.Message))
		switch v := m.(type) {
		case *waE2E.ImageMessage:
			v.URL, v.DirectPath = nil, reply.DirectPath
		case *waE2E.VideoMessage:
			v.URL, v.DirectPath = nil, reply.DirectPath
		case *waE2E.AudioMessage:
			v.URL, v.DirectPath = nil, reply.DirectPath
		default:
			continue
		}
		raw, err := proto.Marshal(m)
		if err != nil {
			continue
		}
		b.imgStore[key] = base64.StdEncoding.EncodeToString(raw)
		f.message = nil
		f.refreshed = m.(whatsmeow.DownloadableMessage)
		close(f.updated)
		b.imgMu.Unlock()
		b.saveImages()
		return
	}
	b.imgMu.Unlock()
}
