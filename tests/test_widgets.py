import pathlib
import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
import re

ROOT = pathlib.Path(__file__).resolve().parents[1]
APP = ROOT / "app/src/main/java/replay/app"
RES = ROOT / "app/src/main/res"
A = "{http://schemas.android.com/apk/res/android}"

class WidgetTests(unittest.TestCase):
    @unittest.skipUnless(shutil.which("java"), "JDK required")
    def test_policy(self):
        compiler = ["javac"] if shutil.which("javac") else ["java", "-m", "jdk.compiler/com.sun.tools.javac.Main"]
        with tempfile.TemporaryDirectory() as output:
            subprocess.run(compiler + ["-d", output, str(APP/"CarPolicy.java"), str(APP/"WidgetPolicy.java"), str(ROOT/"tests/WidgetPolicyTest.java")], check=True)
            subprocess.run(["java", "-cp", output, "WidgetPolicyTest"], check=True)

    def test_five_providers_no_periodic_alarm(self):
        manifest = ET.parse(ROOT/"app/src/main/AndroidManifest.xml").getroot().find("application")
        receivers = {i.get(A+"name"): i for i in manifest.findall("receiver")}
        for name in ("Mini", "Compact", "Player", "Quick", "Queue"):
            receiver = receivers["."+name+"Widget"]
            self.assertEqual(receiver.get(A+"exported"), "false")
            self.assertEqual(receiver.find("intent-filter/action").get(A+"name"), "android.appwidget.action.APPWIDGET_UPDATE")
            info = ET.parse(RES/"xml"/("widget_"+name.lower()+".xml")).getroot()
            self.assertEqual(info.get(A+"updatePeriodMillis"), "0")
            self.assertEqual(info.get(A+"configure"), "replay.app.WidgetConfigActivity")
            self.assertEqual(info.get(A+"widgetCategory"), "home_screen")
        self.assertEqual(receivers[".WidgetActionReceiver"].get(A+"exported"), "false")

    def test_remoteviews_resource_contract(self):
        layouts = {}
        for file in (RES/"layout").glob("widget_*.xml"):
            root = ET.parse(file).getroot()
            ids = {x.get(A+"id", "").split("/")[-1] for x in root.iter()}
            layouts[file.stem] = ids
            self.assertIn("widget_background", ids)
            for x in root.iter():
                self.assertIn(x.tag, {"FrameLayout", "LinearLayout", "ImageView", "TextView", "ProgressBar"})
        for name in ("mini", "strip", "player", "tall"):
            self.assertTrue({"widget_art","widget_title","widget_subtitle","widget_previous","widget_play","widget_next"} <= layouts["widget_"+name])
        for name in ("player", "tall"):
            self.assertTrue({"widget_progress","widget_time","widget_favorite","widget_shuffle","widget_repeat"} <= layouts["widget_"+name])
        self.assertIn("widget_format",layouts["widget_tall"])
        for i in range(4):
            self.assertTrue({f"widget_preset_{i}",f"widget_preset_label_{i}",f"widget_preset_icon_{i}"} <= layouts["widget_quick"])
        for i in range(5):
            self.assertTrue({f"widget_queue_{part}_{i}" for part in ("row","icon","name","artist","play")} <= layouts["widget_queue"])
        renderer = (APP/"WidgetRenderer.kt").read_text()
        all_ids = set().union(*layouts.values())
        self.assertTrue(set(re.findall(r"R\.id\.(widget_\w+)", renderer)) <= all_ids)

    def test_passive_widgets_do_not_start_playback(self):
        hub = (APP/"WidgetHub.kt").read_text()
        settings = (APP/"WidgetSettings.kt").read_text()
        for content in (hub, settings):
            for forbidden in ("MediaController.Builder", "startService(", "startForegroundService(", "postDelayed(this", "Telegram.call(", "TdApi.DownloadFile"):
                self.assertNotIn(forbidden, content)
        self.assertIn("WidgetPolicy.shouldTick",hub)
        self.assertIn("isInteractive",hub)
        self.assertIn("partiallyUpdateAppWidget",hub)
        self.assertIn("getNextWindowIndex",hub)
        playback = (APP/"Playback.kt").read_text()
        self.assertIn("WidgetHub.tick()", playback)
        self.assertIn("WidgetHub.sessionClosed()", playback)

    def test_tap_validation_and_queue_resolution(self):
        action = (APP/"WidgetActionReceiver.kt").read_text()
        for check in ("WidgetProviders.kind", "config.token", "WidgetPolicy.accountMatches", "WidgetPolicy.matchesRow", "serial==sequence", "Downloads.isClearing", "pending.finish()", "result.sources!=Library.sources"):
            self.assertIn(check, action)
        self.assertIn("FLAG_IMMUTABLE", (APP/"WidgetRenderer.kt").read_text())
        self.assertIn("selectionQueue(m,v,target,null,C.TIME_UNSET)", (APP/"CarBrowser.kt").read_text())
        self.assertIn("RecordingCatalog(Library.tracks(account)", (APP/"WidgetConfigActivity.kt").read_text())

    def test_quick_play_prefers_active_session_and_reports_failures(self):
        action = (APP/"WidgetActionReceiver.kt").read_text()
        start = action.split("private fun start(c:Context", 1)[1]
        self.assertLess(start.index("PlaybackService.watchPlayer()?.let{resolve(it);return}"),
                        start.index("MediaController.Builder"))
        self.assertIn("queueState(p)!=before", start)
        self.assertNotIn("currentTimeline===", action)
        self.assertIn("List(p.mediaItemCount){p.getMediaItemAt(it).mediaId}", action)
        self.assertIn("No tracks in this collection", start)
        self.assertIn("WidgetHub.actionResult(label", start)
        self.assertIn("queue?.cancel(false)", start)
        self.assertIn("h.removeCallbacks(timeout)", start)
        renderer = (APP/"WidgetRenderer.kt").read_text()
        self.assertIn("listOf(cells[i],icons[i],labels[i]).forEach{v.setOnClickPendingIntent(it,click)}",renderer)
        self.assertIn("class EmptySelection", (APP/"CarBrowser.kt").read_text())
        self.assertIn("last $lastAction", (APP/"WidgetHub.kt").read_text())

if __name__ == "__main__":
    unittest.main()
