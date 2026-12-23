package mirrorbridge

// Waking a quiet session. The phone's own Messages app can show a new message
// while this session has heard nothing about it (the phone side of the web
// session asleep in Doze). Wake asks Google for the updates again: a long-poll
// that is down is reconnected (Connect sends the get-updates request itself);
// one that is up gets a fresh set-active-session, the same get-updates request
// libgm sends after connecting.

// IsConnected reports whether the long-poll is currently open.
func (b *Bridge) IsConnected() bool {
	return b.client.IsConnected()
}

// Wake asks for pending updates. Returns "reconnect" or "active", for the log.
// Blocking network call: keep it off the main thread.
func (b *Bridge) Wake() (string, error) {
	if !b.client.IsConnected() {
		if err := b.client.Reconnect(b.ctx); err != nil {
			return "", err
		}
		return "reconnect", nil
	}
	if err := b.client.SetActiveSession(b.ctx); err != nil {
		return "", err
	}
	return "active", nil
}
