# MirrorMsg changes to mautrix-gmessages

This copy of mautrix-gmessages (AGPL-3.0) is the v0.2605.0 release (module
`go.mau.fi/mautrix-gmessages`, `h1:WbDNDC7GivaW92g2qrx6ibfTZ0R5+CfJunJv/NICsW4=`)
with one change, made for MirrorMsg on 2026-11-28:

**Ids sent in the new format are filled in** (from v0.2611.0, "Fixed reading
chat/user IDs from messages when the phone sends them in a new format"). The
phone can leave a conversation's `conversationID` and `latestMessageID`, and a
message's `messageID` and `conversationID`, empty and send them only in the
nested `someKindOfGroupID`, `latestMessageAnoherID` and `anotherMessageID`
fields. Without the top-level ids, every chat in the list has an empty id, so
opening one asks for the messages of chat "" and gets none, and live messages
are dropped.

- `pkg/libgm/event_handler.go`: `decryptInternalMessage` calls the new
  `fillMissingIDs` on each decrypted data message, as v0.2611.0 does. It fills
  the empty top-level ids of the conversations and messages in `UpdateEvents`,
  `ListConversationsResponse`, `GetConversationResponse`,
  `GetOrCreateConversationResponse` and `ListMessagesResponse` from the nested
  fields; ids already set are left alone. v0.2605.0's gmproto spells field 35
  `latestMessageAnoherID` (v0.2611.0 renamed it `latestMessageAnotherID`).
- `pkg/libgm/ids_mirrormsg_test.go`: checks each of those types, ids already
  set, and a new-format chat list going through `decryptInternalMessage`
  (`go test -run 'TestFillMissingIDs|TestDecryptFills' go.mau.fi/mautrix-gmessages/pkg/libgm`).

Nothing else from later releases is backported.

Remove this copy (and the `replace` line in MirrorMsg's `combined-go/go.mod`)
when moving to mautrix-gmessages v0.2611.0 or later.
