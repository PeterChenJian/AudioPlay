# ports/tools/verify.py v1.9.10 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-15T19:20:51+08:00
# updated: 2026-12-17T09:32:33+08:00
# desc: 重新计算源码指纹并核对桌面和 Apple 工程中的作品编号与构建清单。

from pathlib import Path
import hashlib
import json
import plistlib
import struct
import subprocess
import tempfile
import zipfile
import xml.etree.ElementTree as ET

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
    """Verify built-in audio and source assets. read maps names to bytes, desktop selects native glue. Returns None. Raises on any mismatch."""
    for path in (work/'web').iterdir():
        assert path.read_bytes() == read(path.name), path.name
    config=json.loads(read('config.js').decode().removeprefix('const CONFIG='))
    assert config['info']==expected and len(config['strings'])==7
    if desktop:
        assert json.loads(read('package.json'))['version']==version
        for path in (root/'ports/desktop').iterdir():
            assert path.read_bytes()==read(path.name), path.name
        assert read('node_modules/music-metadata/package.json')
        assert read('cover.png').startswith(b'\x89PNG')

for system in ('Windows-x64','macOS-x64','macOS-arm64','iOS-iPadOS-Xcode'):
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
            assert project.count('isa = PBXNativeTarget;')==2 and 'Embed App Extensions' in project
            ET.fromstring(z.read(base+'PPlayer.xcodeproj/xcshareddata/xcschemes/PPlayer.xcscheme'))
            for source in (root/'ports/ios').glob('*.swift'):
                assert source.name in project and source.read_bytes()==z.read(base+source.name)
            subprocess.run(['bash','-n'],input=z.read(base+'build-unsigned.sh'),check=True)
    print('PASS',file.name)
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
