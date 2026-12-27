// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

package socket

import (
	"context"
	"errors"
	"fmt"
	"io"
	"syscall"
	"testing"

	"github.com/coder/websocket"
)

func TestDisconnectStats(t *testing.T) {
	for _, tc := range []struct {
		err  error
		code int
		kind string
	}{
		{websocket.CloseError{Code: websocket.StatusGoingAway, Reason: "private"}, 1001, ""},
		{io.ErrUnexpectedEOF, 0, "eof"},
		{syscall.ECONNRESET, 0, "reset"},
		{context.DeadlineExceeded, 0, "timeout"},
		{context.Canceled, 0, "canceled"},
		{errors.New("private"), 0, "other"},
	} {
		ns := &NoiseSocket{fs: &FrameSocket{}}
		ns.fs.Diagnostics.Sent.Add(2)
		ns.fs.Diagnostics.Answered.Add(1)
		ns.fs.Diagnostics.readFailed(fmt.Errorf("private: %w", tc.err))
		sent, answered, code, kind := ns.DisconnectStats()
		if sent != 2 || answered != 1 || code != tc.code || kind != tc.kind {
			t.Fatalf("unexpected snapshot: %d %d %d %q", sent, answered, code, kind)
		}
	}
	next := &NoiseSocket{fs: &FrameSocket{}}
	if sent, answered, code, kind := next.DisconnectStats(); sent != 0 || answered != 0 || code != 0 || kind != "unknown" {
		t.Fatal("new socket inherited old diagnostics")
	}
}
