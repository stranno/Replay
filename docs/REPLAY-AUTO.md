# Replay Auto (0.9.3)

Replay uses the standard Android Auto media browser/session, not the experimental
Car App Library MEDIA templates. The host controls the final layout, visible
buttons, background and theme. No extra module, account, database, decoder,
network endpoint or media cache is used. It works against the selected local
index; sign in and choose sources on the phone first.

## Configuration

- Phone: More → Advanced playback → Android Auto controls.
- Select Music actions or Podcast actions and tick them in preferred order.
  Untick/re-tick to move a control to the end. Default music: favorite, shuffle,
  repeat. Default podcasts: backward, forward, speed, favorite.
- Optional: choose Playlist destination, then enable Add to chosen playlist
  in an action list. An already present track (any known quality alias) is
  not added twice.
- The seek intervals and preferred speed use existing Playback preferences.
  Speed cycles through 0.75, 1, 1.25, 1.5, 1.75, 2×. Quality affects subsequent
  selections, not the current physical queue. Android Auto can move actions
  to overflow or omit them. During an Auto connection, legacy system surfaces
  may mirror the same session custom actions.

## Browsing icon design

- Dedicated white vector resources use a 24×24 viewport and a common 96 dp
  intrinsic size to avoid mixing small 24/48 dp sources when the host
  rasterizes or scales them. The 96 dp dimension is a source size, not a
  fixed on-screen display size.
- Use regular list hints for icon-only navigation rows, just like Quick Play.
  The host's special category-list renderer still produced visibly blurred
  icons in DHU even with the larger vectors. Dedicated row vectors now apply
  a 0.76 centered scale instead of relying on host category margins. Their
  resource names are also distinct from the previous category icons.
  The unpadded vectors for the four top-level tabs are unchanged; direct
  actions stay playable and folder rows stay browsable.
- Missing song covers use a padded note; missing album-grid covers use a
  128 dp padded disc vector. Cached cover URIs remain unchanged.
- The host still determines actual pixel size, row height, tint and spacing.
  Playback control icons, launcher widgets and Watch artwork are unchanged.

## Validation checklist (parked or Desktop Head Unit)

1. Install the matching phone APK. No Wear OS reinstall is necessary for the
   unchanged wire protocol. Open Replay once if this is a fresh installation,
   sign into Telegram, select sources and finish indexing.
2. Enable DBG and run **Test platform media browser** to validate the legacy
   handshake without a car. This is not a host/UI test.
3. On Android Auto, verify Home / Library / Playlists / Podcasts or the
   compact fallback. Library navigation categories should be compact rows with
   small icons, not large tiles. Open Albums (cover grid), Artists, Genres,
   Sources and Topics (lists). Check saved playlists, favorites and recent
   albums; artwork should be shown for already cached covers. Verify that
   uncached albums use the padded placeholder. Actual sizing is host-controlled.
   Compare Quick Play glyph sizes and sharpness with Favorites and Library,
   then verify the four tabs, Playlists and Podcasts. Check contrast with
   both available day/night themes and whether the host still shows browse
   indicators. Reconnect Auto after upgrading if it displays cached icons;
   no library reset is required.
   Verify a compilation with title-only grouping.
4. Select a middle song in an album, source or personal playlist. Verify
   Previous/Next, queue contents, selected position and quality representative.
   Repeat with a collection >100 tracks. A car-created queue is limited to 500
   tracks around the chosen item, without changing phone-side queue behavior.
5. Check Favorite synchronization, Shuffle and Repeat. Configure different
   actions for podcasts. Verify seek intervals, speed, and resume after
   disconnecting/reconnecting using a long episode. Quality toggle should
   not interrupt the currently playing track. Optional playlist action:
   ensure that re-adding the same recording does not duplicate it.
6. Try native search (if exposed) and voice requests for title, album, artist,
   playlist and "mis favoritos". Try both accents and a nonmatching query.
   Check the resolved track/collection; the host/Assistant may not route every
   utterance to Replay. No cloud search or additional TDLib history query.
7. With playback stopped and Replay removed from recents, launch Replay
   directly from Android Auto. Browse and try Home → Continue listening.
   This restores the saved local queue (or falls back to recent history);
   it is an explicit action, not autoplay on connection. Android Force Stop
   is different and requires opening the app again.
8. Check the existing task-removal setting off and on, while a car and watch
   are connected. Disconnect Auto: generic session controls should return.
   Check phone/Watch navigation still works and inspect DBG for errors,
   underruns and rebuffering. Test cold cache and poor connectivity separately.

## Test host

The Desktop Head Unit (DHU) can be installed from the Android SDK Manager
under SDK Tools → Android Auto Desktop Head Unit emulator. It uses the real
phone over USB/ADB; a full Android virtual phone is not necessary. Follow
[Google's official setup](https://developer.android.com/training/cars/testing/dhu).

For diagnosis, copy DBG (enable before connecting) and, if necessary,
run a **single-line** PowerShell command:

    adb logcat -d -s ReplayAuto

No lyrics, proprietary control surface clone, car-side offline pins, or
experimental templated media app is included. Browse-row custom actions
beyond the standard host queue UI are deferred. The full Android Auto
experience, including custom button visibility and voice routing, is
not verified by the host-only unit tests.
