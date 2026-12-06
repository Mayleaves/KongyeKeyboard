"""Build a pinned addon and manifests for bundled use or the isolated laboratory."""
from pathlib import Path
import argparse,hashlib,json,subprocess,zipfile

ROOT=Path(__file__).resolve().parents[2]
WORK=ROOT/'build/native-batch'
PINS={
 'fcitx5.zip':'55a134d75ef673375c89b7a5e5578df62a95ed574c0d416cd7fca809e92408bb',
 'libime.zip':'ffb1fc2887e14440fd13472c82eabd90c0c9648cfa254871bafce217842f7abe',
 'fcitx5-chinese-addons.zip':'098d5284017128f3345c18cdd8fbfbed3a5954102b301f382cc604020036a175',
}

def main():
 p=argparse.ArgumentParser(__doc__);p.add_argument('--ndk',type=Path,required=True);args=p.parse_args()
 sources=WORK/'src';sources.mkdir(parents=True,exist_ok=True)
 for name,digest in PINS.items():
  archive=WORK/name
  if hashlib.sha256(archive.read_bytes()).hexdigest()!=digest:raise RuntimeError('Upstream source digest differs: '+name)
  with zipfile.ZipFile(archive)as z:
   for info in z.infolist():
    if not (sources/info.filename).resolve().is_relative_to(sources.resolve()):raise RuntimeError('Unsafe source path')
   z.extractall(sources)
 fcitx=sources/'fcitx5-16465b04f675105da9fde14e7087984bdc07a146'
 ime=sources/'libime-7b638a433815ed7a29d9bcb8d59aed7366bd3b28'
 addons=sources/'fcitx5-chinese-addons-9614900b591d180315144b14c529be756fa0e4da'
 generated=WORK/'include'
 for folder,stem,macro in [('fcitx','fcitxcore','FCITXCORE'),('fcitx-utils','fcitxutils','FCITXUTILS'),('fcitx-config','fcitxconfig','FCITXCONFIG'),
   ('libime/core','libimecore','LIBIMECORE'),('libime/pinyin','libimepinyin','LIBIMEPINYIN'),('libime/table','libimetable','LIBIMETABLE')]:
  target=generated/folder/(stem+'_export.h');target.parent.mkdir(parents=True,exist_ok=True)
  target.write_text(f'#pragma once\n#define {macro}_EXPORT __attribute__((visibility("default")))\n#define {macro}_NO_EXPORT __attribute__((visibility("hidden")))\n#define {macro}_DEPRECATED __attribute__((deprecated))\n#define {macro}_DEPRECATED_EXPORT {macro}_EXPORT {macro}_DEPRECATED\n',encoding='utf-8')
 clang=args.ndk/'toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe'
 if '28.0.13004108' not in (args.ndk/'source.properties').read_text(encoding='utf-8'):raise RuntimeError('Use the matching NDK 28.0.13004108')
 runtimePins=json.loads((ROOT/'tools/native_batch/runtime-pins.json').read_text(encoding='utf-8'))
 includes=[generated,fcitx/'src/lib',ime/'src',addons/'im/pinyin',WORK/'boost']
 results=[]
 with zipfile.ZipFile(ROOT/'app/libs/fcitx5-0.1.3.aar')as archive:
  for name,digest in runtimePins.items():
   if hashlib.sha256(archive.read(name)).hexdigest()!=digest:raise RuntimeError('Pinned runtime differs: '+name)
  for abi,target in [('arm64-v8a','aarch64-linux-android26'),('x86_64','x86_64-linux-android26')]:
   libraries=WORK/'libs'/abi;libraries.mkdir(parents=True,exist_ok=True)
   for n in archive.namelist():
    if n.startswith('jni/'+abi+'/')and n.endswith('.so'):(libraries/Path(n).name).write_bytes(archive.read(n))
   output=ROOT/'app/build/nativeBatchAssets/native-batch'/abi/'libkongyebatch.so';output.parent.mkdir(parents=True,exist_ok=True)
   command=[str(clang),'--target='+target,'-std=c++20','-O2','-fPIC','-shared','-fvisibility=hidden','-nostdlib++',str(ROOT/'tools/native_batch/bridge.cpp')]
   for include in includes:command+=['-I',str(include)]
   command+=['-L',str(libraries),'-lFcitx5Core','-lFcitx5Utils','-lFcitx5Config','-lIMECore','-lIMEPinyin','-lfcx_shared','-Wl,-z,defs','-Wl,-z,max-page-size=16384','-o',str(output)]
   subprocess.run(command,check=True)
   results.append({'abi':abi,'file':str(output.relative_to(ROOT)),'sha256':hashlib.sha256(output.read_bytes()).hexdigest()})
   bundled=ROOT/'app/build/generated/nativeBatchJniLibs'/abi/'libkongyebatch.so';bundled.parent.mkdir(parents=True,exist_ok=True);bundled.write_bytes(output.read_bytes())
   print('Built '+abi,flush=True)
 (WORK/'build-manifest.json').write_text(json.dumps({'ndk':str(args.ndk),'sourcePins':PINS,'artifacts':results},indent=2)+'\n',encoding='utf-8')
 assets=ROOT/'app/build/nativeBatchAssets/native-batch'
 (assets/'manifest.json').write_text((WORK/'build-manifest.json').read_text(encoding='utf-8'),encoding='utf-8')
 (assets/'runtime-pins.json').write_text(json.dumps(runtimePins,indent=2),encoding='utf-8')
 support=ROOT/'app/build/generated/nativeBatchAssets/native-batch-support.json';support.parent.mkdir(parents=True,exist_ok=True)
 support.write_text(json.dumps({'abiVersion':1,'runtimePins':runtimePins,'artifacts':[{'abi':a['abi'],'sha256':a['sha256']}for a in results]},indent=2)+'\n',encoding='utf-8')
 manifest=ROOT/'app/build/nativeBatchManifest/AndroidManifest.xml';manifest.parent.mkdir(parents=True,exist_ok=True)
 manifest.write_text((ROOT/'app/src/main/AndroidManifest.xml').read_text(encoding='utf-8-sig').replace('android:label="@string/app_name"','android:label="空叶原生实验"'),encoding='utf-8')
if __name__=='__main__':main()
