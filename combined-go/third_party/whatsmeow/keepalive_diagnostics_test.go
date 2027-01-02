// This Source Code Form is subject to the terms of the Mozilla Public
// License, v. 2.0. If a copy of the MPL was not distributed with this
// file, You can obtain one at https://mozilla.org/MPL/2.0/.

package whatsmeow

import (
	"context"
	"testing"

	waBinary "go.mau.fi/whatsmeow/binary"
	"go.mau.fi/whatsmeow/socket"
)

func TestKeepAliveCountsOnlyWireReplies(t *testing.T) {
	var cli Client
	var stats socket.Diagnostics
	ctx := context.WithValue(context.Background(), pingStatsKey{}, &stats)
	for _, response := range []*waBinary.Node{{Tag: "iq"}, xmlStreamEndNode, {Tag: "stream:error"}, nil} {
		waiter := make(chan *waBinary.Node, 1)
		if response != nil {
			waiter <- response
		}
		close(waiter)
		if ok, more := cli.awaitKeepAlive(ctx, waiter, nil); !ok || !more {
			t.Fatal("measurement changed the keepalive outcome")
		}
	}
	canceled, cancel := context.WithCancel(ctx)
	cancel()
	cli.awaitKeepAlive(canceled, nil, context.Canceled)
	if stats.Sent.Load() != 4 || stats.Answered.Load() != 1 {
		t.Fatalf("sent %d, answered %d", stats.Sent.Load(), stats.Answered.Load())
	}
}
