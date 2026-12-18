# scripts/ci/windows.py v1.9.13 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-18T15:21:58+08:00
# updated: 2026-12-18T15:21:58+08:00
# desc: 根据打包目录生成可逆的 NSIS 文件清单并逐文件验收解包结果。

import json
import os
from pathlib import Path
import shutil
import subprocess

root = Path.cwd()
work = root/'build/installer'
work.mkdir(exist_ok=True)
out = root/'build/release'
out.mkdir(exist_ok=True)
info = json.loads((root/'build/ports-work/build-info.json').read_text())
packed = root/'build/ports-work/packed/PPlayer-win32-x64'
assert (packed/'PPlayer.exe').is_file()
commands = []
for item in sorted(packed.rglob('*'), reverse=True):
    name = str(item.relative_to(packed)).replace('/', '\\').replace('$', '$$')
    action = 'RMDir' if item.is_dir() else 'Delete'
    commands.append(f'{action} "$INSTDIR\\{name}"')
(work/'remove-files.nsh').write_text('\n'.join(commands)+'\n', encoding='utf-8-sig')
(work/'license.txt').write_text((root/'LICENSE').read_text(),encoding='utf-8-sig')
shutil.copy2('scripts/ci/windows.nsi',work)
nsis = Path(os.environ['NSISDIR']).resolve()
subprocess.run([nsis/'linux/makensis','-V2','-DVERSION='+info['version'],
                '-DAUTHOR='+info['author'],'-DCOPYRIGHT='+info['copyright'],'windows.nsi'],cwd=work,check=True)
exe = out/('PPlayer-'+info['version']+'-Windows-x64-Setup.exe')
verify = work/'verify'
subprocess.run(['7zz','x','-y','-o'+str(verify),exe],check=True)
for item in packed.rglob('*'):
    if item.is_file() and item.read_bytes() != (verify/item.relative_to(packed)).read_bytes():
        raise ValueError(item)
