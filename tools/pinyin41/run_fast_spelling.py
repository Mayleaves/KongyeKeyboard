"""Synthetic reported spelling diagnostics on a dedicated emulator."""
from pathlib import Path
from datetime import datetime,timezone,timedelta
import argparse,hashlib,json,msvcrt,subprocess,uuid
ROOT=Path(__file__).resolve().parents[2];ADB='D:/Program/Android/Sdk/platform-tools/adb.exe';PKG='com.kongye.keyboard'
def main():
 p=argparse.ArgumentParser(__doc__);p.add_argument('--serial',required=True);p.add_argument('--install',action='store_true');p.add_argument('--mode',choices=['fast-spelling-probe','slip-coverage-probe','compound-slip-probe'],default='fast-spelling-probe');a=p.parse_args()
 if not a.serial.startswith('emulator-'):p.error('Dedicated emulator only; no private phone editor')
 base=ROOT/'build/pinyin41';now=datetime.now(timezone(timedelta(hours=8)))
 with(base/'daily.lock').open('a+b')as lock:
  lock.seek(0);lock.write(b'1');lock.flush();lock.seek(0);msvcrt.locking(lock.fileno(),msvcrt.LK_NBLCK,1)
  folder=base/now.strftime('%Y-%m-%d')/(now.strftime('%H%M%S')+'-spelling-'+uuid.uuid4().hex[:6]);folder.mkdir(parents=True);print('Report directory: '+str(folder),flush=True)
  s={'status':'RUNNING','serial':a.serial,'purpose':'Diagnostic coverage and ranking observations; no claim that reported targets pass.'};old=None
  def adb(*cmd):return subprocess.run([ADB,'-s',a.serial,*cmd],text=True,capture_output=True,encoding='utf-8',errors='replace',timeout=180)
  def save():(folder/'summary.json').write_text(json.dumps(s,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
  save()
  try:
   assert adb('shell','getprop','ro.product.model').stdout.strip().startswith('sdk_')
   old=adb('shell','settings','get','secure','default_input_method').stdout.strip();assert '/'in old
   latin=next(x.strip()for x in adb('shell','ime','list','-s').stdout.splitlines()if 'inputmethod.latin'in x);adb('shell','ime','set',latin)
   metadata=json.loads((ROOT/'app/build/outputs/apk/release/output-metadata.json').read_text(encoding='utf-8'));assert metadata['applicationId']==PKG;s['version']=metadata['elements'][0]['versionName']
   for name,path in [('app',ROOT/'app/build/outputs/apk/release/app-x86_64-release.apk'),('test',ROOT/'app/build/outputs/apk/androidTest/release/app-release-androidTest.apk')]:
    s[name+'Sha256']=hashlib.sha256(path.read_bytes()).hexdigest()
    if a.install:
     r=adb('install','-r',str(path));(folder/('install-'+name+'.log')).write_text(r.stdout+r.stderr,encoding='utf-8');assert r.returncode==0 and'Success'in r.stdout
   adb('shell','am','force-stop',PKG+'.test');adb('shell','am','force-stop',PKG)
   token=uuid.uuid4().hex;r=adb('shell','am','instrument','-w','-e','mode',a.mode,'-e','runToken',token,PKG+'.test/'+PKG+'.OfflineResourcesCheck');(folder/'instrumentation.log').write_text(r.stdout+r.stderr,encoding='utf-8')
   target=folder/'probe.json';pull=adb('pull',f'/sdcard/Android/data/{PKG}/files/{a.mode}/results.json',str(target));assert pull.returncode==0
   d=json.loads(target.read_text(encoding='utf-8'));s['result']=d;assert d['runToken']==token and d['complete']and d['error']==''and d['settingsPreserved']and d['personalDataPreserved']
   assert r.returncode==0 and'INSTRUMENTATION_CODE: -1'in r.stdout and'FAILED:'not in r.stdout
   s['status']='DIAGNOSTIC_COMPLETED'
  except Exception as e:s.update(status='FAILED',error=str(e))
  finally:
   adb('shell','am','force-stop',PKG+'.test');adb('shell','am','force-stop',PKG)
   if old:adb('shell','ime','set',old)
   s['restoredInputMethod']=adb('shell','settings','get','secure','default_input_method').stdout.strip()
   if old and s['restoredInputMethod']!=old:s.update(status='FAILED',error='Input method restoration failed')
   save();print('FINAL '+s['status'],flush=True)
  return 1 if s['status']=='FAILED'else 0
if __name__=='__main__':raise SystemExit(main())
