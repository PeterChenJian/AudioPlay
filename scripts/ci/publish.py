# scripts/ci/publish.py v1.9.13 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-18T15:25:42+08:00
# updated: 2026-12-18T15:25:42+08:00
# desc: 只发布与标签同一提交的生产签名 APK 和已验收桌面包，逐项核对远端摘要。

import hashlib
import json
import os
from pathlib import Path
import subprocess
import zipfile

repo = os.environ['GITHUB_REPOSITORY']
tag = os.environ['GITHUB_REF_NAME']
commit = os.environ['GITHUB_SHA']
out = Path('build/release')
meta = dict(line.split('=', 1) for line in Path('version.properties').read_text().splitlines() if line.startswith('app.'))
version = meta['app.version']


def gh(*args):
    """Run gh release with string arguments. Return stdout. Raise CalledProcessError on failure."""
    return subprocess.check_output(['gh', 'release', *args, '--repo', repo], text=True)


def digest(file):
    """Hash a Path. Return SHA-256 hex. Raise OSError on read failure."""
    with file.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def draft():
    """Read the staged release. Return its assets. Raise ValueError for an unrelated or public release."""
    data = json.loads(gh('view', tag, '--json', 'assets,isDraft,isPrerelease,targetCommitish,tagName'))
    if not data['isDraft'] or data['isPrerelease'] or data['tagName'] != tag or data['targetCommitish'] != commit:
        raise ValueError('Expected a draft for the exact tagged commit')
    return {item['name']: item['digest'] for item in data['assets']}


if tag != 'v'+version or commit != subprocess.check_output(['git','rev-parse','HEAD'],text=True).strip():
    raise ValueError('Tag or commit mismatch')
info = json.loads((out/'build-info.json').read_text())
record = json.loads(subprocess.check_output(['node','tools/fingerprint.mjs']))
if record != json.loads((out/'source-fingerprint.json').read_text()):
    raise ValueError('Source record mismatch')
signed = 'android-release.json'
assets = draft()
for name in ['PPlayer.apk', signed]:
    if name not in assets:
        raise ValueError('Stage the local signed release with scripts/ci/stage.sh')
    gh('download', tag, '--pattern', name, '--dir', str(out))
android = json.loads((out/signed).read_text())
for data in [info, android]:
    if data['commit'] != commit or any(data[k] != record[k] for k in ['version','workId','sourceSha256']):
        raise ValueError('Build provenance mismatch')
apk = out/'PPlayer.apk'
bt = Path(os.environ['ANDROID_HOME'])/'build-tools/34.0.0'
if not (bt/'apksigner').exists():
    subprocess.run([bt.parents[1]/'cmdline-tools/latest/bin/sdkmanager','build-tools;34.0.0'],check=True)
cert = Path('docs/release-cert.sha256').read_text().strip()
signatures = subprocess.check_output([bt/'apksigner','verify','--print-certs',apk],text=True)
if 'Signer #1 certificate SHA-256 digest: '+cert not in signatures.splitlines() or android['certSha256'] != cert:
    raise ValueError('Wrong release certificate')
if android['buildType'] != 'release' or android['sha256'] != digest(apk):
    raise ValueError('Invalid production APK')
with zipfile.ZipFile(apk) as package:
    if record['sourceSha256'].encode() not in package.read('classes.dex'):
        raise ValueError('Embedded source digest mismatch')
info['tools']['android'] = android['tools']
info['artifacts'] = []
for ext,count,signing in [('.apk',1,'release'),('.exe',1,'unsigned'),('.deb',1,'unsigned'),('.pkg',2,'ad hoc app, unsigned package')]:
    files = sorted(out.glob('*'+ext))
    if len(files) != count:
        raise ValueError('Incomplete installer set')
    for file in files:
        if ext != '.apk' and not file.name.startswith('PPlayer-'+version+'-'):
            raise ValueError(file.name)
        info['artifacts'].append(dict(asset=file.name,sha256=digest(file),bytes=file.stat().st_size,signing=signing))
info['artifacts'][0]['certSha256'] = cert
(out/'build-info.json').write_text(json.dumps(info,ensure_ascii=False,indent=2)+'\n')
(out/'SHA256SUMS.txt').write_text(''.join(digest(f)+'  '+f.name+'\n' for f in sorted(out.iterdir()) if f.name!='SHA256SUMS.txt'))
expected = {p.name:'sha256:'+digest(p) for p in out.iterdir()}
if any(expected.get(name) != sha for name,sha in assets.items()):
    raise ValueError('Conflicting draft assets')
missing = sorted(set(expected)-set(assets))
if missing:
    gh('upload',tag,*(str(out/name) for name in missing))
if draft() != expected:
    raise ValueError('Uploaded digest mismatch')
gh('edit',tag,'--draft=false','--latest')
