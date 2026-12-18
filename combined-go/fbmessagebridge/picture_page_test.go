package fbmessagebridge

import (
	"strings"
	"testing"

	"go.mau.fi/mautrix-meta/pkg/messagix/table"
)

func TestPicturePageRestoresAlbumWithoutConsumingLiveMessages(t *testing.T) {
	b, sink := newNamesBridge(t)
	page := newFbBackfill(1)
	page.picturesOnly = true
	b.bfCollectors[1] = page
	if b.HasCookiePicture("mid.album") {
		t.Fatal("empty bridge unexpectedly has a picture")
	}
	b.emitTableDeltas(&table.LSTable{
		LSUpsertMessage: []*table.LSUpsertMessage{{ThreadKey: 1, MessageId: "mid.album"}},
		LSInsertMessage: []*table.LSInsertMessage{{ThreadKey: 1, MessageId: "mid.live"}},
		LSInsertBlobAttachment: []*table.LSInsertBlobAttachment{
			{MessageId: "mid.album", AttachmentFbid: "a", AttachmentMimeType: "image/jpeg", PreviewUrl: "https://example.invalid/a"},
			{MessageId: "mid.album", AttachmentFbid: "b", AttachmentIndex: 1, AttachmentMimeType: "image/jpeg", PreviewUrl: "https://example.invalid/b"},
		},
		LSInsertNewMessageRange: []*table.LSInsertNewMessageRange{{ThreadKey: 1}},
	}, true)

	if !b.HasCookiePicture("mid.album") || !b.HasCookiePicture("mid.album#1") {
		t.Fatal("missing picture or album part after refresh")
	}
	events := sink.of("MESSAGE")
	if len(events) != 1 || !strings.Contains(events[0], "mid.live") {
		t.Fatalf("expected only the live insert, got %v", events)
	}
	select {
	case <-page.pageCh:
	default:
		t.Fatal("page did not wake the waiting picture request")
	}
}
