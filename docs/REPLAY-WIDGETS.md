# Replay launcher widgets (0.9.1)

Add widgets through the Android home-screen launcher. Replay provides five native AppWidget providers, not another playback service.

| Widget | Intended cells | Features |
|---|---|---|
| Mini Player | 2×2 | Artwork, title, artist/format, previous, play/pause, next |
| Compact Player | 4×1 | The same controls in one horizontal strip |
| Now Playing | 4×2 / 4×3 | Larger artwork, progress/time, optional favorite/shuffle/repeat, format |
| Quick Play | 2×2 / 4×2 | Four independent playback shortcuts |
| Up Next | 4×3 / 4×4 | Up to five upcoming tracks in actual timeline order; tap a row to jump |

The launcher controls actual cell sizes, padding, rounding and minimum dimensions. Replay selects a layout from reported dp bounds, not a particular launcher grid. The progress bar is informational, not draggable; tap the title/artwork to open the existing player for seeking. Tap the Up Next heading to open the full queue.

## Configuration

Android 12+ launchers may place the default widget without a configuration dialog and expose reconfiguration on long press. For launchers that do not expose it, use **More → Launcher widgets** in Replay. Each placement has its own settings, including background (solid, blurred cached cover, black AMOLED, transparent), system/artwork/custom accent, background opacity and corner radius. Now Playing can independently hide format, favorite, shuffle and repeat. Transparency is intentionally optimized for light foreground controls; actual contrast depends on the wallpaper. Options do not sync between devices.

Quick Play defaults to Continue, Favorites, Smart shuffle and Podcasts. Each shortcut can instead select an album, artist, genre, saved playlist, topic or source from the existing local index. Open Replay and connect the account before choosing a custom collection. A custom shortcut belongs to the account that created it; if a different account is active its label is hidden and the command is rejected. Removed collections are not silently replaced by unrelated music. Continue resumes the existing queue or restores the saved queue (falling back to recent history); podcasts use the recent resumable episodes or the podcast collection. Like Android Auto, restored/contextual queues use a bounded recording projection and the current quality setting.

## Runtime and privacy

No periodic AppWidget update interval, separate service, foreground notification, new dependency or network fetch for widgets. The displayed track and upcoming items come from the already active Media3 player. Cached artwork is decoded on demand (192-pixel maximum edge) and backgrounds are bounded to 256 pixels. Full updates are coalesced and compared; active playback uses the existing service tick to send progress-only updates no more often than every 15 seconds while the display is interactive. A seek or state change can update immediately. An explicit playback tap can connect to the existing playback service and restore the account/queue. Widgets do not override the task-removal preference. The launcher can retain the most recently delivered snapshot until receiving an update, as with other Android widgets; ordinary service shutdown clears it. Favorite operations use the existing personal store and alias handling. Commands bind to the placement, configuration token, account, track identity, and (for queue jumps) actual index.

DBG displays placed widget count, full/partial update counts and the last shortcut result for this process. An unavailable or empty collection reports a reason instead of silently doing nothing. No new TDLib download path is introduced.

## Device checklist

- Install the phone APK (the Wear wire protocol is unchanged, so there is no need to reinstall the companion for this feature). Add all five widgets and inspect compact/expanded sizes, round corners, light/dark wallpaper, and different launcher grids (OnePlus, Xiaomi foldable outer/inner screen).
- Resize, add a second copy, reconfigure one copy; verify settings remain independent and removing it does not affect the other copy.
- Test play/pause, next/previous, favorite, shuffle, repeat, format, actual shuffle queue order, queue row jumps and opening the full player/queue.
- Pause, stop, remove Replay from recents with both task-removal options; verify the widget does not keep audio alive independently. Tap Continue after closing, with a saved queue and with none.
- Configure custom shortcuts for each collection type, switch quality/grouping, remove a source, and switch/logout accounts; confirm stale actions are rejected.
- Observe DBG before/during playback, after seeking, while paused, and after the screen is off. Progress should not cause continuous updates while paused or screen-off. Check initial placement with no player and without cached artwork.
- Inspect actual launcher rendering and cold playback from the launcher on supported Android versions. Host-side tests cannot establish OEM launcher behavior or foreground service start behavior.
