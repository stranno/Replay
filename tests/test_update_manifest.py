import hashlib
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
ABIS = ('arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86', 'universal')

class ManifestTest(unittest.TestCase):
    def run_generator(self, missing=None, cert='a'*64):
        with tempfile.TemporaryDirectory() as temp:
            src = pathlib.Path(temp)/'src'
            out = pathlib.Path(temp)/'out'
            src.mkdir()
            for abi in ABIS:
                if abi != missing:
                    (src/f'app-{abi}-debug.apk').write_bytes(abi.encode())
            env = dict(os.environ, REPLAY_VERIFIED_CERT_SHA256=cert, REPLAY_BUILD_CODE='12345', GITHUB_SHA='b'*40)
            result = subprocess.run([sys.executable, str(ROOT/'.github/scripts/update_manifest.py'), str(src), str(out)], cwd=ROOT, env=env, capture_output=True)
            if missing or len(cert)!=64:
                self.assertNotEqual(result.returncode, 0)
                self.assertFalse((out/'replay-update.json').exists())
                return
            self.assertEqual(result.returncode, 0, result.stderr.decode())
            meta = json.loads((out/'replay-update.json').read_text())
            self.assertEqual(meta['package'], 'replay.app')
            self.assertEqual(meta['versionCode'], 12345)
            self.assertEqual(meta['signingCertSha256'], cert)
            self.assertEqual(set(meta['assets']), set(ABIS))
            for abi, asset in meta['assets'].items():
                content = (out/asset['name']).read_bytes()
                self.assertEqual(content, abi.encode())
                self.assertEqual(asset['size'], len(content))
                self.assertEqual(asset['sha256'], hashlib.sha256(content).hexdigest())
    def test_assets(self): self.run_generator()
    def test_missing_abi(self): self.run_generator(missing='x86')
    def test_invalid_cert(self): self.run_generator(cert='bad')
