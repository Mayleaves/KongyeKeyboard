"""Record only the isolated SDK emulator under run_daily's device lock."""
from contextlib import contextmanager
import re
import subprocess


@contextmanager
def record(adb, serial, token, folder, mode):
    if not re.fullmatch(r'emulator-\d+', serial) or not re.fullmatch(r'[a-f0-9]{32}', token):
        raise ValueError('Only a dedicated emulator and a fresh run token can be recorded')
    prefix = [str(adb), '-s', serial]

    def run(*args):
        return subprocess.check_output(prefix + list(args), timeout=45).decode('utf-8', 'replace').strip()

    if (run('shell', 'getprop ro.hardware') != 'ranchu' or
            not run('shell', 'getprop ro.product.model').startswith('sdk_') or
            run('shell', 'settings get secure default_input_method') != 'com.kongye.keyboard/.KongyeIME' or
            run('shell', 'pidof screenrecord || true')):
        raise RuntimeError('Unexpected emulator or active recorder')
    remote = f'/sdcard/flow-{token}.mp4'
    target = folder / (mode + '.mp4')
    with (folder / (mode + '-record.log')).open('wb') as log:
        proc = subprocess.Popen(prefix + ['shell', f'echo $$; exec screenrecord --time-limit 100 --bit-rate 12000000 {remote}'],
                                stdout=subprocess.PIPE, stderr=log)
        pid = proc.stdout.readline().strip().decode('ascii')
        if not pid.isdigit():
            raise RuntimeError('Recorder did not report its PID')
        try:
            yield
        finally:
            if proc.poll() is None:
                cmd = run('shell', f'cat /proc/{pid}/cmdline || true').split('\x00')
                if cmd[0].split('/')[-1] != 'screenrecord' or remote not in cmd:
                    raise RuntimeError('Cannot confirm ownership of recorder')
                run('shell', f'kill -2 {pid}')
            data, _ = proc.communicate(timeout=20)
            log.write(data)
            run('pull', remote, str(target))
            if target.stat().st_size < 1024:
                raise RuntimeError('Missing recording')
            run('shell', 'rm', remote)
