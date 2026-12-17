"""Compile and execute the actual pure Java policy using the CI JDK."""
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT=pathlib.Path(__file__).resolve().parents[1]

class PrefetchPolicyTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("java"),"Java runtime required")
    def test_prefetch_policy(self):
        # Some stripped JDK installations retain the compiler module but not the javac launcher.
        if shutil.which("javac"):
            compiler=["javac"]
        else:
            modules=subprocess.check_output(["java","--list-modules"],text=True)
            if "jdk.compiler@" not in modules:
                self.skipTest("JDK compiler module required")
            compiler=["java","-m","jdk.compiler/com.sun.tools.javac.Main"]
        with tempfile.TemporaryDirectory() as output:
            subprocess.run(compiler+["-d",output,str(ROOT/"app/src/main/java/replay/app/PrefetchPolicy.java"),
                                     str(ROOT/"tests/PrefetchPolicyTest.java")],check=True)
            subprocess.run(["java","-cp",output,"replay.app.PrefetchPolicyTest"],check=True)

if __name__=="__main__":
    unittest.main()
