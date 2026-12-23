"""Compile and execute the actual pure Java lyrics parsers and wire format using the CI JDK."""
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT=pathlib.Path(__file__).resolve().parents[1]

class LyricsTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("java"),"Java runtime required")
    def test_lyrics_and_wire(self):
        # Some stripped JDK installations retain the compiler module but not the javac launcher.
        if shutil.which("javac"):
            compiler=["javac"]
        else:
            modules=subprocess.check_output(["java","--list-modules"],text=True)
            if "jdk.compiler@" not in modules:
                self.skipTest("JDK compiler module required")
            compiler=["java","-m","jdk.compiler/com.sun.tools.javac.Main"]
        with tempfile.TemporaryDirectory() as output:
            subprocess.run(compiler+["-d",output,str(ROOT/"app/src/main/java/replay/app/LyricText.java"),
                                     str(ROOT/"app/src/main/java/replay/app/EmbeddedLyrics.java"),
                                     str(ROOT/"app/src/main/java/replay/app/PersonalWire.java"),
                                     str(ROOT/"app/src/main/java/replay/app/PrefixTags.java"),
                                     str(ROOT/"app/src/main/java/replay/app/TextRepair.java"),
                                     str(ROOT/"app/src/main/java/replay/app/LyricBatchIndex.java"),
                                     str(ROOT/"app/src/main/java/replay/app/MetadataPolicy.java"),
                                     str(ROOT/"app/src/main/java/replay/app/MetadataEvents.java"),
                                     str(ROOT/"tests/MetadataPolicyTest.java"),
                                     str(ROOT/"app/src/main/java/replay/app/QualityVariants.java"),
                                     str(ROOT/"app/src/main/java/replay/app/AudioDsp.java"),
                                     str(ROOT/"app/src/main/java/replay/app/SmartShuffle.java"),
                                     str(ROOT/"tests/AudioDspTest.java"),
                                     str(ROOT/"tests/SmartShuffleTest.java"),
                                     str(ROOT/"tests/QualityVariantsTest.java"),
                                     str(ROOT/"app/src/main/java/replay/app/AlbumIdentity.java"),
                                     str(ROOT/"tests/AlbumIdentityTest.java"),
                                     str(ROOT/"tests/LyricBatchIndexTest.java"),
                                     str(ROOT/"tests/PrefixTagsTest.java"),
                                     str(ROOT/"app/src/main/java/replay/app/SyncPolicy.java"),
                                     str(ROOT/"tests/SyncPolicyTest.java"),
                                     str(ROOT/"app/src/main/java/replay/app/PersonalDocumentNames.java"),
                                     str(ROOT/"app/src/main/java/replay/app/AudioEventPolicy.java"),
                                     str(ROOT/"app/src/main/java/replay/app/FileWakeups.java"),
                                     str(ROOT/"tests/PersonalDocumentNamesTest.java"),
                                     str(ROOT/"tests/AudioEventPolicyTest.java"),
                                     str(ROOT/"tests/FileWakeupsTest.java"),
                                     str(ROOT/"app/src/main/java/replay/app/AdaptiveLayoutPolicy.java"),
                                     str(ROOT/"app/src/main/java/replay/app/EqProfileRecord.java"),
                                     str(ROOT/"tests/AdaptiveLayoutPolicyTest.java"),
                                     str(ROOT/"app/src/main/java/replay/app/LyricsAppearancePolicy.java"),
                                     str(ROOT/"tests/LyricsAppearancePolicyTest.java"),
                                     str(ROOT/"tests/EqProfileRecordTest.java"),
                                     str(ROOT/"tests/LyricsTest.java")],check=True)
            subprocess.run(["java","-cp",output,"replay.app.LyricsTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.PrefixTagsTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.LyricBatchIndexTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.MetadataPolicyTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.QualityVariantsTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.AlbumIdentityTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.AudioDspTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.SmartShuffleTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.SyncPolicyTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.PersonalDocumentNamesTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.AudioEventPolicyTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.FileWakeupsTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.AdaptiveLayoutPolicyTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.LyricsAppearancePolicyTest"],check=True)
            subprocess.run(["java","-cp",output,"replay.app.EqProfileRecordTest"],check=True)

if __name__=="__main__":
    unittest.main()
