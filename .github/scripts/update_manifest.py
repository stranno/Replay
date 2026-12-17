"""Generate Replay's release assets from verified APKs."""
import hashlib
import json
import os
import pathlib
import re
import shutil
import sys

src, out = map(pathlib.Path, sys.argv[1:3])
out.mkdir(parents=True, exist_ok=True)
assets = {}
for abi in ('arm64-v8a', 'armeabi-v7a', 'x86_64', 'x86', 'universal'):
    source = src / f'app-{abi}-debug.apk'
    target = out / f'replay-{abi}.apk'
    shutil.copyfile(source, target)
    with target.open('rb') as f:
        digest = hashlib.file_digest(f, 'sha256').hexdigest()
    assets[abi] = {'name': target.name, 'size': target.stat().st_size, 'sha256': digest}
cert = os.environ['REPLAY_VERIFIED_CERT_SHA256']
if not re.fullmatch(r'[0-9a-f]{64}', cert):
    raise SystemExit('Invalid verified certificate fingerprint')
metadata = {'schema': 1, 'package': 'replay.app', 'signingCertSha256': cert,
            'versionCode': int(os.environ['REPLAY_BUILD_CODE']),
            'versionName': re.search(r'versionName\s*=\s*"([^"]+)"', pathlib.Path('app/build.gradle.kts').read_text()).group(1),
            'commit': os.environ['GITHUB_SHA'], 'assets': assets}
(out / 'replay-update.json').write_text(json.dumps(metadata, indent=2) + '\n', encoding='utf-8')
