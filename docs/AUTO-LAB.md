# Replay Auto Lab

This branch builds a separate debug app, `replay.app.autolab`. Use a test
phone and the Android Auto Desktop Head Unit (DHU). It cannot detect parking.
Keep the experiment off in a vehicle. It has no signed update channel.

1. Install the universal APK from the **replay-lab** validation artifact.
   Supply your own Telegram API credentials and sign in separately. The lab
   cannot access the installed Replay session, cache or database. Use a test
   account to avoid syncing personal changes to your normal library.
2. Play a song and confirm its lyrics on the phone first. In **More → Advanced
   playback → Android Auto controls → Static lyric preview (DHU)** enable the
   preview. The default is off.
3. Open Home in DHU. Look under **Recently played** for one static line.
   Opening the row still navigates to listening history. Timed text uses the
   position when Home was requested. Plain text uses the first line.
4. Seek and reopen Home. Verify the player, notification and queue retain
   their normal metadata. Check missing lyrics, disabled mode and compact Home.
   A host may cache the page, hide the subtitle or truncate it.

Only a verified Auto browser gets a preview. The worker reads existing local
lyrics. It makes no provider request, schedules no refresh and changes no
media IDs. This prototype does not replace the Now Playing screen.
