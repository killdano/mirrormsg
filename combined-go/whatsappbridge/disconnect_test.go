package whatsappbridge

import (
	"testing"

	"go.mau.fi/whatsmeow/types/events"
)

type disconnectSink struct{ tag, payload string }

func (s *disconnectSink) OnEvent(tag, payload string) { s.tag, s.payload = tag, payload }

func TestDisconnect(t *testing.T) {
	sink := &disconnectSink{}
	b := &Bridge{sink: sink}
	b.handleEvent(&events.Disconnected{CloseCode: 1001})
	if sink.tag != "EVENT" || sink.payload != `{"goType":"*events.Disconnected","pingsSent":0,"pingsAnswered":0,"closeCode":1001}` {
		t.Fatalf("unexpected disconnect: %+v", sink)
	}
}
