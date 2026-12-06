"""Run only the isolated, synthetic native batch laboratory, never the real IME."""
from pathlib import Path
from datetime import datetime,timezone,timedelta
import argparse,json,msvcrt,subprocess,uuid
import re

ROOT=Path(__file__).resolve().parents[2]
ADB=Path('D:/Program/Android/Sdk/platform-tools/adb.exe')
LAB='com.kongye.keyboard.batchlab'
MAIN='com.kongye.keyboard'
def normalized(component):
 package,separator,service=component.partition('/')
 return package+'/'+(package+service if service.startswith('.')else service)if separator else component

def main():
 parser=argparse.ArgumentParser(__doc__);parser.add_argument('--serial',required=True);parser.add_argument('--install',action='store_true');parser.add_argument('--physical-authorized',action='store_true');parser.add_argument('--ui',action='store_true');parser.add_argument('--matrix',action='store_true');args=parser.parse_args()
 if not args.serial.startswith('emulator-')and not args.physical_authorized:parser.error('Physical device requires explicit authorization')
 base=ROOT/'build/pinyin41';base.mkdir(exist_ok=True)
 with (base/'daily.lock').open('a+b')as guard:
  guard.seek(0);guard.write(b'1');guard.flush();guard.seek(0);msvcrt.locking(guard.fileno(),msvcrt.LK_NBLCK,1)
  folder=base/datetime.now(timezone(timedelta(hours=8))).strftime('%Y-%m-%d')/(datetime.now().strftime('%H%M%S')+'-batch-'+uuid.uuid4().hex[:6]);folder.mkdir(parents=True)
  print('Report directory: '+str(folder),flush=True)
  def adb(*command,timeout=360):
   return subprocess.run([str(ADB),'-s',args.serial,*command],text=True,capture_output=True,encoding='utf-8',errors='replace',timeout=timeout)
  def productionState():
   p=adb('shell','dumpsys','package',MAIN);assert p.returncode==0
   versions=[line.strip()for line in p.stdout.splitlines()if 'versionName='in line or 'versionCode='in line]
   current=adb('shell','settings','get','secure','default_input_method');assert current.returncode==0
   enabled=adb('shell','ime','list','-s');assert enabled.returncode==0
   return {'versions':versions,'defaultInputMethod':current.stdout.strip(),'labEnabled':any(normalized(line.strip())==LAB+'/'+MAIN+'.KongyeIME'for line in enabled.stdout.splitlines())}
  before=productionState();summary={'status':'RUNNING','serial':args.serial,'package':LAB,'productionBefore':before};token=uuid.uuid4().hex
  try:
   metadata=json.loads((ROOT/'app/build/outputs/apk/release/output-metadata.json').read_text(encoding='utf-8'))
   assert metadata['applicationId']==LAB,'Refusing installation of a non-laboratory application'
   for e in metadata['elements']:assert e['versionName'].endswith('-native-lab')
   abi=adb('shell','getprop','ro.product.cpu.abi').stdout.strip();arch='arm64-v8a'if'arm64'in abi else'x86_64'
   if args.install:
    for name,path in [('app',ROOT/f'app/build/outputs/apk/release/app-{arch}-release.apk'),('test',ROOT/'app/build/outputs/apk/androidTest/release/app-release-androidTest.apk')]:
     p=adb('install','-r',str(path));(folder/f'install-{name}.log').write_text(p.stdout+p.stderr,encoding='utf-8');assert p.returncode==0 and 'Success'in p.stdout,'Laboratory installation failed'
   adb('shell','am','force-stop',LAB+'.test')
   if not normalized(before['defaultInputMethod']).startswith(LAB+'/'):adb('shell','am','force-stop',LAB)
   p=adb('shell','am','instrument','-w','-e','mode','native-batch-matrix-lab'if args.matrix else'native-batch-ui-lab'if args.ui else'native-batch-lab','-e','runToken',token,'-e','phoneUiAuthorized',str(args.physical_authorized).lower(),LAB+'.test/'+MAIN+'.OfflineResourcesCheck',timeout=600 if args.matrix else 360)
   (folder/'native-batch-lab.log').write_text(p.stdout+p.stderr,encoding='utf-8')
   pull=adb('pull',f'/sdcard/Android/data/{LAB}/files/native-batch-lab/results.json',str(folder/'native-batch-lab.json'))
   assert pull.returncode==0,'No laboratory report'
   data=json.loads((folder/'native-batch-lab.json').read_text(encoding='utf-8'));summary['result']=data
   assert data['runToken']==token and data['complete']and data['package']==LAB,'Stale or incomplete laboratory report'
   assert p.returncode==0 and'INSTRUMENTATION_CODE: -1'in p.stdout and'FAILED:'not in p.stdout,'Laboratory instrumentation failed'
   assert data['passed']and data['settingsPreserved']and data['personalDataPreserved'],data['error']
   summary['status']='PASSED'
  except Exception as error:summary.update(status='FAILED',error=str(error))
  finally:
   after=productionState()
   if normalized(after['defaultInputMethod'])!=normalized(before['defaultInputMethod']):
    original=before['defaultInputMethod']
    if re.fullmatch(r'[A-Za-z0-9_.]+/[A-Za-z0-9_.]+',original):
     adb('shell','ime','enable',original);adb('shell','ime','set',original);summary['hostRestoredInputMethod']=True
   after=productionState()
   if not before['labEnabled']and after['labEnabled']and normalized(after['defaultInputMethod'])==normalized(before['defaultInputMethod']):adb('shell','ime','disable',LAB+'/'+MAIN+'.KongyeIME')
   adb('shell','am','force-stop',LAB+'.test')
   if not normalized(before['defaultInputMethod']).startswith(LAB+'/'):adb('shell','am','force-stop',LAB)
   for name in ['progress.json','timeout-threads.txt']:
    adb('pull',f'/sdcard/Android/data/{LAB}/files/native-batch-lab/{name}',str(folder/name))
   summary['productionAfter']=productionState()
   current=summary['productionAfter']
   summary['productionUnchanged']=current['versions']==before['versions']and current['labEnabled']==before['labEnabled']and normalized(current['defaultInputMethod'])==normalized(before['defaultInputMethod'])
   if not summary['productionUnchanged']:summary.update(status='FAILED',error='Production version or default IME changed')
   (folder/'summary.json').write_text(json.dumps(summary,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
   print('FINAL '+summary['status']+' '+str(folder/'summary.json'),flush=True)
  return 0 if summary['status']=='PASSED'else 1
if __name__=='__main__':raise SystemExit(main())
