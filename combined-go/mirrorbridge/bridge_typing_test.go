package mirrorbridge

import (
	"testing"

	"go.mau.fi/mautrix-gmessages/pkg/libgm/gmproto"
)

type typingSink struct{ kind, data string }

func (s *typingSink) OnEvent(eventType, jsonPayload string) {
	s.kind, s.data = eventType, jsonPayload
}

func TestTypingEvents(t *testing.T) {
	user := &gmproto.User{Number: "placeholder"}
	group := &gmproto.SomeKindOfGroupID{ConversationID: "chat-b"}
	for name, c := range map[string]struct {
		in   *gmproto.TypingData
		want string
	}{
		"started": {
			&gmproto.TypingData{ConversationID: "chat-a", User: user, Type: gmproto.TypingTypes_STARTED_TYPING},
			`{"conversationID":"chat-a","started":true}`,
		},
		"stopped": {
			&gmproto.TypingData{ConversationID: "chat-a", User: user},
			`{"conversationID":"chat-a","started":false}`,
		},
		"id in the other field": {
			&gmproto.TypingData{User: user, SomeKindOfGroupID: group},
			`{"conversationID":"chat-b","started":false}`,
		},
		"no id":   {&gmproto.TypingData{User: user}, `{"conversationID":"","started":false}`},
		"no data": {nil, `{"conversationID":"","started":false}`},
	} {
		sink := &typingSink{}
		(&Bridge{sink: sink}).handleEvent(c.in)
		if sink.kind != "TYPING" || sink.data != c.want {
			t.Errorf("%s: got %s %s, want TYPING %s", name, sink.kind, sink.data, c.want)
		}
	}
}
