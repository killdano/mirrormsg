package signalbridge

import (
	"fmt"
	"reflect"
	"testing"

	"github.com/google/uuid"
)

var (
	ann = uuid.MustParse("00000000-0000-4000-8000-00000000000a")
	ben = uuid.MustParse("00000000-0000-4000-8000-00000000000b")
	own = uuid.MustParse("00000000-0000-4000-8000-00000000000c")
)

func msgAt(sender uuid.UUID, ms uint64) *msgEntry {
	return &msgEntry{ID: messageID(sender, ms), TsMicros: int64(ms) * 1000, FromMe: sender == own, Sender: sender.String()}
}

func TestReadTargets(t *testing.T) {
	dm := []*msgEntry{msgAt(ann, 1), msgAt(own, 2), msgAt(ann, 3), msgAt(ann, 4), msgAt(ann, 5)}
	group := []*msgEntry{msgAt(ann, 1), msgAt(ben, 2), msgAt(ann, 3)}
	setup := &msgEntry{ID: "setup|7", TsMicros: 7000, Sender: setupSender}
	for _, c := range []struct {
		name  string
		msgs  []*msgEntry
		upTo  string
		since int64
		want  map[uuid.UUID][]uint64
		ts    int64
	}{
		{"no mark yet: their last run", dm, messageID(ann, 5), 0, map[uuid.UUID][]uint64{ann: {3, 4, 5}}, 5000},
		{"after a mark", dm, messageID(ann, 5), 4000, map[uuid.UUID][]uint64{ann: {5}}, 5000},
		{"nothing newer", dm, messageID(ann, 5), 5000, map[uuid.UUID][]uint64{}, 0},
		{"never past the one asked for", dm, messageID(ann, 4), 0, map[uuid.UUID][]uint64{ann: {3, 4}}, 4000},
		{"our own newest message", []*msgEntry{msgAt(ann, 1), msgAt(own, 2)}, messageID(own, 2), 0, map[uuid.UUID][]uint64{ann: {1}}, 1000},
		{"each sender of a group", group, messageID(ann, 3), 0, map[uuid.UUID][]uint64{ann: {1, 3}, ben: {2}}, 3000},
		{"an id that isn't stored", dm, "x", 4000, map[uuid.UUID][]uint64{ann: {5}}, 5000},
		{"a setup message", []*msgEntry{setup}, setup.ID, 0, map[uuid.UUID][]uint64{}, 0},
		{"an empty chat", nil, "x", 0, map[uuid.UUID][]uint64{}, 0},
	} {
		got, ts := readTargets(c.msgs, c.upTo, c.since)
		if !reflect.DeepEqual(got, c.want) || ts != c.ts {
			t.Errorf("%s: got %v up to %d", c.name, got, ts)
		}
	}
}

func TestReadTargetsIsCapped(t *testing.T) {
	var msgs []*msgEntry
	for i := uint64(1); i <= 1000; i++ {
		msgs = append(msgs, msgAt(ann, i))
	}
	for since, want := range map[int64]int{0: readMaxFirst, 1: readMax} {
		got, newest := readTargets(msgs, messageID(ann, 1000), since)
		if len(got[ann]) != want || got[ann][want-1] != 1000 || newest != 1_000_000 {
			t.Errorf("since %d: %d messages up to %d", since, len(got[ann]), newest)
		}
	}
}

func TestReadSyncNamesEveryMessage(t *testing.T) {
	seen := map[string]bool{}
	for _, r := range readSync(map[uuid.UUID][]uint64{ann: {1, 3}, ben: {2}}).GetSyncMessage().GetRead() {
		seen[fmt.Sprint(r.GetSenderAci() == ann.String(), r.GetTimestamp())] = true
	}
	if want := map[string]bool{"true 1": true, "true 3": true, "false 2": true}; !reflect.DeepEqual(seen, want) {
		t.Errorf("got %v", seen)
	}
}

func TestMarkThreadReadWithoutSignal(t *testing.T) {
	b := &Bridge{chats: map[string]*chatEntry{}}
	if _, err := b.MarkThreadRead("someone", "x"); err == nil {
		t.Error("a mark with no connection has to fail, so the phone tries it again")
	}
	if _, err := b.MarkThreadRead(setupChatID, "x"); err != nil {
		t.Error("the setup chat has nothing to mark:", err)
	}
}
