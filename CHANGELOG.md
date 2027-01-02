# Changelog

## Unreleased

- Message cards in map apps no longer wait for the phone to download a contact photo.

<!-- One line per user-visible change, in plain words. -->

- When the phone app restarts, the first chat pushed to your watch keeps its animated previews, albums and supported reply options.
- A new message that opens the watch app is no longer lost when the app closes and opens again right away: it comes up when the app is back.
- A new message sent to the watch just as the watch app closes is no longer lost either: it comes up when the app is back within seconds.
- A message that opens the watch app now shows several seconds sooner when the watch's answer to the phone gets lost.
- Watch keyboard: suggestions and corrections now know common English and Spanish words, not only the words in your chats.
- When the watch misses the phone's first try to open the watch app for a new message, the phone now tries once more.
- A Google Messages text that opens the watch app, or comes in while another chat is open, shows up to three seconds sooner: it no longer waits for Google's chat list. The watch app also opens straight on that message's account.
- Messages that come in while your watch is out of range or its Bluetooth is off are no longer missed: once it's back, each one comes up as a new message, in order, 10 seconds apart. A chat you've answered by then stays quiet.
- If the messages of a chat you're scrolling through on the watch ever get out of order, they're put right within seconds.
- After you send a quick reply from the watch, its reply menu keeps the Call and Voice message rows.

## 1.5.4 (2027-01-01)

- Come back to a chat you left open on the watch: its new messages and pictures are there, and your reply always goes to that chat.
- Pictures from Reddit links reach the watch about a second sooner when Reddit keeps turning the phone down.
- Google Messages texts reach the watch sooner while Google slows its delivery.
- Marking a chat read from the watch is more dependable: it always marks the chat you're in, covers every unread WhatsApp message and encrypted Messenger chats, and tries again when the network was still reconnecting.
- A chat is marked read when you act on it: you open it, answer it (also from a notification), or press a button or touch the screen on the watch with its new message in view. A message that only pops up stays unread.
- Signal chats are marked read too. If read receipts are off in Signal, only your own Signal apps know.

## 1.5.3 (2026-12-27)

- A reaction in a Google Messages chat no longer makes the next text wait up to two minutes when Google slows its delivery.
- A YouTube link in a Discord chat shows on the watch as the video's picture and title, without a play button that couldn't work.

## 1.5.2 (2026-12-23)

- Google Messages sign-in now handles an extra security check before showing the pairing emoji.
- When Google turns down a Google Messages sign-in, MirrorMsg now says why.

## 1.5.1 (2026-12-20)

- Map cards now identify Google Chat, LinkedIn, LINE, Slack and iMessage on Pebble Time 2 and Round 2.
- Dash Cam can text a person you picked when you post a photo, if they haven't opened your Dash Cam page on that trip.
- Give up to five people their own watch notification sounds and link their chats across apps in Settings.
- Choose from three new UFO sounds and two seasonal Christmas tones after updating MirrorMsg on your watch. Chirp and Theremin switch to Saucer.
- Smart lock is on by default on Time 2 and Round 2 to prevent accidental touches. Press any button to unlock, or turn it off under Watch display.
- On larger screens, quick replies, notification sound and picture quality expand right in Settings.
- MirrorMsg no longer checks Google Messages again and again when the Messages app updates a notification without a new text, which saves battery overnight.
- A new Google Messages message in the chat you have open on the watch shows up in about a second, without waiting for the chat list. A slow chat list no longer holds up a message that opens the watch app.
- Automatic Dash Cam links reach a chat at most once an hour across trips and workouts. You can still send a link yourself.
- Dash Cam links from MirrorMap trips can be sent to a picked chat.
- In the Dash Cam chat picker, tap a messaging app to see and search its chats. You can pick chats from several apps before tapping Done.
- Starting a new chat from the watch with someone you already text opens your conversation with its messages, instead of an empty chat first.
- When a new message opens the watch app, the phone sends the chat list once instead of several times, so the message and its pictures arrive sooner. Two quick messages in one chat open the watch once, and nothing more is sent after you close the watch app.
- Voice messages from the watch: record one on a Pebble Time 2 or Round 2 and it goes as a voice note, in chats that take them. The watch shows whether it went.
- Tapping a message card in a map app on a Pebble Time 2 opens that message on the watch, not just its chat.

## 1.5.0 (2026-12-20)

- Look for the purple pinned note on your home screen. Switch between Networks, Status and Settings from the bottom bar, manage accounts on their own screens and edit quick replies, notification sounds and picture quality side by side on larger screens.
- After you sign back in to Google Messages, the watch shows your Google chats instead of an empty list, and opening the watch app brings its chat list up to date.
- Google Messages pairing no longer stops with "Pairing didn't finish" right after the emoji appears.
- Google Messages texts that arrive while the phone has been idle for a long time no longer reach the watch late, when MirrorMsg has notification access.
- Google Messages texts reach the watch within seconds, not up to minutes, when Google slows its delivery.
- Your watch can show which version of this app is connected, at the bottom of its account list.
- Pairing Google Messages can no longer leave you stuck on the confirm screen: the sign-in and pairing screens close with an X at the top right, and a pairing that runs out says so, or starts a new one when you come back to the app.
- Google Messages pairing asks your phone the way the Google Messages website does, and if your Google account uses Google Messages on more than one phone, signing in again asks the next one.

## 1.4.0 (2026-12-17)

- While the watch app is open, busy group chats (muted ones too) no longer make the phone send the chat list to the watch again and again; it is sent when it has really changed, at most every few seconds.
- A reply sent from the watch shows up in the chat once, without the chat being sent to the watch again two more times right after.

## 1.3.0 (2026-12-11)

- A reply typed on the watch keyboard to one message stays a reply to that message when a new text opens another chat meanwhile.

## 1.2.1 (2026-12-06)

- The Emoji substitution setting shows only for the Pebble Time and Time Steel. The Time 2 shows every emoji as sent.
- Rotating or folding your phone keeps the app on the tab you were on instead of going back to Networks.
- Open on phone opens the chat itself, not the list of chats, for more one-to-one Google Messages chats. Those chats can now be called from the watch too.
- Google Messages texts reach the watch right away after the phone restarts MirrorMsg in the background (after a reboot, or after the app was swiped away), instead of waiting until you next open the app.
- Facebook Messenger chats with one person show that person's name on the watch, instead of "(no name)" or "username".
- Night mode for the watch is now On, Off or Auto in Settings. Auto matches your phone's dark theme, and an open watch app switches as soon as the phone's theme changes.
- Reactions picked on the watch always go as reactions, and emoji picked to write always go as text.
- When a message or reaction sent from the watch doesn't go, the watch shows a notification saying so.
- MirrorMap Dash can send your Dash Cam link to the chats you pick.
- When MirrorMap or MirrorMov is open on a Pebble Time 2, a new message shows as a small card inside it, with the sender's photo, in a colour for its network chosen to stay easy to read, instead of closing it (needs MirrorMap Dash). Tap the card to open that message on the watch; Back takes you back to the map.
- Message cards in MirrorMap and MirrorMov show emoji: ones the watch can't draw become the closest it can.
- The Image quality settings are simpler: four controls instead of eight, in plain words. Flat backgrounds in pictures, like those in screenshots, now show as one clean color and take less watch memory. Tall pictures no longer come out squashed.
- Start a new chat from the watch with someone on Google Messages, WhatsApp, Telegram, Signal or Discord: New chat at the top of the watch's account switcher lists your contacts, and saying or typing part of a name finds them.
- Calls from the watch: call a text, WhatsApp, Signal or Telegram chat from the watch's reply menu. The call starts on your phone. Turn it on in Settings.
- After you log out of every network, the watch no longer shows the old chats, and logging out reaches an open watch app right away.
- Google Messages chats open with their messages again instead of an empty chat.
