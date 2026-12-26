import pathlib
import re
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

    def test_compact_category_rows_keep_album_grids(self):
        src=(APP/"CarBrowser.kt").read_text()
        self.assertNotIn("CATEGORY_LIST",src)
        self.assertNotIn("CATEGORY_GRID",src)
        self.assertIn("=node(id,title,res,LIST,childStyle)",src)
        library=src.split('"library"->listOf(',1)[1].split('"playlists"->',1)[0]
        for key in ("albums","artists","genres","all","sources"):
            self.assertIn(f'category("{key}",',library)
        self.assertIn('category("albums","Albums",R.drawable.car_browse_row_album,GRID)',library)
        self.assertIn('category("genres","Genres",R.drawable.car_browse_row_genre)',library)
        self.assertIn('if(n.base=="albums"||n.base=="recent-albums")GRID else LIST',src)
        self.assertIn("style=style,group=header",src)
        self.assertIn('folder("favorites","Favorites",icon(R.drawable.car_browse_row_heart),style=LIST',src)
        self.assertIn("roots(compact=true)",src)
        self.assertIn("if(compact)R.drawable.car_browse_row_library else R.drawable.car_browse_library",src)
        self.assertIn(".setIsBrowsable(true).setIsPlayable(false)",src)
        self.assertIn("if(style==GRID)R.drawable.car_browse_album_placeholder",src)
        self.assertIn("else rows.subList(n.start,end).map{song(it,n.base)}",src)

    def test_navigation_vector_sizes(self):
        drawables=ROOT/"app/src/main/res/drawable"
        tabs={"home","library","playlist","podcast"}
        rows=tabs|{"album","artist","genre","music","folder","heart","history"}
        names=tabs|{"row_"+name for name in rows}|{
               "quick_play","quick_shuffle","song_placeholder","album_placeholder"}
        expected={"car_browse_"+name for name in names}
        self.assertEqual({p.stem for p in drawables.glob("car_browse_*.xml")},expected)
        for name in expected:
            root=ET.parse(drawables/(name+".xml")).getroot()
            self.assertEqual(root.tag,"vector",name)
            size="128dp" if name.endswith("album_placeholder") else "96dp"
            self.assertEqual(root.get(ANDROID+"width"),size,name)
            self.assertEqual(root.get(ANDROID+"height"),size,name)
            self.assertEqual(root.get(ANDROID+"viewportWidth"),"24",name)
            self.assertEqual(root.get(ANDROID+"viewportHeight"),"24",name)
            if name.startswith("car_browse_row_"):
                group=root.find("group")
                self.assertIsNotNone(group,name)
                self.assertEqual(group.get(ANDROID+"scaleX"),"0.76",name)
                self.assertEqual(group.get(ANDROID+"scaleY"),"0.76",name)
                self.assertEqual(group.get(ANDROID+"pivotX"),"12",name)
                self.assertEqual(group.get(ANDROID+"pivotY"),"12",name)
            paths=root.findall(".//path")
            self.assertTrue(paths,name)
            for path in paths:
                self.assertTrue(path.get(ANDROID+"pathData"),name)
                for color in ("fillColor","strokeColor"):
                    self.assertIn(path.get(ANDROID+color),
                                  (None,"@android:color/white","#00000000"),name)
        src=(APP/"CarBrowser.kt").read_text()
        self.assertEqual(set(re.findall(r"R\.drawable\.(car_\w+)",src)),expected)
        self.assertIn("CarArtworkProvider.uri(t)?:icon(R.drawable.car_browse_song_placeholder)",src)

    def test_quick_play_icons_keep_immediate_actions(self):
        drawables=ROOT/"app/src/main/res/drawable"
        for name in ("quick_play","quick_shuffle","song_placeholder","album_placeholder"):
            group=ET.parse(drawables/("car_browse_"+name+".xml")).getroot().find("group")
            self.assertIsNotNone(group,name)
            scale=float(group.get(ANDROID+"scaleX"))
            self.assertEqual(scale,float(group.get(ANDROID+"scaleY")),name)
            self.assertTrue(0.5<=scale<0.8,name)
        src=(APP/"CarBrowser.kt").read_text()
        start=src.split("private fun start(",1)[1].split("private fun song(",1)[0]
        self.assertIn(".setIsBrowsable(false).setIsPlayable(true)",start)
        self.assertIn("putInt(SINGLE_STYLE,LIST)",start)
        self.assertNotIn("CATEGORY_LIST",start)
        self.assertIn('start("continue","Continue listening",R.drawable.car_browse_quick_play',src)
        self.assertIn('start("smart","Smart shuffle",R.drawable.car_browse_quick_shuffle',src)
        for name in ("CarControls.kt","WidgetRenderer.kt"):
            self.assertNotIn("car_browse_",(APP/name).read_text())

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
