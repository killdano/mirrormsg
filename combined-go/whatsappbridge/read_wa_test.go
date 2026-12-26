package whatsappbridge

import (
	"reflect"
	"testing"

	"go.mau.fi/whatsmeow/types"
)

func TestReadRunCoversEveryUnreadMessage(t *testing.T) {
	const sec = int64(1_000_000)
	them := func(id string, at int64) *msgEntry { return &msgEntry{ID: id, TsMicros: at * sec} }
	me := func(id string, at int64) *msgEntry { return &msgEntry{ID: id, TsMicros: at * sec, FromMe: true} }
	dm := []*msgEntry{them("1", 1), me("2", 2), them("3", 3), them("4", 4), them("5", 5)}
	for _, c := range []struct {
		name  string
		msgs  []*msgEntry
		upTo  string
		since int64
		want  []types.MessageID
		ts    int64
	}{
		{"no mark yet: their last run", dm, "5", 0, []types.MessageID{"3", "4", "5"}, 5},
		{"after a mark", dm, "5", 5 * sec, []types.MessageID{"5"}, 5},
		{"nothing newer", dm, "5", 6 * sec, nil, 0},
		{"never past the one asked for", dm, "4", 0, []types.MessageID{"3", "4"}, 4},
		{"our own newest message", []*msgEntry{them("1", 1), them("2", 2), me("3", 3)}, "3", 0, []types.MessageID{"1", "2"}, 2},
		{"an id that isn't stored", dm, "x", 0, []types.MessageID{"3", "4", "5"}, 5},
		{"an empty chat", nil, "5", 0, nil, 0},
	} {
		got, ts := readRun(c.msgs, c.upTo, c.since, false)
		if !reflect.DeepEqual(got[types.JID{}], c.want) || ts != c.ts*sec {
			t.Errorf("%s: got %v up to %d", c.name, got, ts/sec)
		}
	}
}

func TestReadRunNamesEachGroupSender(t *testing.T) {
	msgs := []*msgEntry{
		{ID: "1", TsMicros: 1, Sender: "111:4@s.whatsapp.net"},
		{ID: "2", TsMicros: 2, Sender: "222@lid"},
		{ID: "3", TsMicros: 3, Number: "111"},
		{ID: "4", TsMicros: 4}, // no sender known: can't be named
	}
	got, _ := readRun(msgs, "4", 0, true)
	want := map[types.JID][]types.MessageID{
		types.NewJID("111", types.DefaultUserServer): {"1", "3"},
		types.NewJID("222", types.HiddenUserServer):  {"2"},
	}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("got %v", got)
	}
}

func TestReadRunIsCapped(t *testing.T) {
	var msgs []*msgEntry
	for i := int64(1); i <= 1000; i++ {
		msgs = append(msgs, &msgEntry{ID: "m", TsMicros: i})
	}
	for since, want := range map[int64]int{0: readMaxFirst, 1: readMax} {
		if got, ts := readRun(msgs, "x", since, false); len(got[types.JID{}]) != want || ts != 1000 {
			t.Errorf("since %d: %d messages up to %d", since, len(got[types.JID{}]), ts)
		}
	}
}
