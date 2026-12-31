# Replay Watch — 0.9.4

## Installation

Install the matching 0.9.4 phone APK and the separately built `replay-watch.apk`.
The two modules have the same application ID (`replay.app`) and must have the
same signing certificate. A debug APK signed on another machine may not pair
with a persistently signed phone build. GitHub Actions verifies the two signers;
the regular phone update manifest does not advertise the watch APK.

On Galaxy Watch, enable developer options, ADB debugging and wireless debugging.
Use the address and pairing port displayed under **Pair new device**, then the
different connection port on the wireless debugging screen:

    adb pair 192.168.1.50:37485
    adb connect 192.168.1.50:42139
    adb -s 192.168.1.50:42139 install -r D:\replay-watch.apk

Replace both example ports and the IP. Disable debugging after installation when
not needed. Alternatively use a trusted mobile Wear OS installer over ADB.
Nothing needs to be published in Play. Minimum watch API is 30 (Wear OS 3).
Open the watch app once and grant notification permission when prompted. Add
the Replay tiles and compatible complications using the watch face editor.

## Controls

- Now playing: previous/play/pause/next, seek when supported, artwork (from the
  existing phone cache), the real selected format, and favorite toggle.
- Queue: the phone's live queue, paged in groups of 24. Jump validates both the
  current index and track identity. Open the queue again to refresh after a change.
- Library: local selected chats/topics, All songs, favorites, recently played and
  playlists. Tap a group and choose a song or Play all. New remote queues are
  bounded to 500 items, starting up to 250 items before the selection.
- Rotate the touch/physical bezel on Now playing or Volume to adjust the phone's
  media stream; the Volume screen also provides explicit buttons. On lists,
  rotation scrolls instead.
- Menu: volume, shuffle, repeat and DBG. Resume recent starts from recent history
  when there is no running queue; podcast resume uses the existing saved offset.
- Now Playing tile: current title, transport actions, favorite and direct entry.
- Quick Play tile: resume recent history, shuffle all, favorites and controls.
- Up Next and Recently Played tiles: two quick playable entries each; open the
  full queue or library for more.
- Complications: Replay shortcut, play/pause, previous, next, favorite, track
  information/artwork and volume. Available representations depend on the face.
  Volume opens the dedicated volume screen.
- Watch settings (Library menu): black, blurred or clear artwork backgrounds, ongoing activity and ambient
  display mode. Rotary volume shows transient radial feedback; rotation on
  lists still scrolls. AOD avoids artwork, animations and continuous UI ticks.
- An optional silent ongoing notification returns to Replay Watch while the
  phone is playing. Wear OS and the manufacturer's launcher decide indicator
  placement and priority; the existing system media controls remain available.
  OS AOD and notification settings still apply.

## Communications

The Google Play services Wear Data Layer accepts the identical package and
signing identity. The phone recognizes only the exact versioned request path,
validates session and action, drops duplicates, bounds request size and
validates current account/track and queue index before acting. The watch prefers
a nearby phone advertising the Replay capability; it never sends audio files
or authentication data. Messages are best-effort, and mutating actions are not
automatically retried. Play commands target the existing player. A first
explicit play may briefly bind the normal Media3 service if it isn't running.
Opening the controls may reopen an existing Telegram session on the phone,
but does not start playback or reindex the library.

A visible watch activity holds a command lease, including while ambient, and
releases it when stopped. Tile and complication actions borrow the same session
briefly and are never automatically retried. The phone expires abandoned leases
after 90 seconds; visible sessions renew about every 40 seconds.

For a nearby capable watch, the phone publishes two replace-in-place Data Layer
items for current state and cached artwork (up to 192x192, with a 12 KiB JPEG budget). State changes and meaningful
seeks drive updates, not a continuous progress feed. The watch checks freshness
and the selected nearby phone and invalidates stale/disconnected snapshots.
The interactive blur is precomputed at 96x96 and cached across ambient transitions; clear mode reuses the received bitmap. No artwork is rendered in ambient mode. No new Telegram downloads, audio transfer, or Saved Messages documents are used.
The library uses the existing quality projection and personal store.

## First physical-device verification

1. Install both signed 0.9.4 APKs, open Replay on the phone, and start a song.
2. Open Replay Watch. Confirm title, format, art, timing, transport, seek, volume
   and favorites both ways. Test a podcast and a queue with more than 24 items.
3. Close the phone UI (not force-stop), play from a source or a playlist on the
   watch and confirm the usual notification/streaming behavior. If Android
   prevents cold background playback, open Replay on the phone then retry.
4. Switch Wi-Fi/Bluetooth, disconnect and reconnect; verify controls disable on
   loss and recover without sending old commands. No need to re-pair ADB.
5. Close the watch activity and verify that the ongoing indicator opens Replay,
   tiles update on track changes, and direct controls work without opening the
   main app. Pause and disconnect: the ongoing indicator should disappear.
6. With system AOD enabled, lower and raise the wrist during playback. Verify
   the minimal ambient view, restoration of interactive controls, and the
   alternative ambient modes. Watch launcher behavior can vary.
7. Test rotary volume, the haptic increment, volume complication and all three
   artwork modes. Check tile and complication slots on the actual watch face.
8. In Library → DBG, note RTT, messages/bytes, watch PSS and process CPU
   (one core = 100%). Compare with phone DBG. When the watch UI is closed, no
   ongoing media position polling should occur.

The host regression suite checks protocol bounds and build identity but cannot
exercise GMS Data Layer, Android compilation or physical watch UI. Empirically
verify rendering, touch target size, rotary behavior and battery usage on a watch.

## Playback order regression check

Start a large playlist while the phone service is cold. Adjust volume, browse
another page or renew the subscription during preparation. The original
selection should start exactly once. Repeat with a second explicit selection
and verify the newer selection wins. A disconnected lease must never start
a deferred selection after reconnection.
