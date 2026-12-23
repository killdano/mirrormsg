package mirrorbridge

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"testing"

	"github.com/google/uuid"
	"go.mau.fi/mautrix-gmessages/pkg/libgm"
	"go.mau.fi/mautrix-gmessages/pkg/libgm/events"
	"go.mau.fi/mautrix-gmessages/pkg/libgm/gmproto"
)

type testPairer struct {
	t                             *testing.T
	startErr, retryErr, finishErr error
	poll                          context.Context
	session                       libgm.PairingSession
	steps                         []string
}

func (p *testPairer) StartGaiaPairing(ctx, poll context.Context, check *libgm.BotGuardToken) (string, *libgm.PairingSession, error) {
	p.poll = poll
	err := p.startErr
	if check == nil {
		p.steps = append(p.steps, "start")
	} else {
		if check.Token.GetIsRetry() != 1 {
			p.t.Fatal("missing retry flag")
		}
		p.steps = append(p.steps, "retry")
		err = p.retryErr
	}
	if err != nil {
		return "", nil, err
	}
	return "🍎", &p.session, nil
}

func (p *testPairer) FinishGaiaPairing(ctx context.Context, session *libgm.PairingSession) (string, error) {
	if p.poll.Err() != nil || session != &p.session {
		p.t.Fatal("lost pairing session")
	}
	p.steps = append(p.steps, "finish")
	return "", p.finishErr
}

func TestGooglePairing(t *testing.T) {
	challenge := fmt.Errorf("start: %w", events.ErrAttestationRequired)
	if googleErrorCode(challenge) != 49 {
		t.Fatal("missing typed Google code")
	}
	for _, c := range []struct {
		name                 string
		start, retry, finish error
		steps                string
		want                 error
	}{
		{"ordinary", nil, nil, nil, "start show finish", nil},
		{"verified", challenge, nil, nil, "start verify retry show finish", nil},
		{"denied", events.ErrCallerNoPermission, nil, nil, "start", events.ErrCallerNoPermission},
		{"declined", challenge, challenge, nil, "start verify retry", challenge},
		{"unavailable", challenge, nil, nil, "start verify", challenge},
		{"cancel", challenge, nil, nil, "start verify", context.Canceled},
		{"wrong emoji", challenge, nil, libgm.ErrIncorrectEmoji, "start verify retry show finish", libgm.ErrIncorrectEmoji},
		{"expired", nil, nil, libgm.ErrPairingTimeout, "start show finish", libgm.ErrPairingTimeout},
		{"no retry at finish", nil, nil, challenge, "start show finish", challenge},
	} {
		t.Run(c.name, func(t *testing.T) {
			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			p := &testPairer{t: t, startErr: c.start, retryErr: c.retry, finishErr: c.finish}
			_, err := pairGoogle(ctx, p, func() *libgm.BotGuardToken {
				p.steps = append(p.steps, "verify")
				if c.name == "unavailable" {
					return nil
				}
				if c.name == "cancel" {
					cancel()
				}
				return &libgm.BotGuardToken{Token: &gmproto.BotGuardToken{}}
			}, func(emoji string) {
				if emoji != "🍎" {
					t.Fatal("wrong emoji")
				}
				p.steps = append(p.steps, "show")
			})
			if !errors.Is(err, c.want) || strings.Join(p.steps, " ") != c.steps {
				t.Fatalf("steps %v, error %v", p.steps, err)
			}
			if p.poll.Err() == nil {
				t.Fatal("left pairing poll running")
			}
		})
	}
}

type googleTestSink struct{ kind, payload string }

func (s *googleTestSink) OnEvent(kind, payload string) { s.kind, s.payload = kind, payload }

func TestGoogleSessionRestoreAndMessage(t *testing.T) {
	b, err := NewBridge("", nil)
	if err != nil {
		t.Fatal(err)
	}
	defer b.Disconnect()
	ad := b.client.AuthData
	ad.Browser = &gmproto.Device{}
	ad.Mobile = &gmproto.Device{}
	ad.DestRegID = uuid.New()
	ad.PairingID = uuid.New()
	ad.SetCookies(map[string]string{"test": "unused"})
	data, err := b.ExportSession()
	if err != nil {
		t.Fatal(err)
	}
	sink := &googleTestSink{}
	restored, err := NewBridge(data, sink)
	if err != nil {
		t.Fatal(err)
	}
	defer restored.Disconnect()
	if !restored.IsLoggedIn() || restored.client.AuthData.PairingID != ad.PairingID || restored.client.AuthData.DestRegID != ad.DestRegID {
		t.Fatal("paired session did not round-trip")
	}
	restored.handleEvent(&libgm.WrappedMessage{Message: &gmproto.Message{MessageID: "item", ConversationID: "chat"}})
	var message map[string]any
	if sink.kind != "MESSAGE" || json.Unmarshal([]byte(sink.payload), &message) != nil || message["messageID"] != "item" || message["conversationID"] != "chat" {
		t.Fatal("missing live message IDs")
	}
}

func TestPairingLogFiltersPrivateFields(t *testing.T) {
	sink := &googleTestSink{}
	tap := &pairTap{sink: sink}
	tap.on.Store(true)
	_, _ = tap.Write([]byte(`{"message":"request","error":"private","devices":["private"],"statusCode":403,"user_agent":"private","sleep_seconds":"private"}`))
	if sink.kind != "PAIR_LOG" || strings.Contains(sink.payload, "private") || !strings.Contains(sink.payload, `"statusCode":403`) || !strings.Contains(sink.payload, `"devices":1`) {
		t.Fatal("unsafe or incomplete pairing log")
	}
}
