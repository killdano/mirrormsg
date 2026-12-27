package fbmessagebridge

import (
	"testing"

	"go.mau.fi/whatsmeow/types/events"
)

func TestEncryptedDisconnect(t *testing.T) {
	sink := &recSink{}
	b := &Bridge{sink: sink}
	b.e2eeHandler(&events.Disconnected{PingsSent: 2, PingsAnswered: 1, ReadError: "eof"})
	got := sink.of("FBE2EE")
	if len(got) != 1 || got[0] != `{"step":"event","type":"*events.Disconnected","pingsSent":2,"pingsAnswered":1,"readError":"eof"}` {
		t.Fatalf("unexpected disconnect: %v", got)
	}
}
