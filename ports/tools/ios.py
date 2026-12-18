# ports/tools/ios.py v1.9.12 | author: Peter | copyright (c) 2026 Peter
# created: 2026-12-15T19:20:51+08:00
# updated: 2026-12-18T15:14:36+08:00
# desc: 生成 iOS 16 通用应用和小组件工程，在 Mac 编译后检查实际最低系统要求。

from pathlib import Path
import hashlib
import html
import re
import json
import plistlib
import shutil
import stat
import zipfile

root = Path(__file__).resolve().parents[2]
work = root / 'build' / 'ports-work'
info = json.loads((work / 'build-info.json').read_text())
version = info['version']
code = str(info['versionCode'])
name = info['name']
bundle = info['applicationId']
minimum_os = '16.0'
out = root / 'build' / (name + '-' + version)
project = work / 'Apple'
if project.exists():
    shutil.rmtree(project)
shutil.copytree(root / 'ports/ios', project)
shutil.copytree(work / 'web', project / 'web')
shutil.copyfile(work / 'build-info.json', project / 'build-info.json')
xcode = project / (name + '.xcodeproj')
xcode.mkdir()
(project / 'Shared.swift').write_text('enum Shared {\n    static let group = "group.' + bundle + '"\n    static let kind = "' + bundle + '.widget"\n}\n')
meta = {'version': 1, 'author': 'xcode'}
assets = project / 'Assets.xcassets'
assets.mkdir()
(assets / 'Contents.json').write_text(json.dumps({'info': meta}))
for icon, asset, image in [('AppIcon.appiconset', work / 'ios-icon.png', {'platform':'ios','size':'1024x1024'}), ('Record.imageset',root / 'ports/icon.png',{'scale':'1x'})]:
    folder = assets / icon
    folder.mkdir()
    shutil.copyfile(asset,folder / 'Icon.png')
    (folder / 'Contents.json').write_text(json.dumps({'info':meta,'images':[dict(image,filename='Icon.png',idiom='universal')]}))
for target in ['Player','Widget']:
    plist = dict(CFBundleName='$(PRODUCT_NAME)',CFBundleDisplayName=name,CFBundleDevelopmentRegion='en',CFBundleExecutable='$(EXECUTABLE_NAME)',CFBundleIdentifier='$(PRODUCT_BUNDLE_IDENTIFIER)',CFBundleInfoDictionaryVersion='6.0',CFBundleShortVersionString=version,CFBundleVersion=code)
    if target=='Player':
        plist.update(CFBundlePackageType='APPL',UILaunchScreen={},UIBackgroundModes=['audio'],CFBundleURLTypes=[dict(CFBundleURLSchemes=['pplayer'],CFBundleURLName=bundle)],UISupportedInterfaceOrientations=['UIInterfaceOrientationPortrait','UIInterfaceOrientationPortraitUpsideDown','UIInterfaceOrientationLandscapeLeft','UIInterfaceOrientationLandscapeRight'])
    else:
        plist.update(CFBundlePackageType='XPC!',NSExtension=dict(NSExtensionPointIdentifier='com.apple.widgetkit-extension'))
    (project / (target+'.plist')).write_bytes(plistlib.dumps(plist))
(project / 'Player.entitlements').write_bytes(plistlib.dumps({'com.apple.security.application-groups':['group.'+bundle]}))

objects = {}
def uid(key):
    """Produce a deterministic Xcode id. key is a unique logical name. Returns a hex string. No exceptions."""
    return hashlib.sha256(key.encode()).hexdigest()[:24].upper()

def obj(key,kind,**props):
    """Register a PBX object by key, kind and fields. Returns its id. Raises ValueError on duplicate keys."""
    ident=uid(key)
    if ident in objects:
        raise ValueError(key)
    objects[ident]=dict(isa=kind,**props)
    return ident

def settings(key,values):
    """Build configurations for a given key and settings dictionary. Returns configuration list id. Raises ValueError on duplicate keys."""
    ids=[]
    for mode in ('Debug','Release'):
        config=dict(values,SWIFT_OPTIMIZATION_LEVEL='-Onone' if mode=='Debug' else '-O')
        ids.append(obj(key+mode,'XCBuildConfiguration',name=mode,buildSettings=config))
    return obj(key+'Config','XCConfigurationList',buildConfigurations=ids,defaultConfigurationIsVisible=0,defaultConfigurationName='Release')

refs={}
for file,kind in [('PrivacyInfo.xcprivacy','text.xml'),('Player.swift','sourcecode.swift'),('Widget.swift','sourcecode.swift'),('Shared.swift','sourcecode.swift'),('LocalSpectrum.swift','sourcecode.swift'),('web','folder'),('Assets.xcassets','folder.assetcatalog'),('Player.plist','text.plist.xml'),('Widget.plist','text.plist.xml'),('Player.entitlements','text.plist.entitlements')]:
    refs[file]=obj(file,'PBXFileReference',path=file,lastKnownFileType=kind,sourceTree='<group>')
products=[]
targets=[]
for target,suffix,kind,sources,resources in [
    ('Widget','.appex','app-extension',['Widget.swift','Shared.swift'],['Assets.xcassets']),
    ('Player','.app','application',['Player.swift','LocalSpectrum.swift','Shared.swift'],['web','Assets.xcassets'])]:
    resources.append("PrivacyInfo.xcprivacy")
    app=target=='Player'
    product=name if app else name+'Widget'
    ref=obj(product+suffix,'PBXFileReference',explicitFileType='wrapper.application' if app else 'wrapper.app-extension',includeInIndex=0,path=product+suffix,sourceTree='BUILT_PRODUCTS_DIR')
    products.append(ref)
    phases=[]
    for phase,files in [('Sources',sources),('Frameworks',[]),('Resources',resources)]:
        ids=[obj(target+'Build'+f,'PBXBuildFile',fileRef=refs[f]) for f in files]
        phases.append(obj(target+phase,'PBX'+phase+'BuildPhase',buildActionMask=2147483647,files=ids,runOnlyForDeploymentPostprocessing=0))
    deps=[]
    if app:
        embed=obj('embed','PBXBuildFile',fileRef=products[0],settings={'ATTRIBUTES':['RemoveHeadersOnCopy']})
        phases.append(obj('copy','PBXCopyFilesBuildPhase',buildActionMask=2147483647,files=[embed],dstPath='',dstSubfolderSpec=13,name='Embed App Extensions',runOnlyForDeploymentPostprocessing=0))
        proxy=obj('proxy','PBXContainerItemProxy',containerPortal=uid('Project'),proxyType=1,remoteGlobalIDString=targets[0],remoteInfo=name+'Widget')
        deps.append(obj('dependency','PBXTargetDependency',target=targets[0],targetProxy=proxy))
    values=dict(PRODUCT_NAME=product,PRODUCT_BUNDLE_IDENTIFIER=bundle if app else bundle+'.widget',INFOPLIST_FILE=target+'.plist',MARKETING_VERSION=version,CURRENT_PROJECT_VERSION=code,CODE_SIGN_ENTITLEMENTS='Player.entitlements',CODE_SIGN_STYLE='Automatic',LD_RUNPATH_SEARCH_PATHS='$(inherited) @executable_path/Frameworks @executable_path/../../Frameworks')
    if app:
        values.update(ASSETCATALOG_COMPILER_APPICON_NAME='AppIcon')
    else:
        values.update(SKIP_INSTALL='YES',APPLICATION_EXTENSION_API_ONLY='YES')
    targets.append(obj(target+'Target','PBXNativeTarget',buildConfigurationList=settings(target,values),buildPhases=phases,buildRules=[],dependencies=deps,name=product,productName=product,productReference=ref,productType='com.apple.product-type.'+kind))
productsGroup=obj('Products','PBXGroup',children=products,name='Products',sourceTree='<group>')
group=obj('Group','PBXGroup',children=list(refs.values())+[productsGroup],sourceTree='<group>')
proj=obj('Project','PBXProject',buildConfigurationList=settings('Project',dict(SDKROOT='iphoneos',SUPPORTED_PLATFORMS='iphoneos iphonesimulator',TARGETED_DEVICE_FAMILY='1,2',IPHONEOS_DEPLOYMENT_TARGET=minimum_os,SWIFT_VERSION='5.0',CLANG_ENABLE_MODULES='YES')),compatibilityVersion='Xcode 14.0',developmentRegion='en',hasScannedForEncodings=0,knownRegions=['en','Base'],mainGroup=group,productRefGroup=productsGroup,projectDirPath='',projectRoot='',targets=targets[::-1])

def encode(value, depth=0):
    """Serialize a PBX value at indentation depth. Returns OpenStep text. Raises TypeError on non-JSON values."""
    indent='\t'*depth
    if value is objects:
        parts = ['{']
        for kind in sorted({item['isa'] for item in objects.values()}):
            parts.append('/* Begin '+kind+' section */')
            for ident, fields in objects.items():
                if fields['isa']==kind:
                    parts.append('\t\t'+ident+' = '+encode(fields,2)+';')
            parts.append('/* End '+kind+' section */')
        return '\n'.join(parts)+'\n\t}'
    if isinstance(value,dict):
        return '{\n'+''.join(indent+'\t'+k+' = '+encode(v,depth+1)+';\n' for k,v in value.items())+indent+'}'
    if isinstance(value,list):
        return '(\n'+''.join(indent+'\t'+encode(item,depth+1)+',\n' for item in value)+indent+')'
    if isinstance(value,str) and (value in objects or value.startswith('PBX') or value.startswith('XC')):
        return value
    return json.dumps(value,ensure_ascii=False)

(xcode/'project.pbxproj').write_text('// !$*UTF8*$!\n'+encode(dict(archiveVersion=1,classes={},objectVersion=56,objects=objects,rootObject=proj))+'\n')
scheme=xcode/'xcshareddata/xcschemes'
scheme.mkdir(parents=True)
reference=f'<BuildableReference BuildableIdentifier="primary" BlueprintIdentifier="{targets[1]}" BuildableName="{name}.app" BlueprintName="{name}" ReferencedContainer="container:{name}.xcodeproj"/>'
(scheme/(name+'.xcscheme')).write_text(f'''<?xml version="1.0" encoding="UTF-8"?>
<Scheme LastUpgradeVersion="1600" version="1.7">
<BuildAction parallelizeBuildables="YES" buildImplicitDependencies="YES"><BuildActionEntries>
<BuildActionEntry buildForTesting="YES" buildForRunning="YES" buildForProfiling="YES" buildForArchiving="YES" buildForAnalyzing="YES">{reference}</BuildActionEntry>
</BuildActionEntries></BuildAction>
<LaunchAction buildConfiguration="Debug" selectedDebuggerIdentifier="Xcode.DebuggerFoundation.Debugger.LLDB" selectedLauncherIdentifier="Xcode.DebuggerFoundation.Launcher.LLDB"><BuildableProductRunnable runnableDebuggingMode="0">{reference}</BuildableProductRunnable></LaunchAction>
<ArchiveAction buildConfiguration="Release" revealArchiveInOrganizer="YES"/>
</Scheme>''')
script=project/'build-unsigned.sh'
script.write_text(f'''#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
for sdk in iphonesimulator iphoneos; do
    xcodebuild -project {name}.xcodeproj -scheme {name} -configuration Release -sdk "$sdk" -derivedDataPath "build/$sdk" CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO build
    dir="build/$sdk/Build/Products/Release-$sdk"
    test -d "$dir/{name}.app/PlugIns/{name}Widget.appex"
    for bundle in "$dir/{name}.app" "$dir/{name}.app/PlugIns/{name}Widget.appex"; do
        test "$(plutil -extract MinimumOSVersion raw "$bundle/Info.plist")" = "{minimum_os}"
        plutil -lint "$bundle/PrivacyInfo.xcprivacy"
        test "$(plutil -extract NSPrivacyAccessedAPITypes.0.NSPrivacyAccessedAPITypeReasons.0 raw "$bundle/PrivacyInfo.xcprivacy")" = "1C8F.1"
    done
    cp build-info.json "$dir/build-info.json"
    xcodebuild -version >"$dir/xcode-version.txt"
done
''')
script.chmod(script.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
archive=out / f'{name}-{version}-iOS-iPadOS-Xcode.zip'
with zipfile.ZipFile(archive,'w',zipfile.ZIP_DEFLATED) as z:
    for file in sorted(project.rglob('*')):
        if file.is_file():
            z.write(file,'PPlayer-Apple/'+str(file.relative_to(project)))
sha=hashlib.sha256(archive.read_bytes()).hexdigest()
Path(str(archive)+'.build-info.json').write_text(json.dumps(dict(info,asset=archive.name,artifact='xcode-project',compiled=False,sha256=sha),indent=2,ensure_ascii=False))
Path(str(archive)+'.sha256').write_text(sha+'  '+archive.name+'\n')
print(archive,sha)

# Keep store copy, reviewer notes and deployable pages outside the runtime bundle.
documents = root/'docs/apple'
store = (documents/'store.md').read_text()
guide = (documents/'submission.md').read_text()
fields = dict(minimumOSVersion=minimum_os,version=version,build=code,commit=info['commit'],copyright=info['copyright'],
              bundleId=bundle,widgetId=bundle+'.widget',appGroup='group.'+bundle,
              reviewNotes=guide.split('## App Review Notes\n\n')[1].split('\n## ')[0].strip(),
              localizations={})
keys = ['name','subtitle','keywords','promotionalText','description','whatsNew','betaDescription','whatToTest']
for lang,section in zip(['zh-Hans','en-US'],store.split('\n## ')[1:],strict=True):
    values = [block.split('\n',1)[1].strip() for block in section.split('\n### ')[1:]]
    entry = dict(zip(keys,values,strict=True))
    for key,limit in zip(keys,[30,30,100,170,4000,4000,4000,4000],strict=True):
        value = entry[key]
        if not value or len(value.encode('utf-8') if key=='keywords' else value) > limit:
            raise ValueError(f'Invalid {lang} {key}')
    fields['localizations'][lang] = entry
materials = out/f'{name}-{version}-AppStore.zip'
with zipfile.ZipFile(materials,'w',zipfile.ZIP_DEFLATED) as z:
    z.write(work/'ios-icon.png','AppIcon-1024.png')
    z.writestr('apple-fields.json',json.dumps(fields,indent=2,ensure_ascii=False))
    for doc in ['submission','store','privacy','support']:
        page = (documents/(doc+'.md')).read_text()
        z.writestr(doc+'.md',page)
        if doc not in ('privacy','support'):
            continue
        title = 'PPlayer · '+('Privacy Policy · 隐私政策' if doc=='privacy' else 'Support · 技术支持')
        blocks = ['<!doctype html><html lang="en"><meta charset="utf-8">',
                  '<meta name="viewport" content="width=device-width,initial-scale=1">',
                  '<title>'+title+'</title><style>body{font:17px/1.7 system-ui;max-width:46rem;margin:auto;padding:2rem 6%;color:#192839}a{color:#006659}h1,h2,h3{line-height:1.3;margin-top:1.6em}li{margin:.7em 0}h1{margin-top:.5em}</style><body><main>']
        language = 'en'
        listing = False
        for line in page.split('-->',1)[1].splitlines():
            if not line.strip():
                continue
            if line == '## 简体中文':
                language = 'zh-Hans'
            bullet = line.startswith('- ')
            if listing != bullet:
                blocks.append('<ul>' if bullet else '</ul>')
                listing = bullet
            tag = 'li' if bullet else 'h'+str(len(line.split()[0])) if line.startswith('#') else 'p'
            text = html.escape(line.removeprefix('- ').lstrip('# '))
            text = re.sub(r'\*\*(.+?)\*\*',r'<strong>\1</strong>',text)
            text = re.sub(r'\[([^\]]+)\]\((mailto:[^)]*|privacy\.md)\)',r'<a href="\2">\1</a>',text).replace('privacy.md','privacy.html')
            blocks.append(f'<{tag} lang="{language}">{text}</{tag}>')
        if listing:
            blocks.append('</ul>')
        z.writestr(doc+'.html','\n'.join(blocks+['</main></body></html>']))
digest = hashlib.sha256(materials.read_bytes()).hexdigest()
Path(str(materials)+'.build-info.json').write_text(json.dumps(dict(info,asset=materials.name,artifact='app-store-materials',sha256=digest),indent=2,ensure_ascii=False))
Path(str(materials)+'.sha256').write_text(digest+'  '+materials.name+'\n')
print(materials,digest)
