"""Host-side wiring checks for the task-removal policy; actual Android lifecycle
and controller teardown still need a signed Android build and device checks."""
import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1] / "app/src/main/java/replay/app"
SERVICE = (ROOT / "Playback.kt").read_text(encoding="utf-8")
OPTIONS = (ROOT / "AudioOptions.kt").read_text(encoding="utf-8")
MENUS = (ROOT / "AdvancedMenus.kt").read_text(encoding="utf-8")
SYNC = (ROOT / "PersonalSync.kt").read_text(encoding="utf-8")
ACTIVITY = (ROOT / "MainActivity.kt").read_text(encoding="utf-8")


class TaskRemovalWiringTest(unittest.TestCase):
    def test_device_local_opt_in_defaults_to_stop(self):
        self.assertIn('fun continueOnTaskRemoval()=p.getBoolean("continueOnTaskRemoval",false)', OPTIONS)
        self.assertIn('AudioOptions.continueOnTaskRemoval()', MENUS)
        self.assertIn('putBoolean("continueOnTaskRemoval",keepPlaying.isChecked)', MENUS)
        self.assertNotIn('Option("playback","continueOnTaskRemoval"', SYNC)

    def test_opt_in_keeps_active_session_and_default_releases(self):
        body = SERVICE.split("override fun onTaskRemoved(rootIntent:Intent?)", 1)[1].split("private fun closePlayback()", 1)[0]
        self.assertIn("if(AudioOptions.continueOnTaskRemoval()&&!destroyed&&player.playWhenReady", body)
        self.assertNotIn("super.onTaskRemoved(rootIntent)", body)
        self.assertIn("keeping media session", body)
        self.assertLess(body.index("return"), body.index("closePlayback()"))
        self.assertLess(body.index("closePlayback()"), body.index("stopForeground(STOP_FOREGROUND_REMOVE)"))
        self.assertLess(body.index("stopForeground(STOP_FOREGROUND_REMOVE)"), body.index("stopSelf()"))

    def test_close_snapshots_and_releases_exactly_once(self):
        body = SERVICE.split("private fun closePlayback()", 1)[1].split("override fun onDestroy()", 1)[0]
        ordered = ["if(destroyed)return", "destroyed=true", "desired=null",
                   "player.pause()", "advancedPlayback.close()", "ledger.close()",
                   "session.release()", "player.release()", "PersonalStore.worker.execute{PersonalSync.request()}"]
        self.assertEqual(sorted(body.index(x) for x in ordered), [body.index(x) for x in ordered])
        self.assertIn("closePlayback()", SERVICE.split("override fun onDestroy()", 1)[1])
        self.assertIn("saveQueue();closed=true", OPTIONS)

    def test_released_session_and_late_planner_are_guarded(self):
        self.assertIn("if(destroyed)return null // Never hand out a released session", SERVICE)
        self.assertIn("finally{handler.post{if(!destroyed)", SERVICE)
        self.assertIn("if(active==null){\n                Downloads.protect(emptySet())", SERVICE)

    def test_reopening_retries_only_in_foreground(self):
        self.assertIn("private fun connectPlayback(retries:Int=3)", ACTIVITY)
        self.assertIn("if(foreground&&!isDestroyed)connectPlayback(retries-1)", ACTIVITY)
        self.assertIn("future===f", ACTIVITY)
        self.assertIn("future=null", ACTIVITY)

    def test_recents_is_not_activity_pause_or_logout(self):
        self.assertNotIn("closePlayback()", ACTIVITY)
        self.assertNotIn("onTaskRemoved", ACTIVITY)
        self.assertNotIn("Telegram.logout", SERVICE)
        self.assertNotIn("TdApi.LogOut", SERVICE)


if __name__ == "__main__":
    unittest.main()
