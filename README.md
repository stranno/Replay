> **Experimental build** · [Desktop Head Unit setup and limitations](docs/AUTO-LAB.md)

# Replay

Personal Telegram music library for Android. **Development build: 0.9.4.** Replay adapts Relay's TDLib authentication and connection management from the revision recorded in `RELAY_BASE.txt`. It is a standalone application (`replay.app`); its database, TDLib session and audio files are separate from Relay.
[Roadmap](docs/ROADMAP.md) · [Watch](docs/REPLAY-WATCH.md) · [Android Auto](docs/REPLAY-AUTO.md)

Pull requests and development branches use temporary debug signing without Telegram credentials. Only the default branch runs the persistent signing and nightly workflow.


## Current implementation

- Telegram phone, QR and two-step authentication, using application API credentials.
- User-selected source chats only. SQLite metadata index keyed by account, chat and message ID; paged, resumable initial scan and checkpoint-based incremental scan on launch / manual Sync.
- Choose whole chats or specific forum topics in Sources → Manage sources → Topics. Selecting a topic replaces a whole-group selection; selecting the entire group replaces individual topics. Topic-only sources have independent incremental cursors. Upgrade all syncing clients before editing topic scopes.
- Material 3 / Jetpack Compose library with Home, Songs, Collections and Sources tabs, searchable song lists, album/artist grids, source/topic navigation, an expandable mini player with cached artwork, a full player with buffered progress and artwork swipe gestures, and an editable playback queue.
- Source management supports multiple explicitly selected groups/channels, local chat-title search and archived chats. The chooser reads chat metadata only when opened; history, live updates and library browsing are restricted to the saved source set. Existing source selection and index are preserved.
- Audio messages and recognized audio documents; topic playlists, sorting, queue, shuffle, repeat and seek controls. Appearance supports system, light, dark and AMOLED themes, with optional system dynamic colors on Android 12+.
- Media3 `MediaLibraryService` with audio focus, media notification, screen-off playback, Bluetooth controls and standard Android media-session integration. Native Wear OS companion controls are available; Android Auto supports expanded local browsing, contextual queues, cached artwork, search and configurable transport actions (experimental; real-host verification required).
- Progressive playback from TDLib's downloaded prefix, or optional wait-until-complete mode. Adaptive full-file downloads for subsequent queue items, prefetch target in minutes (default 15), audio cache target in MiB (default 512). Playback gets exclusive access to Replay’s speculative download budget during startup, seek and buffering; after playback advances and the buffer reaches 15 s, the next track downloads one at a time. Prefetch suspends below 7.5 s, and resumes at 15 s (or when buffered to the end of a shorter track). A 0-minute target disables speculative downloads. TDLib owns the sole audio copy. Cache trimming uses TDLib APIs and protects active reads and the current prefetch plan.
- Favorites, saved playlists (add, remove, reorder, rename, delete), recent and most-played collections, listening history and per-track play counts. Podcast classification defaults to tracks of at least 20 minutes and can be overridden per track. Resume positions are local-first.
- Opportunistic embedded title/artist/album/genre/duration and artwork extraction using Android's MediaMetadataRetriever after complete downloads. Separate bounded thumbnail cache; no audio re-encoding.

## Launcher widgets

Five native, resizable home-screen widgets: Mini Player, Compact Player, Now Playing,
Quick Play and Up Next. Their appearance and shortcuts are configured independently
per placement; use the launcher's widget configuration action or **More → Launcher widgets**.
Quick Play can resume the saved queue, start favorites, smart shuffle or podcasts,
or target any locally indexed album, artist, genre, playlist, topic or source.
Widgets reuse the existing playback service; progress updates are bounded and
there is no separate polling service. See [launcher widgets](docs/REPLAY-WIDGETS.md)
for configuration, behavior and the device validation checklist.

## Advanced audio and playback

**More → Audio processing** enables optional ReplayGain (Track, Album or Automatic), a
15-filter parametric EQ, synchronized named profile definitions, preamp, clipping protection, stereo
balance and optional dynamic-range compression. Paste or import AutoEq's parametric
Equalizer APO text export (PK, LS, HS, LP, HP filters); the editor also includes a 10-band
template. Profiles are edited as text and do not require a separate equalizer application.
Automatic output selection uses Android's predicted media output on Android 13+; manually
select a profile if the system cannot identify the active route. Effects are disabled by
default, and no files are transcoded or rewritten. ReplayGain uses existing verified FLAC,
Vorbis/Opus and ID3v2 tags, indexed by physical file identity; there is no full-track loudness
scan. Automatic mode uses album gain for adjacent tracks of the same album/artist in an
unshuffled queue, otherwise track gain. Missing tags use unity gain, with the other enabled
DSP settings still applied. The PCM processing path uses 16-bit samples; the gain/peak guard
is conservative and the DBG shows active filters, clipping and DSP timings.

**More → Advanced playback** (also accessible from the full player) adds a sleep timer,
A–B repeat, synchronized bookmarks, separate music/podcast speed (0.5–3×) and skip-silence
preferences, configurable backward/forward seek intervals, and optional short fades when
using the phone play/pause button. Smart shuffle biases collection shuffle away from recent
tracks and adjacent same-artist tracks while preserving the existing collection queue. The current queue
and position are periodically saved locally (up to 2,000 entries) and can be restored paused;
standard shuffle order itself is not serialized. **Playback preferences → Continue playback
when removed from recent apps** is off by default. Swiping Replay away stops the music
and releases its media session, foreground notification and playback resources; the saved
queue can still be restored paused. Turning the option on retains Media3's standard task-removal
behavior. Home and screen lock do not stop playback, and neither mode logs out of Telegram.
This preference is device-local. Named EQ profile definitions are account-scoped
and synchronize via the existing personal batches; enablement, selected profile/output, clipping
protection, balance and compression remain device-local. On first sync, legacy local definitions
seed missing profiles; conflicting existing remote definitions win the initial migration. Later
edits to the same named profile use the existing timestamp and device tie-break policy;
different names merge independently. Update all syncing devices to 0.5.5 or later before
exchanging EQ records: older clients cannot decode batches containing the new record type. Media3's existing gapless playback path is retained; actual seamless
transitions depend on files/output and need device verification. True overlapping crossfade
is not implemented in this release.

## Adaptive layout

Replay uses available window width and height in dp and Jetpack WindowManager folding features
rather than specific phone models. Normal compact navigation and the full-width album grid
remain available. Open the mini player on a wide window to show library and player side by side;
open Lyrics or Queue to show player controls alongside that panel. Lyrics can expand to a
single pane and keep its minimal transport controls. A navigation rail replaces bottom tabs
in especially wide single-library windows. Separating hinges are respected. Open the full
player on a horizontal separating fold to use tabletop mode: artwork or synchronized lyrics
in the upper region and transport, progress and current track information in the lower region.
The Lyrics/Artwork button switches the upper region without changing playback. Very small
regions retain transport-only controls and the existing full queue fallback. When there is
space, use the lower Queue or Library selector to browse, jump to a queued item, reorder
or remove items through the existing queue menu, or search and play library tracks without
closing artwork or lyrics. Wide, short lower regions use side-by-side controls and browsing.
Fold and unfold without dispatching new playback or modifying the active queue. DBG reports content dimensions, pane
sizes, navigation mode and reported folding feature. Device-specific fold reporting and real-device
visual/rotation tests are still required.

## Lyrics

**More → Lyrics appearance** (also in the lyrics overflow menu) offers a preview and
device-local font choice (system, serif, monospace), base size (16–40 sp),
start/center/end/justified alignment, block width (60–100%), and three spacing presets.
These settings apply to compact, split, full-screen and tabletop lyrics. The current line
remains emphasized and synchronized; appearance does not change timestamps or cached lyrics.

Open the full player and tap **Lyrics** for plain, line-synchronized or word/syllable-timed
lyrics, automatic scrolling, line-to-position seeking, minimal playback controls and a
per-track timing offset. Timings are taken from the file/provider rather than estimated.

Choose **More → Lyrics** to enable manual lookup, automatic Wi-Fi lookup, or automatic lookup
on any network. The default is embedded-only. A bounded metadata reader checks the actual
contiguous downloaded prefix of native FLAC, first-stream Vorbis/Opus and leading ID3v2.
It never trusts a sparse file's apparent length or reads unverified bytes. During playback,
TDLib file updates advance inspection without extra GetFile requests. Unsupported, ambiguous
or oversized metadata uses completed-file inspection; a missing ID3v2 lyric is not proof of
absence because trailing tags can exist. Unverified metadata never triggers an online lookup.

The separate metadata indexer enriches only selected music sources while Replay is in the
foreground and not actively playing. **Sync → Metadata network** defaults to Wi-Fi only;
opt in to Wi-Fi and mobile data on each device. Up to four low-priority, bounded prefix
requests run concurrently (64 KiB initially, up to 8 MiB per track). TDLib file events wake
waiting jobs; a timed GetFile fallback covers missing events. Playback revokes all metadata
transfer slots. Tags from verified blocks/frames appear before larger covers and the remaining
metadata, which can finish in a second pass. Unsupported or oversized files stay deferred
until completed-file inspection during ordinary playback. No full audio download is started
for indexing unless the entire file fits the bounded prefix request.

**More → Quality** selects High quality (lossless first, then estimated average bitrate)
or Data saver (a lower-bitrate MP3 where available, otherwise the smallest estimated bitrate).
Replay groups matching title, artist, album and near-identical duration within each selected
chat/topic; when album is missing, the filename stem must also match. Versions with different
titles or albums and unidentifiable tracks remain separate. Existing playback queues are
unchanged; select a track again to apply the setting. The physical files are not changed.
The choice is synchronized with account settings when enabled. Personal favorites, playlists
and statistics are projected across variants, while individual historical file references remain intact.

**DBG → Clear metadata cache** resets enriched tags and artwork while keeping audio.
**Clear audio + metadata cache** also removes verified tracked audio files. Both reset diagnostics,
stop playback, preserve account data and pause background enrichment. Older entries without
stored source tags temporarily fall back to their filename. Choose Sync now to resume metadata indexing and measure the benchmark wall time and completion rate. Audio-only cleanup remains available.


The Sync menu shows live progress, transfer statistics and an explicit Sync now action that also resumes/retries metadata indexing. Audio
cache maintenance is triggered by accumulated observed downloaded bytes or the end of the
scan, rather than a full cache enumeration every 24 songs. Artwork is kept separately from
audio as content-addressed thumbnails (256 MiB budget), with artist/album fallback, identical
embedded images reusing their decoded thumbnail within the process, and migration of legacy
thumbnails. Text fields are repaired conservatively for reversible UTF-8 mojibake,
including previously indexed tracks. Audio files on Telegram are never rewritten.

**DBG → Clear audio cache + reset statistics** pauses the metadata indexer until explicitly
resumed or Replay is restarted, verifies tracked and known selected-source audio IDs, and
reports released bytes and failed/unavailable identities. The library, artwork and lyrics
remain intact. Always check the initial cache state in a cold-start report.

When enabled, online lookups follow the existing audio prefetch window and are gated by
playback readiness and buffer safety. Automatic lookups skip podcasts. The separate online
text cache retains up to 32 MiB of provider lyrics per account, with negative-result and
temporary-failure expiry; removing audio does not remove this lyric cache.

Online lookup shares song title, artist, album and duration with external services. It never
shares Telegram IDs, credentials or audio. Replay tries [Better Lyrics](https://betterlyrics.org/),
optional [Lyrically](https://lyrics.paxsenix.org/) (public iTunes catalogue matching), and
[LRCLIB](https://lrclib.net/), preferring a matching result with finer timing. Provider coverage,
timing quality and availability vary. The optional Lyrically service is disabled initially.
No Android Auto lyrics UI is provided.

## Account sync (optional)

In **More → Account sync**, enable on each device using the same Telegram account.
Replay stores versioned, GZIP-compressed incremental JSON batches in Saved Messages, using the
caption `ReplayPersonalV2 <device UUID> <SHA-256>`. It is **not end-to-end encrypted**.
Batches contain selected source IDs and names, preferences (appearance, playback, lyrics,
cache, sort, updates and diagnostics), favorites, named playlists, podcast overrides and
positions, and individual playback events. Telegram credentials, TDLib session/database keys,
login information, audio files, local paths and cached file IDs are never included. The sync
opt-in itself remains device-local. Manual per-track timing offsets remain on the device.
The live account sync dialog distinguishes connection, pending upload, last completed
synchronization and last confirmed upload.

Check for remote changes on connection/foreground and approximately every five minutes
when playback is idle. Automatic uploads coalesce local changes for up to 30 minutes
(large backlogs may publish earlier); **Sync now** requests an immediate idle-time refresh and upload.
Playback, seeking and prefetch take priority. Pending uploads are checked via TDLib confirmation,
recent Saved Messages history and exact batch identity, independently of search indexing.
Recognize both canonical and Telegram-normalized filenames; the full caption digest and decoded
account/record validation remain authoritative. The next sync after upgrade reconciles older batches;
verify candidate content and record coverage against the confirmed checkpoint before deleting. Each record merges by modification timestamp with a deterministic device
tie-break, so independent changes merge and a playback event is never counted twice. Concurrent
edits to the same playlist or selected source set use the latest complete record. The local
outbox coalesces repeated modifications to each record and acknowledges exact uploaded versions.
Each immutable document has an 8 MiB compressed / 16 MiB decoded safety limit, not a limit on the
entire history. A new installation imports older V1 snapshots and previously published V2
batches; thereafter already seen batches are not downloaded again. Upgrade all installations
to 0.4.0 for bidirectional V2 synchronization: 0.3.0 cannot read the new batches.
No unrelated chats are searched. Replay automatically consolidates verified V2 personal batches
into a compressed full checkpoint when the snapshot fits the bounded compaction policy (up to
4 MiB decoded); larger histories retain incremental batches. Only confirmed documents whose
records were incorporated into a verified replacement are eligible for removal. Keep the current
checkpoint and one preceding document (prefer the previous checkpoint); concurrent changes,
legacy V1 snapshots and lyric documents remain independent. Upgrade all devices to 0.5.5 for
the same publication policy and EQ profile records. Disabling sync does not delete previously uploaded documents.

### Personal lyrics cache (optional)

In **More → Account sync**, enable both **Account synchronization** and **Personal lyrics cache**
on each device. Positive downloaded lyrics are uploaded as independent, compressed
`ReplayLyricsV2` batches (up to 256 entries, 1 MiB compressed / 4 MiB decoded).
Small batches accumulate until 256 entries or 24 hours; use **Sync now** to flush sooner.
Older V1 documents remain readable and are not deleted automatically. A SHA-256 fingerprint of
normalized title, artist, album and duration identifies the recording independently of
audio format (differing metadata/durations may produce different fingerprints).
Search only the account's Saved Messages. V2 captions contain a compact Bloom index
and are cached as a lightweight local catalogue; only candidate batches are downloaded.
The index can have false positives, so validate the full fingerprint, account, provider,
time precision and payload digest before using any lyric. V1 still uses exact caption tokens. No whole-library
download at startup: restore a matching batch when needed, before external provider lookup.
A local result can be used immediately; a lower-precision result can be upgraded from
the personal cache. Prefer higher timing precision, then newer results. Remote imports
are not reuploaded; acknowledge only the exact confirmed content. Clearing the local
cache, disabling the feature or changing devices does not delete remote documents.
The personal cache is not end-to-end encrypted and must be used consistently with provider
terms. Keep synchronization private; no public sharing is provided. Embedded lyrics,
negative results and timing-offset corrections are never published to this cache.

A play counts after 10 seconds of actual playback, or half the duration for very short tracks
(minimum one second); seeking or buffering alone does not count. Time is sampled from the media
service and is approximate. Repeat sessions have distinct event IDs. A long track defaults to
podcast mode; per-track classification and resume reset are available via the track menu. The
library uses stable account/chat/message IDs, so duplicate uploads remain separate tracks.
History is kept even after a source is removed, but unavailable items cannot be played.

## Build

Use JDK 17, Gradle 8.11.1, Android SDK 36. From the project root:

```sh
gradle :app:assembleDebug
```

Or push this project to an empty GitHub repository. The included `.github/workflows/android.yml` builds ABI-specific and universal debug APKs and uploads an artifact called `replay-debug-apk`. No code in Relay needs to be changed.

Optional GitHub Actions repository secrets: `REPLAY_API_ID` and `REPLAY_API_HASH` (Telegram application credentials). If absent, the app requests them at first launch. A QR login is not a replacement for application credentials. Do not commit credentials, a login code, database, or keystore.

For successive APKs with the same signing certificate, configure `REPLAY_KEYSTORE_B64`, `REPLAY_KEYSTORE_PASSWORD`, `REPLAY_KEY_ALIAS`, `REPLAY_KEY_PASSWORD` before installing the first CI build. Otherwise the debug certificate generated by a fresh runner may differ between builds. Version codes increment in CI. The final APKs are independently verified and re-signed if necessary, using the Relay signing procedure.

### In-app updates

Set the repository Actions **variables** `REPLAY_SIGNING_CERT_SHA256` (certificate SHA-256 from the persistent keystore, not APK hash) and `REPLAY_PUBLISH_NIGHTLY=true`. Configure the six API/signing secrets above. The default-branch workflow publishes the Nightly prerelease with five APKs and `replay-update.json`. The repository must be public for anonymous in-app checks. For Stable, create a non-prerelease, non-draft GitHub release containing the same verified assets and manifest from a tested build. Do not mix builds or signers. The app checks manifest package, version, certificate fingerprint, APK size/hash and actual package signature before handing off to Android's installer. Installation requires user approval. Existing debug builds with a different certificate cannot be upgraded in place; uninstalling loses local app data/session.

### Diagnostics

Open DBG from the top-right menu (or login header) and enable it before starting a track. The live panel reports source timing, decoder/format, buffering, seek-to-ready, source read/wait counters, observed download progress and prefetch completion, last cache scan, process CPU/PSS and latency percentiles. Copy or share the report including up to 300 timestamped events; latency distributions retain up to 256 samples per metric. No log is written to disk. The original audio filename is included, but local paths, chat titles, IDs, URLs and credentials are not exported. Measurements reflect local TDLib data availability, not internal Telegram server timing; audio advancing is an AudioSink callback, not acoustic latency. Prefetch counts reflect observed file state, not exact offline autonomy. DBG is off by default; enabling it mid-track may leave startup metrics unavailable until the next transition.

For repeatable cold-start tests, enable DBG, then choose **Clear audio cache + reset statistics** in the DBG menu. Confirm stopping playback and clearing the active queue. Replay cancels tracked downloads, waits for local readers, deletes only verified audio files through TDLib and checks their local state. The result distinguishes cleared, already empty and unverified files. It does not erase the Telegram session, indexed library, playlists, artwork or playback preferences. Choose the same song again and verify `initial cache: cold`. If files were not verified, retry the cleanup. Reset statistics is also available individually, including from the live panel; it does not clear audio.

## First device test

1. Install alongside Relay; verify both apps open independently. Login to Replay. Select a small music group, including a forum with two topics. Verify indexed counts and playlist membership against Telegram.
2. Close and reopen; add audio while closed, verify incremental synchronization. Interrupt a first scan and verify it resumes. Test removal of a selected source and deletion of a message.
3. Test MP3, FLAC, Opus and M4A. Compare initial delay with progressive and complete modes. Seek forward and backward. Test standard play/pause/previous/next and shuffle.
4. Check the system notification and Galaxy Watch7 controls with the phone locked. Test Bluetooth, interruption by calls and unplugging headphones. For the native Replay Watch controls, install the matching watch APK separately. With the car parked, enable DBG, leave Replay on the phone, then open it in Android Auto. Verify Home, Library, Playlists and Podcasts (or fewer tabs with compact hosts), range folders, album art and contextual playback. See [Android Auto testing](docs/REPLAY-AUTO.md). Repeat after normal app/process closure (not Android force-stop). Before connecting the car, run DBG → Test platform media browser: this uses the actual Android platform browser interface, checks the root, Library and All songs, and reports a bounded timeout. It does not test the Android Auto companion identity or policy. If browsing hangs, open Replay on the phone and copy DBG; the ReplayAuto logcat tag records service and browse events independently of DBG.
5. Set 15 minutes of prefetch, wait for the queue to download, switch to airplane mode and verify transitions. Reconnect and verify recovery. Set a small cache target and check that playing files are not evicted. The limit is a soft target: active/protected files and in-flight allocations may temporarily exceed it; TDLib internal databases are not included.

## Replay 0.2.0 device checks

- Upgrade in place from 0.1.7 with the same signing certificate; confirm all previously selected sources and topics remain. Open Sources → Manage sources, search by title, check archived groups/channels, select or remove a source, and save. No unselected source should contribute tracks; remove/re-add deliberately and confirm the index rebuilds only that source.
- Test songs, albums, artists, topics, search, all four sort modes and the compact/full player, especially portrait/landscape, 96 kHz FLAC and long podcasts. Verify seeking commits once on release and artwork gestures skip tracks. Open the queue, jump, move and remove tracks, and observe notification/Watch/Auto playback.
- Switch between all appearance modes (including dynamic colors on Android 12+). Verify cached covers and missing-art placeholders; no cover view should trigger an audio download. Use DBG and compare cold startup, CPU/PSS and streaming behavior with 0.1.7.

## Replay 0.3.0 device checks

- Upgrade in place from 0.2.0 plus build fix. Verify indexed songs, selected sources and audio cache remain intact.
- Favorite/unfavorite a song, create a playlist, add tracks, reorder, remove and rename it. Open Genres after caching tagged audio. Verify changes survive restarting.
- Play a song for more than 10 seconds, pause/resume, seek, skip and repeat; check history, most played and listened time. Play through Android Auto or watch controls and verify history. Test the classification override and a long podcast resume after relaunch.
- Enable Account sync on one device; wait for its Saved Messages document. Enable on a second device using the same account. Verify settings, sources, favorites, playlists, history and positions restore. Make independent changes on both devices, sync again, verify counts do not double and unrelated Saved Messages remain untouched. Disable sync and verify local functionality persists.
- Test an offline launch and reconnect, and confirm the existing updater/signature and cold streaming diagnostics still work.

## Enricher catalog (Replay 0.6)

Replay can optionally import the [ReplayCatalogV1 protocol](https://github.com/stranno/Enricher/blob/main/docs/REPLAY-CATALOG.md)
from Enricher 0.1.6 or later. No separate Telegram group, database upload to
Saved Messages, or PC connection is necessary. Enricher publishes a compressed
catalog document in the same source/topic as its music.

1. Select the music chat or topic normally, then open the library refresh
   menu → **Enricher catalog**. Enable imports. The account owner's user
   identity is trusted by default. For posts sent as a channel, explicitly
   check that channel's sender if you control/trust its administrators; other
   trusted numeric sender IDs can be entered manually. These settings are local.
2. Tap **Save and sync** with playback idle and on an allowed metadata network.
   On the first use Replay scans selected history headers for catalogs after
   ordinary audio indexing. Later syncs resume a separate incremental checkpoint.
   Catalog batches are verified and matched to live indexed audio messages.
   No audio is downloaded by the importer. Invalid or unavailable records fall
   back to the existing metadata indexer.
3. In DBG, inspect **Catalog** (documents received, imported/retained entries,
   rejected and skipped records). Play a known FLAC/MP3 pair using High quality
   and Data saver. Explicit recording identity takes precedence over textual
   matching; different explicit IDs or incompatible durations cannot group.
4. Repeat Sync now: previously validated document IDs/digests are not downloaded
   again. Try a topic without catalogs to confirm autonomous indexing still works.
   If a scan is deferred by playback, connectivity or the allowed network, use
   Sync now again once idle, or reopen the library.
5. To retry old catalog documents, use **Enricher catalog → Verify catalogs**.
   This resets only catalog scan checkpoints and document verification markers;
   existing metadata, audio cache, favorites and history are retained. The next
   ordinary sync after upgrading from 0.6.0 does this once automatically.
   Save and sync also resumes native metadata after a cold-cache test.

Replay accepts the exact digest-derived `.json.gz` filename or TDL's
`_json.gz` spelling, with no change to the required caption or full payload
SHA-256. DBG lists rejection categories, catalog download requests, gzip bytes
read (not actual network traffic), history requests, live audio checks, and
last/total catalog scan time. Transfer counters are cumulative since process
start or the last explicit/upgrade verification.

Catalogs are advisory; access to audio is still checked through Telegram.
Import requires a trusted actual sender, matching chat/topic, exact filename,
document size and indexed TDLib unique file identity. TDLib does not expose a
separate MTProto document ID in its audio/document object; the supplied ID is
retained for diagnostics/compatibility, not decoded from opaque remote IDs.
A SHA-256 digest checks integrity, not authorship. Imported metadata is stored
in the existing library and artwork/lyric caches: no new database file and
no changes to listening history, favorites or Telegram credentials. Lyrics
not present in a catalog remain unknown until the native extractor verifies
them during ordinary playback or prefetch. As of 0.6.2, a verified entry with title, artist, duration and complete
artwork is ready for background indexing even if album, genre or lyrics are
missing. Missing optional fields are not assertions of absence; normal audio
reads can still fill them. Entries lacking essential tags, duration or complete
artwork retain the native fallback. On upgrade, previously imported catalogs
are reverified once without clearing native caches. Legacy tracks without an
explicit recording ID can join a uniquely compatible explicit group using
the same scoped title/artist/album (or filename when album is missing) and
a maximum two-second duration span. Conflicting explicit IDs remain separate. Additional
whitelisted tags are retained for future library features. The initial setting
is **off**, pending real TDL/TDLib end-to-end testing. Clearing metadata also
resets catalog imports; disable the option before a native-index-only benchmark.

## Known limitations / roadmap

- Real-device lifecycle regression checks: while playing, remove Replay from recents with the option off, including with a connected watch/car. Check audio and active multimedia controls stop, then immediately reopen and restore the saved queue paused. With the option on, removal during playback continues playback; Home/lock work in both modes. Keep the existing login, index, audio cache and history.
- The initial index scans message headers/history only in selected chats or individual forum topics, including non-audio headers, so it recognizes audio documents as well as native Telegram audio. Filtered searches and FTS/paging optimization are future work. Forum grouping uses the actual message topic field when available; verify on device. Old edits/deletions that TDLib does not deliver as updates are not guaranteed to be reconciled; full audit is future work.
- The library and player use Compose; authentication and diagnostic/settings/update dialogs retain native Views. Cover art and album metadata appear when already downloaded audio yields embedded tags; missing art uses a graphic placeholder. Album grouping uses album artist + album when available, otherwise track artist + album. In Collections → Albums, tap the grouping selector to optionally combine same-title albums within each source/topic (useful for compilations with inconsistent credits). Genre tags appear as already downloaded audio yields metadata. MusicBrainz, offline pins, automatic restoration of the saved queue on launch (manual paused restore is already available), seasonal listening recap ("Replay Wrapped"), detailed long-term cache statistics, exact offline autonomy, are planned. Android Auto lyrics are not implemented; its standard media interface and driver-distraction rules do not support automatically scrolling lyrics.
- Cache/prefetch behavior needs real-device stress testing, especially concurrent downloads, sparse TDLib files, reconnection, and the final storage limit. No second Media3 disk cache is used. Download priority and cache target are heuristics rather than guarantees.
- Standard Media3 format compatibility; no bundled FFmpeg audio extension. No Apple Watch support (would require a separate Apple-platform project). Android Auto integration is experimental, not certified. The service now restores an existing login and browses the local index; initial login and full index sync still use the phone. Large collections are grouped into ranges; car playback queues are bounded to 500 entries. Browsing artwork is provided only from existing local cover cache. Voice routing, custom controls, lifecycle and the exact host presentation require physical Android Auto or DHU testing. Car App Library templates remain deferred; no scrolling lyrics or offline pinning in the car. Replay Watch is a separate optional companion APK.


### Future engineering notes

- Session and audio feature polish: verify skip-silence boundaries on music, and investigate true overlapping crossfade separately from the short pause fade and standard Media3 gapless playback.

- When playback is more mature, profile redundant GetFile queries on frequent TDLib file updates. Coalesce progress notifications or use observed file state safely, preserve the bounded fallback and compare CPU/battery and starvation metrics on mobile and Wi-Fi.
- Investigate persistent unverified audio cache rows without removing unverified files by hand. Consider DBG wait offsets, available prefixes and startup bytes, and per-track attribution of seek and startup events.
- Replay Watch: lightweight Wear OS companion with ongoing activity, ambient display, interactive tiles and complications, and event-based synchronization. A standalone Telegram client on the watch is deferred.
- Replay Enricher integration follow-up (consumer introduced in 0.6): optionally store an MP3 derivative of lossless sources (Enricher defaults to 128 kbps), supply explicit stable recording identities to complement the existing heuristic High quality / Data saver selection (and potentially automatic Wi-Fi/mobile preference), avoid transcoding lossy originals and duplicate speculative downloads. Keep original files intact. Use versioned Enricher manifests for tags, stable recording IDs, artwork and lyrics when available; retain Replay's own metadata indexer as fallback. Validate real Telegram exports; improve use of retained track/disc and MusicBrainz tags. The first protocol is ReplayCatalogV1.


## Replay Watch (Wear OS)

The optional native companion uses the **phone** as the only player. Requires a
paired Android phone with Replay 0.7.1 or newer for all watch surfaces and Google Play services; the
watch module targets Wear OS 3+ (API 30), including Wear OS 6. The watch uses no
TDLib, audio decoder, account credentials or music database.

GitHub Actions produces a separate `replay-watch-apk` artifact containing
`replay-watch.apk`; published nightly builds also include this file. Install the
phone APK on Android and the watch APK on Wear OS. Both APKs must use the exact
same signing key and application ID (`replay.app`). The phone updater never
selects the watch APK.

The companion offers an optional ongoing activity, low-power ambient view,
clear, blurred or black artwork backgrounds, rotary volume, four tiles and interactive complications.
The system media session remains on the phone.

See [Replay Watch installation and testing](docs/REPLAY-WATCH.md).
