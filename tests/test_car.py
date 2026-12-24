import pathlib
import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT=pathlib.Path(__file__).resolve().parents[1]
APP=ROOT/"app/src/main/java/replay/app"
ANDROID="{http://schemas.android.com/apk/res/android}"

class CarTests(unittest.TestCase):
    @unittest.skipUnless(shutil.which("java"),"JDK required")
    def test_pure_car_policy(self):
        compiler=["javac"] if shutil.which("javac") else ["java","-m","jdk.compiler/com.sun.tools.javac.Main"]
        with tempfile.TemporaryDirectory() as output:
            subprocess.run(compiler+["-d",output,str(APP/"CarPolicy.java"),str(ROOT/"tests/CarPolicyTest.java")],check=True)
            subprocess.run(["java","-cp",output,"CarPolicyTest"],check=True)

    def test_no_car_download_pipeline_or_new_database(self):
        for name in ("CarBrowser.kt","CarControls.kt","CarLibrary.kt","CarArtworkProvider.kt"):
            src=(APP/name).read_text()
            for forbidden in ("TdApi.DownloadFile","Telegram.call(","SQLiteOpenHelper","https://","FileInputStream","DataSource.Factory","ExoPlayer.Builder"):
                self.assertNotIn(forbidden,src,name)
        src=(APP/"CarBrowser.kt").read_text()
        self.assertIn("RecordingCatalog(Library.tracks(a),saver)",src)
        self.assertIn("CarPolicy.queueStart",src)
        self.assertIn("CarPolicy.playId(base,t.key)",src)
        self.assertIn("t.item(false)",src)
        self.assertIn("Library.sources(m.account)",src)
        self.assertIn("CarPolicy.resume",src)
        self.assertIn("replay-queue-$account",src)

    def test_read_only_artwork_authority(self):
        manifest=ET.parse(ROOT/"app/src/main/AndroidManifest.xml").getroot()
        provider=next(x for x in manifest.find("application").findall("provider") if x.get(ANDROID+"name")==".CarArtworkProvider")
        self.assertEqual(provider.get(ANDROID+"authorities"),"${applicationId}.carart")
        self.assertEqual(provider.get(ANDROID+"grantUriPermissions"),"false")
        src=(APP/"CarArtworkProvider.kt").read_text()
        self.assertIn('mode!="r"',src)
        self.assertIn("verifiedAuto(c,callingPackage,uid)",src)
        self.assertIn("Library.track(p.take(3).joinToString",src)
        self.assertIn("ParcelFileDescriptor.MODE_READ_ONLY",src)
        self.assertIn("it.nameWithoutExtension==p[3]",src)

    def test_session_hooks_and_lifecycle(self):
        src=(APP/"Playback.kt").read_text()
        for hook in ("onSearch","onGetSearchResult","onSetMediaItems","onCustomCommand"):
            self.assertIn("override fun "+hook,src)
        self.assertIn("carControls.close();browser.close()",src)
        self.assertIn("p.account==Telegram.accountId",src)
        controls=(APP/"CarControls.kt").read_text()
        self.assertIn("browser.verifiedAuto(controller)",controls)
        self.assertIn("PersonalStore.change(a)",controls)
        self.assertIn("session?.setCustomLayout(emptyList())",controls)
        self.assertIn("PersonalStore.remove(personal)",controls)
        self.assertIn("unregisterOnSharedPreferenceChangeListener(prefs)",controls)

if __name__=="__main__":unittest.main()
