package fbmessagebridge

import (
	"reflect"
	"testing"

	waTypes "go.mau.fi/whatsmeow/types"
)

func TestReadTargets(t *testing.T) {
	msgs := []fbReadMsg{
		{ID: "mid.$a", Ts: 10, Sender: "1"},
		{ID: "mid.$b", Ts: 30, Sender: "2"},
		{ID: "fb_5_20", Ts: 40, Sender: "1"},
		{ID: "700", Ts: 50, Sender: "1"},
		{ID: "701", Ts: 60, Sender: "2"},
		{ID: "702", Ts: 70},
	}
	mark, one := readTargets(msgs, true, false)
	if want := (map[waTypes.JID][]waTypes.MessageID{{}: {"700", "701", "702"}}); mark != 30 || !reflect.DeepEqual(one, want) {
		t.Errorf("1:1: %d %v", mark, one)
	}
	_, group := readTargets(msgs, true, true)
	want := map[waTypes.JID][]waTypes.MessageID{
		waTypes.NewJID("1", waTypes.MessengerServer): {"700"},
		waTypes.NewJID("2", waTypes.MessengerServer): {"701"},
	}
	if !reflect.DeepEqual(group, want) {
		t.Errorf("group: %v", group)
	}
	if mark, none := readTargets([]fbReadMsg{{ID: "mid.$a", Ts: 10}, {ID: "seed_5_20", Ts: 20}}, false, false); mark != 20 || len(none) != 0 {
		t.Errorf("ordinary chat: %d %v", mark, none)
	}
	if mark, none := readTargets(nil, false, false); mark != 0 || len(none) != 0 {
		t.Errorf("nothing: %d %v", mark, none)
	}
}
