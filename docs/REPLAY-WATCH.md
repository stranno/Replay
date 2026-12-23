# Replay Watch — 0.7

## Installation

Install the matching 0.7 phone APK and the separately built `replay-watch.apk`.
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
Use the app drawer or add the Replay tile and Replay shortcut complication
where the watch face supports the icon or short-text complication type.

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
- Tile: fast entry to controls, optionally showing the last title seen by the app.
  It does not wake the phone or pretend to be a live independent player.
- Complication: static Replay icon/short-text shortcut. This does not replace
  the operating system's media indicator.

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

Only a visible watch activity subscribes. It releases its lease on stop; the
phone expires an abandoned lease after 90 seconds. A visible activity renews
the connection approximately every 40 seconds; media changes trigger state
updates. Progress is interpolated locally with playback speed between state
updates and clamped to duration. Artwork messages use small JPEGs from the
existing phone artwork cache (128x128); they are not downloaded independently.
The library uses the phone's existing quality projection and personal store.

## First physical-device verification

1. Install both signed 0.7 APKs, open Replay on the phone, and start a song.
2. Open Replay Watch. Confirm title, format, art, timing, transport, seek, volume
   and favorites both ways. Test a podcast and a queue with more than 24 items.
3. Close the phone UI (not force-stop), play from a source or a playlist on the
   watch and confirm the usual notification/streaming behavior. If Android
   prevents cold background playback, open Replay on the phone then retry.
4. Switch Wi-Fi/Bluetooth, disconnect and reconnect; verify controls disable on
   loss and recover without sending old commands. No need to re-pair ADB.
5. Check tile and complication availability in the watch launcher. The tile is
   a shortcut, not an always-live media controller.
6. In Library → DBG, note RTT, messages/bytes, watch PSS and process CPU
   (one core = 100%). Compare with phone DBG. When the watch UI is closed, no
   ongoing media position polling should occur.

The host regression suite checks protocol bounds and build identity but cannot
exercise GMS Data Layer, Android compilation or physical watch UI. Empirically
verify rendering, touch target size, rotary behavior and battery usage on a watch.
