package mirrorbridge

// Google-account (Gaia) pairing: start it, pick the phone, and report
// each step to the sink so the app's own log shows where a pairing stopped.

import (
	"context"
	"encoding/json"
	"errors"
	"strconv"
	"sync/atomic"
	"time"

	"go.mau.fi/mautrix-gmessages/pkg/libgm"
	"go.mau.fi/mautrix-gmessages/pkg/libgm/events"
)

// libgm's own log message when the Google account has several phones that
// could take the pairing (pair_google.go). VERIFY on a libgm bump: if the text
// changes, multiDevice just stays false.
const multiDeviceLogMsg = "Found multiple primary-looking devices for gaia pairing"

// GoogleVerification runs libgm's web login step in the signed-in WebView.
// Called on the pairing worker, never the UI thread. Return an empty string
// if the check fails or is cancelled. Neither argument belongs in the sink.
type GoogleVerification interface {
	Verify(script string) string
}

// StartGaiaPairing performs Google-account pairing. It BLOCKS until pairing
// completes or fails; Disconnect cancels it. Events, in order:
//   - PAIR_STEP {"step":"config","ok":bool,"signedIn":bool}: the web client's
//     config, fetched with the cookies (signedIn: it names a Google account).
//   - PAIR_LOG {"level","msg",...}: libgm's own log lines while pairing, with
//     only counts, timings, and versions kept (see pairTap).
//   - PAIR_EMOJI {"emoji"}: a phone answered; the user taps this emoji in
//     Google Messages.
//   - PAIR_FAILED {"reason","stage","multiDevice","googleCode"} when it returns
//     an error (reasons: pairFailReason; googleCode: googleErrorCode, 0 if none).
//
// On success the session is paired: call ExportSession to persist, then
// Connect. Requires SetCookies first.
func (b *Bridge) StartGaiaPairing(check GoogleVerification) error {
	// libgm logs the pairing's details through the context's logger.
	ctx := b.log.WithContext(b.ctx)
	b.tap.multi.Store(false)
	b.tap.on.Store(true)
	defer b.tap.on.Store(false)

	// mautrix-gmessages' own Google login fetches the config before pairing:
	// it gives this client the device id Google assigned the signed-in browser
	// (without it the pairing request goes out under an all-zero one) and
	// refreshes the cookies. If it fails, pair anyway, as before.
	if err := b.client.FetchConfig(ctx); err != nil {
		b.emit("PAIR_STEP", map[string]any{"step": "config", "ok": false})
	} else {
		b.emit("PAIR_STEP", map[string]any{"step": "config", "ok": true,
			"signedIn": b.client.Config.GetDeviceInfo().GetEmail() != ""})
	}

	stage, err := pairGoogle(ctx, b.client, func() *libgm.BotGuardToken {
		b.emit("PAIR_STEP", map[string]any{"step": "verification", "googleCode": googleCodeAttestationRequired})
		if check == nil {
			return nil
		}
		// Never propagate the page's error text or store the result in AuthData.
		result, parseErr := libgm.ParseBotGuardToken(check.Verify(libgm.BotGuardExtractJS))
		if parseErr != nil {
			return nil
		}
		return result
	}, func(emoji string) {
		b.emit("PAIR_EMOJI", map[string]string{"emoji": emoji})
	})
	if err != nil {
		b.emit("PAIR_FAILED", map[string]any{"reason": pairFailReason(err),
			"stage": stage, "multiDevice": b.tap.multi.Load(),
			"googleCode": googleErrorCode(err)})
	}
	return err
}

type googlePairer interface {
	StartGaiaPairing(context.Context, context.Context, *libgm.BotGuardToken) (string, *libgm.PairingSession, error)
	FinishGaiaPairing(context.Context, *libgm.PairingSession) (string, error)
}

// Only a request for verification at the start can cause a second sign-in.
// The pairing poll ends with the handshake. Connect starts the live poll.
func pairGoogle(ctx context.Context, client googlePairer, verify func() *libgm.BotGuardToken, show func(string)) (string, error) {
	poll, cancel := context.WithCancel(ctx)
	defer cancel()
	emoji, session, err := client.StartGaiaPairing(ctx, poll, nil)
	if ctx.Err() == nil && needsVerification(err) {
		proof := verify()
		if ctx.Err() != nil {
			return "verification", ctx.Err()
		}
		if proof == nil || proof.Token == nil {
			return "verification", err
		}
		// As in upstream's SubmitCookies, this is a response to a challenge.
		proof.Token.IsRetry = 1
		emoji, session, err = client.StartGaiaPairing(ctx, poll, proof)
	}
	if err != nil {
		return "start", err
	}
	if ctx.Err() == nil {
		show(emoji)
	}
	_, err = client.FinishGaiaPairing(ctx, session)
	return "confirm", err
}

func needsVerification(err error) bool {
	return errors.Is(err, events.ErrAttestationRequired) ||
		(errors.Is(err, events.ErrCallerNoPermission) && googleErrorCode(err) == googleCodeAttestationRequired)
}

// pairFailReason names why a pairing failed, for the app to explain it. The
// checks follow mautrix-gmessages' own login (pkg/connector/login.go).
func pairFailReason(err error) string {
	switch {
	case errors.Is(err, libgm.ErrNoCookies):
		return "no_cookies"
	case errors.Is(err, libgm.ErrNoDevicesFound):
		return "no_devices"
	case errors.Is(err, libgm.ErrPairingInitTimeout):
		return "phone_not_responding"
	case needsVerification(err):
		return "attestation_required"
	case errors.Is(err, events.ErrCallerNoPermission):
		return "no_permission"
	case errors.Is(err, libgm.ErrIncorrectEmoji):
		return "wrong_emoji"
	case errors.Is(err, libgm.ErrPairingCancelled):
		return "cancelled_on_phone"
	case errors.Is(err, libgm.ErrPairingTimeout):
		return "expired" // Google said the request timed out
	case errors.Is(err, context.Canceled):
		return "stopped" // Disconnect
	default:
		return "other"
	}
}

// googleCodeAttestationRequired is the detail code of a "caller does not have
// permission" refusal that means Google wants a client attestation with the
// sign-in. Without the code, the same refusal is about the account itself (some
// work, school and supervised accounts can't pair).
const googleCodeAttestationRequired = 49

const tachyonErrorType = "type.googleapis.com/google.internal.communications.instantmessaging.v1.TachyonError"

// googleErrorCode is the detail code Google put in the refusal err carries, or
// 0. Prefer libgm's typed response, retaining the raw fallback for older
// responses including string-encoded codes.
func googleErrorCode(err error) int64 {
	var re events.RequestError
	if !errors.As(err, &re) {
		return 0
	}
	for _, detail := range re.Data.GetClass() {
		if detail.GetClass() == tachyonErrorType && detail.GetTachyonError() != nil {
			return detail.GetTachyonError().GetCode()
		}
	}
	if re.HTTP == nil {
		return 0
	}
	var body []json.RawMessage
	if json.Unmarshal(re.HTTP.Body, &body) != nil || len(body) < 3 {
		return 0
	}
	var details [][]json.RawMessage
	if json.Unmarshal(body[2], &details) != nil {
		return 0
	}
	for _, d := range details {
		var class string
		var data []any
		if len(d) < 2 || json.Unmarshal(d[0], &class) != nil || class != tachyonErrorType ||
			json.Unmarshal(d[1], &data) != nil || len(data) == 0 {
			continue
		}
		switch code := data[0].(type) { // an int64 can be sent as a number or a string
		case float64:
			return int64(code)
		case string:
			n, _ := strconv.ParseInt(code, 10, 64)
			return n
		}
	}
	return 0
}

// SetPairingTarget picks which phone the next StartGaiaPairing asks when the
// Google account has more than one with Google Messages: 0 is the one seen
// most recently, 1 the next, and so on, wrapping round. With one phone it has
// no effect.
func (b *Bridge) SetPairingTarget(n int) {
	if n < 0 {
		n = 0
	}
	b.client.GaiaHackyDeviceSwitcher = n
}

// pairTap copies libgm's log lines to the sink as PAIR_LOG while a pairing
// runs, so the app's own log (Status -> View logs) shows where pairing
// stopped. Keep only fixed messages, counts, timings and versions. Device
// IDs, account information, errors and credentials are never copied.
type pairTap struct {
	sink  EventSink
	on    atomic.Bool
	multi atomic.Bool // libgm saw several phones that could take the pairing
}

// Numeric fields copied as they are.
var pairTapFields = []string{"hacky_device_switcher", "key_derivation_version",
	"verification_code_version", "statusCode", "sleep_seconds"}

func (t *pairTap) Write(p []byte) (int, error) {
	if !t.on.Load() {
		return len(p), nil
	}
	var m map[string]any
	if json.Unmarshal(p, &m) != nil {
		return len(p), nil
	}
	msg, _ := m["message"].(string)
	if msg == multiDeviceLogMsg {
		t.multi.Store(true)
	}
	out := map[string]any{"level": m["level"], "msg": msg}
	if d, ok := m["devices"].([]any); ok {
		out["devices"] = len(d) // phones that could take the pairing
	}
	if s, ok := m["dest_reg_last_seen"].(string); ok {
		// When the phone being asked was last online, as minutes ago.
		if ts, err := time.Parse(time.RFC3339, s); err == nil && ts.Year() > 2000 {
			out["lastSeenMin"] = int(time.Since(ts).Minutes())
		}
	}
	for _, k := range pairTapFields {
		if v, ok := m[k].(float64); ok {
			out[k] = v
		}
	}
	emitTo(t.sink, "PAIR_LOG", out)
	return len(p), nil
}
