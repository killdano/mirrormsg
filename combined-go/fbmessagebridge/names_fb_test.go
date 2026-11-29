package fbmessagebridge

import (
	"context"
	"strings"
	"sync"
	"testing"
	"time"

	"go.mau.fi/mautrix-meta/pkg/messagix/table"
)

// recSink records the events a bridge emits.
type recSink struct {
	mu     sync.Mutex
	events []string
}

func (r *recSink) OnEvent(eventType, jsonPayload string) {
	r.mu.Lock()
	r.events = append(r.events, eventType+" "+jsonPayload)
	r.mu.Unlock()
}

// of lists the payloads of the events of one type.
func (r *recSink) of(eventType string) []string {
	r.mu.Lock()
	defer r.mu.Unlock()
	var out []string
	for _, e := range r.events {
		if p, ok := strings.CutPrefix(e, eventType+" "); ok {
			out = append(out, p)
		}
	}
	return out
}

// newNamesBridge is a bridge with no connection: an ask for a person's row
// can't go out, so nothing reaches the network.
func newNamesBridge(t *testing.T) (*Bridge, *recSink) {
	t.Helper()
	wait := fbNameWait
	fbNameWait = time.Millisecond
	ctx, cancel := context.WithCancel(context.Background())
	t.Cleanup(func() {
		cancel()
		fbNameWait = wait
	})
	s := &recSink{}
	return &Bridge{
		sink:           s,
		ctx:            ctx,
		cancel:         cancel,
		threadActivity: make(map[int64]int64),
		imgURLs:        make(map[string]fbImg),
		vidURLs:        make(map[string]fbVid),
		audURLs:        make(map[string]fbAud),
		contactNames:   make(map[int64]string),
		reactions:      make(map[string]map[int64]string),
		midStamp:       make(map[string]string),
		e2eeStampID:    make(map[string]string),
		bfCollectors:   make(map[int64]*fbBackfill),
		oldestSeen:     make(map[int64]fbAnchor),
	}, s
}

// askingDone waits for the asking goroutine to end.
func askingDone(t *testing.T, b *Bridge) {
	t.Helper()
	for i := 0; i < 500; i++ {
		b.contactMu.Lock()
		running := b.nameRunning
		b.contactMu.Unlock()
		if !running {
			return
		}
		time.Sleep(2 * time.Millisecond)
	}
	t.Fatal("the asking never ended")
}

func contactRow(id int64, name string) *table.LSTable {
	return &table.LSTable{LSVerifyContactRowExists: []*table.LSVerifyContactRowExists{{ContactId: id, Name: name}}}
}

func TestFbRealName(t *testing.T) {
	for in, want := range map[string]string{
		"username": "", "-": "", "": "", "  ": "",
		"Ann": "Ann", " Ann B ": "Ann B", "usernames": "usernames",
	} {
		if got := fbRealName(in); got != want {
			t.Errorf("fbRealName(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestDmNameKnownPerson(t *testing.T) {
	b, s := newNamesBridge(t)
	b.harvestContacts(contactRow(1001, "Ann"))
	if got := b.dmName(1001); got != "Ann" {
		t.Fatalf("dmName = %q, want Ann", got)
	}
	if len(b.unnamed) != 0 || len(b.nameQueue) != 0 || b.nameRunning {
		t.Fatalf("a known person is remembered or asked for: unnamed=%v queue=%v", b.unnamed, b.nameQueue)
	}
	if n := s.of("THREADNAME"); len(n) != 0 {
		t.Fatalf("THREADNAME for a chat sent named: %v", n)
	}
}

func TestUnnamedChatNamedByLaterRow(t *testing.T) {
	b, s := newNamesBridge(t)
	if got := b.dmName(1001); got != "" {
		t.Fatalf("dmName of an unknown person = %q", got)
	}
	askingDone(t, b)
	// No connection: the ask didn't go out, so the person may be asked again.
	if _, asked := b.nameAsked[1001]; asked {
		t.Fatal("an ask that couldn't go out still counts")
	}
	// A row naming someone else names nothing.
	b.harvestContacts(contactRow(2002, "Bo"))
	if n := s.of("THREADNAME"); len(n) != 0 {
		t.Fatalf("THREADNAME for a chat that wasn't waiting: %v", n)
	}
	b.harvestContacts(contactRow(1001, "Ann"))
	n := s.of("THREADNAME")
	if len(n) != 1 || n[0] != `{"threadKey":1001,"threadName":"Ann"}` {
		t.Fatalf("THREADNAME = %v", n)
	}
	// Named once: the next row for them sends nothing more.
	b.harvestContacts(contactRow(1001, "Ann"))
	if n := s.of("THREADNAME"); len(n) != 1 {
		t.Fatalf("THREADNAME sent again: %v", n)
	}
}

func TestFirstNameWhenNoFullName(t *testing.T) {
	b, s := newNamesBridge(t)
	b.dmName(1001)
	askingDone(t, b)
	b.harvestContacts(&table.LSTable{LSDeleteThenInsertContact: []*table.LSDeleteThenInsertContact{{Id: 1001, FirstName: "Ann"}}})
	if n := s.of("THREADNAME"); len(n) != 1 || !strings.Contains(n[0], `"threadName":"Ann"`) {
		t.Fatalf("THREADNAME = %v", n)
	}
}

func TestAskedAtMostOnceInAWhile(t *testing.T) {
	b, _ := newNamesBridge(t)
	b.contactMu.Lock()
	b.nameRunning = true // hold the asking so the queue can be read
	b.contactMu.Unlock()
	b.askNames(1001, 1002)
	b.askNames(1001)
	if len(b.nameQueue) != 2 {
		t.Fatalf("queue = %v, want each person once", b.nameQueue)
	}
	b.forgetAsked([]int64{1001})
	b.askNames(1001)
	if len(b.nameQueue) != 3 {
		t.Fatalf("queue = %v, want 1001 again after it was forgotten", b.nameQueue)
	}
}

// A 1:1 thread row whose person's row comes in a later delta: the chat goes
// unnamed first, then THREADNAME names it.
func TestThreadRowBeforePersonRow(t *testing.T) {
	b, s := newNamesBridge(t)
	b.emitTableDeltas(&table.LSTable{LSDeleteThenInsertThread: []*table.LSDeleteThenInsertThread{
		{ThreadKey: 1001, ThreadType: table.ONE_TO_ONE, Snippet: "hi", LastActivityTimestampMs: 5},
		{ThreadKey: 3003, ThreadType: table.GROUP_THREAD, ThreadName: "Club", LastActivityTimestampMs: 6},
	}}, false)
	c := s.of("CONVERSATION")
	if len(c) != 2 || !strings.Contains(c[0], `"threadName":""`) || !strings.Contains(c[1], `"threadName":"Club"`) {
		t.Fatalf("CONVERSATION = %v", c)
	}
	askingDone(t, b)
	if _, waiting := b.unnamed[3003]; waiting {
		t.Fatal("a group is waiting for a person's name")
	}
	b.emitTableDeltas(contactRow(1001, "Ann"), false)
	if n := s.of("THREADNAME"); len(n) != 1 || n[0] != `{"threadKey":1001,"threadName":"Ann"}` {
		t.Fatalf("THREADNAME = %v", n)
	}
}

// The thread row and the person's row in one delta: named at once.
func TestThreadRowWithPersonRow(t *testing.T) {
	b, s := newNamesBridge(t)
	tbl := contactRow(1001, "Ann")
	tbl.LSDeleteThenInsertThread = []*table.LSDeleteThenInsertThread{
		{ThreadKey: 1001, ThreadType: table.ENCRYPTED_OVER_WA_ONE_TO_ONE, LastActivityTimestampMs: 5},
	}
	b.emitTableDeltas(tbl, false)
	c := s.of("CONVERSATION")
	if len(c) != 1 || !strings.Contains(c[0], `"threadName":"Ann"`) {
		t.Fatalf("CONVERSATION = %v", c)
	}
	if n := s.of("THREADNAME"); len(n) != 0 {
		t.Fatalf("THREADNAME for a chat sent named: %v", n)
	}
}
