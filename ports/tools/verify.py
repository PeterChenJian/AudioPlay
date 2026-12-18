# ports/tools/verify.py v1.9.12 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-15T19:20:51+08:00
# updated: 2026-12-18T15:14:36+08:00
# desc: 核验 iOS 16 的 Debug 和 Release 配置及提交资料，避免再次排除 iPhone X。

from pathlib import Path
import hashlib
import json
import plistlib
import struct
import argparse
import subprocess
import tempfile
import zipfile
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser()
parser.add_argument('--apple-only', action='store_true')
apple_only = parser.parse_args().apple_only

root = Path(__file__).resolve().parents[2]
meta = dict(line[4:].split('=',1) for line in (root/'version.properties').read_text().splitlines() if line.startswith('app.'))
version = meta['version']
prefix = f"{meta['name']}-{version}"
out = root / 'build' / prefix
work = root / 'build/ports-work'
expected = json.loads((work/'build-info.json').read_text())
record = json.loads(subprocess.check_output(['node', str(root/'tools/fingerprint.mjs')]))
assert record == json.loads((out/'source-fingerprint.json').read_text())
assert expected['sourceSha256'] == record['sourceSha256'] and expected['workId'] == record['workId']

def check_manifest(file):
    """Check file integrity and source identity against the build record. file is a Path. Returns None. Raises for missing or inconsistent metadata."""
    manifest = json.loads(Path(str(file)+'.build-info.json').read_text())
    digest = hashlib.sha256(file.read_bytes()).hexdigest()
    assert manifest['asset'] == file.name and manifest['sha256'] == digest
    assert Path(str(file)+'.sha256').read_text().strip() == digest+'  '+file.name
    assert all(manifest[key] == expected[key] for key in ('commit','built','tools','sourceSha256'))
    assert all(manifest[key] == value for key,value in meta.items())

def check_web(read, desktop=True):
    """Verify bundled audio, privacy text and source assets. read maps names to bytes, desktop selects native glue. Returns None. Raises on any mismatch."""
    for path in (work/'web').iterdir():
        assert path.read_bytes() == read(path.name), path.name
    config=json.loads(read('config.js').decode().removeprefix('const CONFIG='))
    assert config['info']==expected and len(config['strings'])==7
    assert set(config['privacy']) == {'zh','en'}
    assert all('peter.chen@30tech.net' in body for body in config['privacy'].values())
    if desktop:
        assert json.loads(read('package.json'))['version']==version
        for path in (root/'ports/desktop').iterdir():
            assert path.read_bytes()==read(path.name), path.name
        assert read('node_modules/music-metadata/package.json')
        assert read('cover.png').startswith(b'\x89PNG')

systems = ['iOS-iPadOS-Xcode']
if not apple_only:
    systems.extend(['Windows-x64','macOS-x64','macOS-arm64'])
for system in systems:
    file=out/(prefix+'-'+system+'.zip')
    check_manifest(file)
    with zipfile.ZipFile(file) as z:
        assert z.testzip() is None
        assert not any(name.endswith('/smoke.cjs') for name in z.namelist())
        if system.startswith('Windows'):
            exe=next(n for n in z.namelist() if n.endswith('/PPlayer.exe'))
            with z.open(exe) as handle:
                header=handle.read(4096)
            pe=struct.unpack_from('<I',header,60)[0]
            assert header[:2]==b'MZ' and header[pe:pe+6]==b'PE\0\0\x64\x86'
            base=exe.rsplit('/',1)[0]+'/resources/app/'
            check_web(lambda path:z.read(base+path))
        elif system.startswith('macOS'):
            base='PPlayer.app/Contents/'
            plist=plistlib.loads(z.read(base+'Info.plist'))
            assert plist['CFBundleIdentifier']==meta['applicationId'] and plist['CFBundleShortVersionString']==version
            assert plist['CFBundleExecutable']=='PPlayer'
            exe=base+'MacOS/PPlayer'
            assert z.getinfo(exe).external_attr>>16 & 0o111
            magic,cpu=struct.unpack_from('<II',z.read(exe))
            assert magic==0xfeedfacf and cpu==(0x100000c if system.endswith('arm64') else 0x1000007)
            assert z.getinfo(base+'Frameworks/Electron Framework.framework/Versions/Current').external_attr>>16 & 0o170000 == 0o120000
            check_web(lambda path:z.read(base+'Resources/app/'+path))
        else:
            base='PPlayer-Apple/'
            check_web(lambda path:z.read(base+'web/'+path),False)
            for target in ['Player','Widget']:
                plist=plistlib.loads(z.read(base+target+'.plist'))
                assert plist['CFBundleShortVersionString']==version and plist['CFBundleVersion']==meta['versionCode']
            project=z.read(base+'PPlayer.xcodeproj/project.pbxproj').decode()
            assert project.count('IPHONEOS_DEPLOYMENT_TARGET = "16.0";') == 2
            assert project.count('IPHONEOS_DEPLOYMENT_TARGET =') == 2
            assert project.count('TARGETED_DEVICE_FAMILY = "1,2";') == 2
            assert project.count('isa = PBXNativeTarget;')==2 and 'Embed App Extensions' in project
            manifest = z.read(base+'PrivacyInfo.xcprivacy')
            assert manifest == (root/'ports/ios/PrivacyInfo.xcprivacy').read_bytes()
            privacy = plistlib.loads(manifest)
            assert privacy['NSPrivacyTracking'] is False and privacy['NSPrivacyCollectedDataTypes'] == []
            assert privacy['NSPrivacyAccessedAPITypes'] == [{
                'NSPrivacyAccessedAPIType': 'NSPrivacyAccessedAPICategoryUserDefaults',
                'NSPrivacyAccessedAPITypeReasons': ['1C8F.1']}]
            for target in ('Player','Widget'):
                key = hashlib.sha256((target+'BuildPrivacyInfo.xcprivacy').encode()).hexdigest()[:24].upper()
                assert project.count(key) == 2
            ET.fromstring(z.read(base+'PPlayer.xcodeproj/xcshareddata/xcschemes/PPlayer.xcscheme'))
            for source in (root/'ports/ios').glob('*.swift'):
                assert source.name in project and source.read_bytes()==z.read(base+source.name)
            subprocess.run(['bash','-n'],input=z.read(base+'build-unsigned.sh'),check=True)
    print('PASS',file.name)
materials = out/(prefix+'-AppStore.zip')
check_manifest(materials)
with zipfile.ZipFile(materials) as z:
    assert z.testzip() is None
    fields = json.loads(z.read('apple-fields.json'))
    assert fields['minimumOSVersion'] == '16.0'
    assert fields['commit'] == expected['commit'] and fields['version'] == version
    assert fields['build'] == meta['versionCode'] and fields['bundleId'] == meta['applicationId']
    assert fields['widgetId'] == fields['bundleId']+'.widget' and fields['appGroup'] == 'group.'+fields['bundleId']
    assert set(fields['localizations']) == {'en-US','zh-Hans'}
    assert 'No sign-in' in fields['reviewNotes']
    for entry in fields['localizations'].values():
        assert 0 < len(entry['keywords'].encode()) <= 100 and len(entry['name']) <= 30
    for doc in ['privacy','support','store','submission']:
        assert z.read(doc+'.md').decode() == (root/'docs/apple'/(doc+'.md')).read_text()
    for page in ('privacy.html','support.html'):
        text = z.read(page).decode()
        assert 'peter.chen@30tech.net' in text and 'zh-Hans' in text and '<script' not in text
    assert 'href="privacy.html"' in z.read('support.html').decode()
print('PASS',materials.name)
if apple_only:
    print('commit',expected['commit'])
    raise SystemExit(0)

revision=next(line.split('=',1)[1] for line in (root/'version.properties').read_text().splitlines() if line.startswith('deb.revision='))
deb_version=version+'-'+revision
file=out/(prefix+'-'+revision+'-Ubuntu-amd64.deb')
assert json.loads(Path(str(file)+'.build-info.json').read_text())['debVersion']==deb_version
check_manifest(file)
for prop,value in [('Version',deb_version),('Package','pplayer'),('Architecture','amd64')]:
    assert subprocess.check_output(['dpkg-deb','--field',file,prop],text=True).strip()==value
with tempfile.TemporaryDirectory() as tmp:
    subprocess.run(['dpkg-deb','-x',file,tmp],check=True)
    package=Path(tmp)/'opt/PPlayer'
    # 解包者通常是文件所有者，必须检查其他用户的权限位，不能仅依赖 os.access。
    for item in Path(tmp).rglob('*'):
        if item.is_symlink():
            continue
        required=0o005 if item.is_dir() else 0o004
        assert item.stat().st_mode & required == required, item
    assert (package/'PPlayer').stat().st_mode & 0o001
    desktop=Path(tmp)/'usr/share/applications/pplayer.desktop'
    assert 'Exec=/opt/PPlayer/PPlayer' in desktop.read_text().splitlines()
    assert (Path(tmp)/'usr/share/icons/hicolor/512x512/apps/pplayer.png').is_file()
    subprocess.run(['desktop-file-validate',desktop],check=True)
    assert (package/'PPlayer').read_bytes()[:4]==b'\x7fELF'
    assert not (package/'resources/app/smoke.cjs').exists()
    check_web(lambda path:(package/'resources/app'/path).read_bytes())
print('PASS',file.name)
print('commit',expected['commit'])
