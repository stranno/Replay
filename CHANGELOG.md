# Changelog

## 0.9.4
- Use AndroidX main-thread dispatch on Android 8.0 and 8.1 across phone, car, widgets and watch controls.
- Keep pending watch playback requests alive during renewals, browsing, favorites and volume adjustments. Newer transport commands still supersede earlier requests.

## 0.9.3
- Route icon-only Android Auto navigation rows through the regular list renderer used by Quick Play instead of the host category renderer, which appeared blurred in DHU and vehicle tests. Add dedicated padded row vectors with new resource URIs; keep tab icons, album grids and playback actions unchanged.

## 0.9.2
- Normalize Android Auto browsing icons with dedicated high-resolution vector resources and consistent optical margins across Home, Library, Playlists and Podcasts. Pad direct-play actions separately to compensate for host category insets.
- Improve missing-art placeholders without changing cached album artwork, browsing behavior, playback controls, widgets or Wear OS transport.

## 0.9.1
- Route Quick Play presets directly through the active playback session; connect only for cold starts. Validate playlist contents and selection rather than transient Media3 timeline instance identity.
- Bind all shortcut tile touch targets explicitly and report empty collections, playback and library changes, connection failures and timeout results in the widget DBG.

## 0.9.0
- Add five native launcher widgets: Mini Player, Compact Player, Now Playing, Quick Play and Up Next. Adapt playback layouts and queue row count to widget size.
- Configure each placement independently with four background modes, system/artwork/custom accent, opacity, corners, format and optional transport buttons.
- Offer four individually configurable Quick Play shortcuts using the local library and saved queue. Resolve favorites, smart shuffle, podcast resumes and account-bound collections through the existing queue projection.
- Open the existing player or queue from widget artwork and labels; jump to validated upcoming items in actual shuffle/repeat order.
- Use bounded cached artwork, event-driven full updates and screen-on progress-only updates at most every 15 seconds. No new dependency, service, network polling or periodic widget alarm. Honor playback task-removal behavior.
- Add a widget DBG counter, host-side policy/resource tests and a launcher validation checklist.

## 0.8.1
- Use compact Android Auto category rows instead of oversized Library navigation tiles. Keep album artwork grids and song lists, differentiate genre icons and improve browsing vector resolution and missing-cover placeholders. Preserve host-controlled layout, playback and Wear protocol.

## 0.8.0
- Expand the existing Android Auto media browser with Home, Library, Playlists and Podcasts tabs, local collections, recent albums, favorites, smart shuffle and a saved queue resume action. Respect smaller root limits.
- Provide list/grid hints, category icons and authorized, read-only cached artwork URIs. No extra database, audio download path or Car App Library dependency.
- Resolve car contextual selections to bounded physical recording queues and valid podcast resume positions. Add local accent-insensitive browsing search and media-session voice request resolution.
- Add configurable car actions for favorites, shuffle, repeat, seek intervals, speed, quality and adding to a chosen personal playlist. Keep the existing phone playback session and sync policy.
- Add car policy tests and a parked-car/Desktop Head Unit validation checklist. The host chooses layout and actions; live Android Auto testing is required.

## 0.7.2
- Improve Watch artwork quality using adaptive JPEG encoding at up to 192x192, capped at 12 KiB; retain the existing transport and event-driven updates.
- Offer clear, moderately blurred or black player backgrounds, retaining the existing thumbnail in black mode and migrating the previous configuration.
- Cache one small precomputed blur across ambient transitions without new background timers or effects. Keep the existing AOD, controls, tiles and ongoing activity behavior.
- Correct the Wear OS permission callback signature in the 0.7.1 build fix.

## 0.7.1
- Add an optional Wear OS ongoing activity during remote playback and a touch intent back to Replay Watch without creating a competing media session on the watch.
- Add a low-power ambient player with configurable behavior, blurred artwork, rotary volume feedback and haptics.
- Replace the shortcut-only tile with Now Playing, Quick Play, Up Next and Recently Played tiles; provide actionable playback, favorite and volume complications.
- Share bounded, event-driven playback and artwork snapshots with nearby paired watches independently of the visible activity. Deduplicate background surface updates, expire stale snapshots, and route external actions through the existing verified command session.
- Extend Watch DBG and protocol regression tests. Physical Wear OS testing remains required.

## 0.7.0
- Add Replay Watch, a lightweight native Wear OS companion with phone transport, artwork, interpolated progress, favorites, volume and rotary input. Browse the current queue and selected local library in bounded pages, including playlists, sources, recent tracks and favorites. Start playback through the existing phone service; resume recent tracks and retain podcast positions.
- Use versioned, bounded, authenticated Wear Data Layer messages. Subscribe only while the watch application is visible, expire abandoned subscriptions, and avoid audio or metadata transfers from the watch. Add a quick-launch tile, watch-face shortcut complication and communication/CPU/PSS diagnostics.
- Build a separately installable Wear APK with the same package identity and certificate. Verify both signers in CI; keep the existing phone-only update manifest.

## 0.6.3
- Index album artist independently of the track performer from Enricher, FLAC/Vorbis/Opus, ID3 and complete-file extraction. Group and label albums by album artist plus title, falling back to track artist when absent. Publish explicit credits in media metadata and use the album identity for artwork fallback.
- Offer optional title-only album grouping within the same source/topic for inconsistently tagged compilations. Preserve artist collections and track performers.
- Migrate existing verified catalog tags locally, revisiting only native albums already split across performers within a source under the existing bounded metadata policy. Preserve audio, account sync and personal history. Add host regression tests.

## 0.6.2
- Recover legacy quality variants alongside explicit Enricher recording IDs when the scoped text and duration match is unambiguous. Never bridge distinct explicit IDs or exceed the two-second group span.
- Avoid metadata-only audio transfers for catalog entries with title, artist, duration and complete artwork merely because album or genre is missing. Keep these fields unknown and eligible for normal playback/prefetch extraction; preserve the native fallback for incomplete essential metadata.
- Reverify existing catalogs once on upgrade without resetting audio caches or native metadata. Permit idempotent application of the same verified entry, retaining newer projections and rejecting conflicting same-revision digests. Add host regression tests.

## 0.6.1
- Accept the exact TDL-sanitized `_json.gz` catalog filename as well as the protocol's `.json.gz` filename; preserve all scope, sender, size, digest and live file checks.
- Revisit catalog checkpoints once on upgrade from 0.6.0; add Verify catalogs to retry old documents without clearing audio or metadata or forcing a full audio history verification.
- Resume metadata after catalog settings sync (including after a cold-cache test), avoid caching malformed documents as verified, and expose rejection categories, gzip bytes read, request counts and scan durations in DBG.

## 0.6.0
- Add opt-in ReplayCatalogV1 import from Enricher in selected channels and forum topics, with explicit sender trust, bounded strict JSON/gzip/JPEG validation, checked MTProto/TDLib ID mapping, incremental per-source cursors, and physical audio identity verification.
- Apply catalog tags, shared artwork, embedded lyrics and finite ReplayGain in existing storage. Keep missing-field fallback and native playback independent of Enricher. Retain additional whitelisted tags for later UI use.
- Prefer explicit recording identities within a chat/topic, validate duration compatibility, and preserve native heuristic grouping only for untagged files.
- Keep the existing foreground session explicitly when task removal is opted in and playback is ongoing; stop idle or opted-out playback. Add catalog diagnostics, migration and host protocol regression checks.

## 0.5.9
- Stop playback and release the media session, foreground notification and speculative audio transfers when Replay is removed from recent apps by default, including if external controllers remain connected. Persist the saved queue, position and listening history using the existing local policy before releasing the player. Preserve Telegram authentication, caches, Home and screen-lock playback.
- Add a device-local opt-in to retain Media3's normal background playback after task removal under Advanced playback → Playback preferences. Guard teardown against duplicate releases and late planner/player callbacks.

## 0.5.8
- Select whole chats or individual forum topics in Sources → Manage sources → Topics. Each scope has an independent history cursor and checkpoint; topic-only sources use TDLib topic history, not whole-chat history.
- Preserve existing whole-chat selections, indexed tracks and cached metadata on upgrade; narrowing a source preserves selected rows and removes other rows from the library, queues, car browsing and metadata indexing.
- Synchronize topic scopes via an optional sources field without broadening them on older clients. Upgrade every syncing device before changing topic selections. Add source migration, scoped SQL and isolation tests.

## 0.5.7
- Add compact, switchable Queue and Library panels beneath tabletop playback controls; use a side-by-side layout on wide short lower regions and keep transport-only fallback for limited space. Preserve artwork/lyrics above the fold.
- Reuse live media-session queue snapshots and existing queue edits, local library snapshots and search; no new Telegram requests or changes to playback buffering. Preserve the selected panel across resizing, and report it in DBG.
- Add lower-panel geometry boundary tests.

## 0.5.6
- Add tabletop playback for horizontal separating folds: alternate artwork and synchronized lyrics in the upper region while retaining current track information, seek and transport controls below the hinge. Keep the existing single-safe-region fallback for very small regions, library browsing and queue navigation.
- Customize lyrics with system, serif or monospace families, 16–40 sp base size, alignment, block width and line spacing, with preview and device-local persistence. Apply to compact, split, expanded and tabletop lyrics, keeping timed seeking and word highlighting intact.
- Anchor lyric autoscroll to the active line and current viewport so larger wrapped text remains visible. Report tabletop geometry and mode in DBG; add host layout and appearance-bound tests.

## 0.5.5
- Adapt the phone UI to usable window dimensions and Android WindowManager folding features: full-width library, library/player, player/lyrics and player/queue layouts, optional expanded lyrics and navigation rail on wider windows. Respect separating hinges and retain compact navigation on narrow screens. Dedicated tabletop layouts are deferred.
- Keep browse, player, lyric and queue view state across resizing and use the existing media session, without changing audio buffering. Add dimensions, pane mode and fold information to DBG.
- Synchronize named EQ definitions through existing personal batches. Migrate local definitions without changing device-local activation, chosen output, clipping protection, balance or compression. Validate names, stable keys and filter text. Upgrade all syncing clients before exchanging these new records.
- Add host layout geometry, EQ validation, merge and local-effect isolation regression tests.

## 0.5.4
- Recognize Telegram-normalized personal and lyric document filenames, including the observed shortened digest in the filename. Verify the full payload digest; reconcile recent Saved Messages and existing batches after upgrade. Avoid repeating a send when its exact caption is visible but the document is unrecognized.
- Confirm outstanding personal uploads, report recognized document and unique batch counts, and verify candidate payloads and record coverage before pruning. Keep a preceding document and retain unrelated or unverified messages.
- Reuse compatible TDLib UpdateFile snapshots during audio waits with bounded per-file subscriptions; retain initial queries, range/path/identity validation, periodic safety checks, timeout fallback and legacy polling. Buffering and prefetch parameters are unchanged. Report avoided GetFile calls, rejected updates and safety queries in DBG.
- Add host regression tests for normalized file names, full digest, coverage, file update concurrency and compatible range checks.

## 0.5.3
- Coalesce personal uploads, separate remote refresh from publication, and consolidate verified V2 batches into bounded checkpoints. Retain one prior document and never remove unrelated, legacy or lyric documents.
- Resolve pending uploads through exact TDLib send confirmation, recent history and digest checks; show last scan, confirmed synchronization, upload and consolidation status. Pause account network work during playback.
- Accumulate up to 256 downloaded lyrics before automatic publication (or 24 hours); preserve on-demand lookup and manual flush.
- Add regression coverage for publication cadence, pruning eligibility and checkpoint restoration.

## 0.5.2
- Ignore empty PCM input probes before touching the output buffer, preventing self-copy of Media3’s shared empty buffer at playback startup, including with DSP bypassed.
- Retain the last playback error in DBG with its Media3 code name, bounded exception chain and stack locations (without private exception messages).
- Add host regression coverage for empty-buffer startup, PCM bypass, active gain and reset/reconfigure.

## 0.5.1
- Fix a Kotlin declaration collision between the new advanced playback controller and the existing prefetch progression flag. Preserve the prefetch policy and all advanced audio features.

## 0.5.0
- Add optional ReplayGain from verified embedded tags, per-file gain/peak persistence, a 15-filter PCM parametric equalizer with AutoEq/APO text import, local output profiles, preamp, conservative clipping protection, balance, compression and DSP diagnostics.
- Revisit supported metadata after schema migration without dropping audio, personal data or existing tags/artwork. Explicit Sync now also resumes and retries background metadata indexing.
- Add separate music/podcast speed and silence skipping, configurable seek intervals, sleep timer, A–B repeat, bookmarks, smart collection shuffle and explicit paused queue restoration. Short phone transport fades are optional.
- Keep audio streaming and the existing Media3 gapless path; overlapping crossfade and on-device gapless verification remain pending. No source audio is transcoded by Replay.
- Extend host tests for tagged gains, EQ profile parsing, PCM filters, smart shuffle and personal-setting validation.

## 0.4.5
- Fix an Android regex incompatibility that prevented the library from loading after variant grouping was introduced. Normalize Unicode whitespace without regex and retain existing metadata, caches and personal records.
- Add Unicode normalization and grouping regression checks.

## 0.4.4
- Add conservative recording grouping within each selected Telegram chat/topic, with High quality and Data saver selection. Keep the actual audio IDs, independent file caches and existing playback queues intact.
- Project favorites, saved playlists and listening history/statistics through recording aliases without deleting prior physical-file records; select the appropriate variant in the phone library and Android Auto browser.
- Add metadata-only and combined audio/metadata cache reset from DBG; pause enrichment, retain account/personal data and restore raw source tags where available. Report indexing benchmark wall time and completion rate.
- Add regression tests for variant matching, bitrate ranking and account-scoped metadata reset.

## 0.4.3
- Accelerate idle metadata indexing with four revocable low-priority transfers, event-driven progress and timeout fallback; make mobile data opt-in alongside the default Wi-Fi mode.
- Publish verified FLAC, ID3v2 and Ogg text fields early, prioritize untouched tracks before remaining artwork/metadata, and never declare unverified embedded lyrics absent.
- Reuse identical embedded thumbnail content, coalesce range growth and UI refreshes, and trigger idle audio-cache maintenance by observed growth rather than per-track counts.
- Add live metadata progress and transfer counters, and regression tests for early text, sparse data, network policy and revocation.

## 0.4.2
- Enrich the selected-source metadata index independently of playback with bounded, preemptible Wi-Fi prefix requests and persistent progress; add ID3v2 metadata and artwork extraction.
- Repair reversible UTF-8 mojibake in existing and newly imported text fields, deduplicate persistent artwork thumbnails and preserve them when audio cache is cleared.
- Verify audio cache cleanup against tracked and known library IDs; recover stale tracked identities safely, skip redundant cancellation of completed files, report released bytes and failure reasons, and suspend metadata indexing during cold tests.
- Batch up to 256 downloaded lyrics in compressed V2 documents with a compact caption index and a cached catalogue; retain V1 compatibility and previously saved documents.
- Persist pending upload files, report Telegram send failures and recover confirmed sends without relying solely on search indexing. Keep lyric and personal outboxes independent.
- Add host tests for ID3v2, Unicode repair, metadata identity scoping and lyric batch index.

## 0.4.1
- Read native FLAC and first-stream Vorbis/Opus tags from TDLib-verified prefix bytes, with event-driven retries at required byte boundaries, early artwork/genre/title/artist/album and FLAC duration, and completed-file fallback. No additional audio requests.
- Add opt-in per-account compressed personal lyrics cache in Saved Messages, on-demand fingerprint lookup, precision-aware merging, exact confirmed acknowledgements and positive-cache migration. Preserve embedded-first policy and playback safeguards.
- Show live account and lyric sync status, distinguish last synchronization from last confirmed upload, and acknowledge confirmed personal batches directly from TDLib send-success updates.
- Add sparse-prefix, codec-header and cache migration/acknowledgement tests.

## 0.4.0
- Add embedded-first FLAC, OGG/Opus, ID3 and MP4 lyric inspection, a separate cache, explicit online search preferences, and Better Lyrics, LRCLIB and optional Lyrically lookup. Unknown metadata does not trigger a provider request.
- Add full-screen lyrics with real LRC/eLRC/TTML timing, line seeking, word/syllable highlighting, adjustable timing offsets, follow mode and minimal transport.
- Coordinate automatic lyric lookup with the existing adaptive prefetch plan and add DBG counters. Keep Android Auto media browsing/playback unchanged.
- Migrate personal state to GZIP-compressed incremental batches in Saved Messages, with per-key outbox coalescing, exact-version acknowledgement, replay-safe merging and legacy snapshot import. Old documents remain available; remote journal compaction is deferred.
- Add host tests for lyric parsing, bounded GZIP and incremental database migration/acknowledgement.

## 0.3.0
- Add favorites, recently played and most-played views, editable named playlists, podcast classification and resume positions, and local listening history with per-track play counts and listened time.
- Extract embedded genre tags from already completed audio files; migrate the existing index without dropping data.
- Track actual playback in the Media3 service, including external media controllers.
- Add opt-in account synchronization through device-specific Replay JSON documents in Telegram Saved Messages; merge individual settings and personal records without double-counting playback events. Exclude credentials, database keys and audio data.
- Preserve the existing streaming, prefetch, DBG, update and Android Auto integration. Full lyrics and the seasonal listening recap remain planned.

## 0.2.0
- Introduce the original Replay Material 3 / Compose phone library, source/topic navigation, album/artist collections, cached artwork, mini and full playback views, and queue editing.
- Keep Telegram history indexing opt-in per selected chat. Discover groups/channels by explicit chat-title search or browse main/archived chat metadata; retain chosen sources between updates. Reinforce local browse and insert source scoping, including Android Auto.
- Add persistent appearance choices: system, light, dark, AMOLED and optional Material dynamic colors.
- Publish metadata/artwork refreshes after completed-file extraction; display placeholders without downloading audio from the UI.
- Preserve the Media3 playback service, streaming, adaptive prefetch, DBG, Android Auto browser, authentication, signing and update workflow.


## 0.1.7 — legacy media browser handshake

- Permit Media3 1.6.1’s anonymous internal legacy binder probe only inside the platform media-browser bind. Authenticate the real browser separately for root, children, item and playback-item resolution; preserve existing media transport controllers.
- Log bind action/result, provisional controller identity, actual controller identity and root authorization.
- Add a DBG test using Android’s platform MediaBrowser to exercise the root and All songs without a head unit. The test does not verify Android Auto’s installation policy or remote identity.

## 0.1.6 — Android Auto service startup and browsing

- Restore the existing Telegram session from the media service without launching the phone Activity. Keep login and full history synchronization on the phone.
- Verify the official Android Auto companion by UID and system provenance or the system Google Play services signer, in addition to existing trusted media controllers.
- Respond immediately with two browse folders; load indexed tracks on a separate worker, using explicit bounded range folders rather than relying on unsupported car pagination. Return a bounded startup error if the account is unavailable. Omit private artwork paths from browse results.
- DBG and ReplayAuto logcat: record service creation, controller acceptance, root and child responses and session restoration. No streaming, prefetch, or update changes.

## 0.1.5 — adaptive playback-first prefetch

- Wait for actual playback progress and 15 seconds of buffered audio (or a fully buffered shorter tail) before starting one speculative download. Suspend it below 7.5 seconds, on buffering, seeking, track changes or pause; resume when safe.
- Keep partially downloaded audio, never cancel a pinned Media3 source, and retire obsolete non-pinned demand downloads. Preserve prefetch duration and cache preferences.
- DBG: report prefetch gate, target, request and suspension counters. Move periodic cache scanning outside the playback request lock and defer it until the buffer is safe.

## 0.1.4 — repeatable cold-start diagnostics

- DBG: clear tracked audio downloads and reset statistics in one confirmed action. Stop the active queue, suspend new requests, wait for readers, cancel downloads, delete with TDLib and verify empty file state before removing cache records.
- Report cleared, already cold and unverified files; retain failed records for retry. Keep the Telegram session, library, playlists, artwork and preferences.
- Reset statistics directly from the live DBG panel. No change to normal buffering or prefetch policy.

## 0.1.3 — playback controls and event-driven streaming

- Persistent native transport and seek bar with elapsed/total time, buffered progress, shuffle and repeat.
- Rounded format badges beside song titles; long titles ellipsize without hiding the badge.
- Event-driven TDLib wait notifications for active sources, with a 500 ms safety poll; optional legacy 100 ms polling.
- DBG distinguishes event, fallback and legacy wakes and counts wait-loop GetFile queries.

## 0.1.2 — library synchronization and audio reads

- Wait for Telegram connection readiness; retry interrupted indexing and refresh the library during scans and live changes.
- Full metadata-only history verification without clearing tracks or cached audio.
- Format labels derived from original filename and MIME.
- Bounded 64 KiB local read-ahead, sequential file access, and demand-driven range repositioning for non-sequential extractor reads.
- Distinguish initial and latest opens, physical reads, filename, and library sync timing in DBG.

## 0.1.1 — updates and diagnostics

- Automatic update checks on launch; Nightly/Stable channel selection and Android package installer.
- ABI-specific APKs, verified persistent signing, certificate pinning, release manifests with SHA-256 and size verification.
- CI-configured Telegram API credentials take precedence over manually saved defaults; manual fallback for builds without credentials.
- Opt-in live DBG panel, bounded events and latency percentiles, copy/share diagnostics; no changes to buffering or prefetch policy.

## 0.1.0 — initial development snapshot

- Standalone Android app and independent TDLib session.
- Selected-source persistent music index and incremental checkpoints.
- Topic playlists, search, sorting and music queue.
- Media3 media library session; progressive or complete-file playback, full-file prefetch, audio cache policy.
- Basic embedded metadata and cover thumbnail extraction.
- Experimental Android Auto browsing and standard media controls for Wear OS/Bluetooth.
- GitHub Actions debug APK build; optional persistent signing.

Initial build subsequently tested by the project owner on Android and Wear OS.
