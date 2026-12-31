package mirrorbridge

import (
	"errors"
	"fmt"
	"net/http"
	"testing"

	"go.mau.fi/mautrix-gmessages/pkg/libgm/events"
	"go.mau.fi/mautrix-gmessages/pkg/libgm/gmproto"
)

// refusal is a permission refusal as libgm returns it from StartGaiaPairing.
func refusal(body string) error {
	return fmt.Errorf("failed to prepare gaia pairing: %w", events.RequestError{
		Data: &gmproto.ErrorResponse{Type: 7, Message: "The caller does not have permission"},
		HTTP: &events.HTTPError{Resp: &http.Response{StatusCode: 403}, Body: []byte(body)},
	})
}

func TestPairFailReasonPermission(t *testing.T) {
	const msg = `[7,"The caller does not have permission"`
	for _, c := range []struct {
		name, body, reason string
		code               int64
	}{
		{"attestation", msg + `,[["` + tachyonErrorType + `",[49]]]]`, "attestation_required", 49},
		{"code as a string", msg + `,[["` + tachyonErrorType + `",["49"]]]]`, "attestation_required", 49},
		{"after another detail", msg + `,[["other",[49]],["` + tachyonErrorType + `",[49]]]]`, "attestation_required", 49},
		{"another code", msg + `,[["` + tachyonErrorType + `",[1]]]]`, "no_permission", 1},
		{"another class", msg + `,[["other",[49]]]]`, "no_permission", 0},
		{"no code", msg + `,[["` + tachyonErrorType + `"]]]`, "no_permission", 0},
		{"no details", msg + `]`, "no_permission", 0},
		{"null details", msg + `,null]`, "no_permission", 0},
		{"not JSON", "\x08\x07", "no_permission", 0},
		{"empty", "", "no_permission", 0},
	} {
		err := refusal(c.body)
		if got := googleErrorCode(err); got != c.code {
			t.Errorf("%s: code %d, want %d", c.name, got, c.code)
		}
		if got := pairFailReason(err); got != c.reason {
			t.Errorf("%s: reason %q, want %q", c.name, got, c.reason)
		}
	}
	if got := googleErrorCode(errors.New("something else")); got != 0 {
		t.Errorf("plain error: code %d, want 0", got)
	}
}
