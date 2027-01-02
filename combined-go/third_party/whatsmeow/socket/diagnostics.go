// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

package socket

import (
	"context"
	"errors"
	"io"
	"net"
	"sync/atomic"
	"syscall"

	"github.com/coder/websocket"
)

// Each frame socket owns its counters. A late keepalive from an old
// connection must never change the next connection's totals.
type Diagnostics struct {
	Sent, Answered atomic.Uint32
	end            atomic.Pointer[readEnd]
}

type readEnd struct {
	code int
	kind string
}

// Never retain the peer's reason, endpoint or error text.
func (d *Diagnostics) readFailed(err error) {
	end := &readEnd{}
	var networkError net.Error
	switch code := websocket.CloseStatus(err); {
	case code != -1:
		end.code = int(code)
	case errors.Is(err, io.EOF), errors.Is(err, io.ErrUnexpectedEOF):
		end.kind = "eof"
	case errors.Is(err, syscall.ECONNRESET):
		end.kind = "reset"
	case errors.As(err, &networkError) && networkError.Timeout():
		end.kind = "timeout"
	case errors.Is(err, context.Canceled):
		end.kind = "canceled"
	default:
		end.kind = "other"
	}
	d.end.Store(end)
}

func (ns *NoiseSocket) DisconnectStats() (sent, answered uint32, code int, kind string) {
	d := &ns.fs.Diagnostics
	answered, sent = d.Answered.Load(), d.Sent.Load()
	if end := d.end.Load(); end != nil {
		return sent, answered, end.code, end.kind
	}
	return sent, answered, 0, "unknown"
}
