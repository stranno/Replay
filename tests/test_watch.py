import pathlib
import re
import subprocess
import shutil
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT=pathlib.Path(__file__).resolve().parents[1]
A="{http://schemas.android.com/apk/res/android}"

class WatchTests(unittest.TestCase):
    @unittest.skipUnless(shutil.which("java"),"JDK required")
    def test_wire(self):
        compiler=["javac"] if shutil.which("javac") else ["java","-m","jdk.compiler/com.sun.tools.javac.Main"]
        with tempfile.TemporaryDirectory() as dest:
            subprocess.run(compiler+["-d",dest,str(ROOT/"shared/wear/replay/wire/WatchWire.java"),str(ROOT/"tests/WatchWireTest.java")],check=True)
            subprocess.run(["java","-cp",dest,"WatchWireTest"],check=True)

    def test_watch_build_identity(self):
        phone=(ROOT/"app/build.gradle.kts").read_text()
        watch=(ROOT/"wear/build.gradle.kts").read_text()
        for key in ["applicationId","versionName","versionCode"]:
            pattern=rf"^\s*{key}\s*=\s*(.+)$"
            self.assertEqual(re.search(pattern,phone,re.M)[1],re.search(pattern,watch,re.M)[1])
        self.assertIn("REPLAY_SIGNING_PATH",watch)
        self.assertNotIn("tdlib",watch.lower())
        self.assertNotIn("media3",watch.lower())
        pipeline=(ROOT/".github/workflows/android.yml").read_text()
        self.assertIn(":wear:assembleDebug",pipeline)
        self.assertIn('phone" == "$watch',pipeline)
        self.assertIn("replay-watch.apk",pipeline)
        # The watch asset must never become part of the existing phone update ABI manifest.
        self.assertNotIn("watch", (ROOT/".github/scripts/update_manifest.py").read_text())

    def test_manifests(self):
        phone=ET.parse(ROOT/"app/src/main/AndroidManifest.xml").getroot()
        watch=ET.parse(ROOT/"wear/src/main/AndroidManifest.xml").getroot()
        self.assertEqual(watch.find("uses-feature").get(A+"name"),"android.hardware.type.watch")
        app=watch.find("application")
        self.assertEqual(app.find("meta-data").get(A+"value"),"false")
        self.assertEqual(app.find("activity").get(A+"name"),"replay.watch.WatchActivity")
        for service in app.findall("service"):
            self.assertTrue(service.get(A+"permission").startswith("com.google.android.wearable.permission.BIND_"))
        service=next(s for s in phone.find("application").findall("service") if s.get(A+"name")==".WatchMessageService")
        self.assertEqual(service.find("intent-filter/data").get(A+"path"),"/replay/watch/v1/request")
        self.assertNotIn("BIND_LISTENER",ET.tostring(service,encoding="unicode"))
