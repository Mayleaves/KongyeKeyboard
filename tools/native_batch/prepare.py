"""Fetch verified, pinned headers/toolchain for the isolated native laboratory."""
from pathlib import Path
import argparse,hashlib,os,tarfile,urllib.request,zipfile

ROOT=Path(__file__).resolve().parents[2]
WORK=ROOT/'build/native-batch'
SOURCES={
 'fcitx5.zip':('https://codeload.github.com/fcitx/fcitx5/zip/16465b04f675105da9fde14e7087984bdc07a146','55a134d75ef673375c89b7a5e5578df62a95ed574c0d416cd7fca809e92408bb'),
 'libime.zip':('https://codeload.github.com/fcitx/libime/zip/7b638a433815ed7a29d9bcb8d59aed7366bd3b28','ffb1fc2887e14440fd13472c82eabd90c0c9648cfa254871bafce217842f7abe'),
 'fcitx5-chinese-addons.zip':('https://codeload.github.com/fcitx/fcitx5-chinese-addons/zip/9614900b591d180315144b14c529be756fa0e4da','098d5284017128f3345c18cdd8fbfbed3a5954102b301f382cc604020036a175'),
 'boost_1_86_0.tar.bz2':('https://archives.boost.io/release/1.86.0/source/boost_1_86_0.tar.bz2','1bed88e40401b2cb7a1f76d4bab499e352fa4d0c5f31c0dbae64e24d34d7513b'),
}
NDK=('https://dl.google.com/android/repository/android-ndk-r28-windows.zip','a561d7f0e2f2271fe387d0e8ea2a32afd52cfae257bcb487c860633fbebaec25')

def sha(path):
 with path.open('rb')as stream:return hashlib.file_digest(stream,'sha256').hexdigest()

def fetch(name,url,digest):
 target=WORK/name
 if target.exists()and sha(target)==digest:return target
 temporary=target.with_suffix(target.suffix+'.part');total=0;last=0
 with urllib.request.urlopen(url,timeout=60)as response,temporary.open('wb')as output:
  while block:=response.read(1024*1024):
   output.write(block);total+=len(block)
   if total-last>=100*1024*1024:print(f'{name}: {total//(1024*1024)} MiB',flush=True);last=total
 if sha(temporary)!=digest:raise RuntimeError('Checksum differs: '+name)
 os.replace(temporary,target);print('Verified '+name,flush=True);return target

def main():
 parser=argparse.ArgumentParser(__doc__);parser.add_argument('--toolchains',type=Path,default=Path('E:/Vibe Coding/Android/Toolchains'));args=parser.parse_args()
 WORK.mkdir(parents=True,exist_ok=True)
 for name,(url,digest)in SOURCES.items():fetch(name,url,digest)
 ndk=args.toolchains.resolve()/'android-ndk-r28'
 if not(ndk/'toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe').exists():
  archive=fetch('android-ndk-r28-windows.zip',*NDK);args.toolchains.mkdir(parents=True,exist_ok=True)
  with zipfile.ZipFile(archive)as source:
   for info in source.infolist():
    if not(args.toolchains.resolve()/info.filename).resolve().is_relative_to(args.toolchains.resolve()):raise RuntimeError('Unsafe NDK path')
   source.extractall(args.toolchains)
 if '28.0.13004108'not in(ndk/'source.properties').read_text(encoding='utf-8'):raise RuntimeError('NDK revision differs')
 boost=(WORK/'boost').resolve();boost.mkdir(exist_ok=True)
 if not(boost/'boost/version.hpp').exists():
  with tarfile.open(WORK/'boost_1_86_0.tar.bz2','r:bz2')as source:
   for info in source:
    if not info.isfile()or not info.name.startswith('boost_1_86_0/boost/'):continue
    target=(boost/info.name.removeprefix('boost_1_86_0/')).resolve()
    if not target.is_relative_to(boost):raise RuntimeError('Unsafe Boost header path')
    target.parent.mkdir(parents=True,exist_ok=True);target.write_bytes(source.extractfile(info).read())
 if '"1_86"'not in(boost/'boost/version.hpp').read_text(encoding='utf-8'):raise RuntimeError('Boost version differs')
 print('Native laboratory inputs ready: '+str(ndk),flush=True)
if __name__=='__main__':main()
