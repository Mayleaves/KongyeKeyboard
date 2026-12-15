"""Dedicated AVD only. Grant RECEIVE_SMS on the disposable snapshot first.
For sms-source-locked use a secure test keyguard and unlock it when prompted.
Never send via a carrier, dump broadcasts or persist the synthetic PDU.
"""
import re
import subprocess
import threading


def fixtures(token, locked):
    # Values are synthetic and unique to this instrumentation. Force a split
    # inside the digits so extracting from just one segment cannot pass.
    def sample(n):
        return str(100000 + (int(token[:7], 16) + n) % 900000)
    if locked:
        return ['动态码 '+sample(n) for n in (5, 6)]
    return [
        '订单编号 '+sample(0),
        '登录码 '+sample(1),
        'Your verification code is '+sample(2),
        # This AVD puts 70 UCS-2 characters into the first segment.
        # The instrumented observer independently verifies a 3+3 split.
        '测'*63+'验证码 '+sample(3)+'。请勿转发。',
        sample(4)+' OTP '+sample(1),
        '验证码 '+sample(0),
    ]


def run_source(command, log, token, mode, summary):
    adb = command[:3]
    def query(*args):
        try:
            result = subprocess.run([*adb, *args], capture_output=True, timeout=15)
        except (OSError, subprocess.TimeoutExpired):
            # TimeoutExpired includes the command, which can contain the test body.
            raise RuntimeError('AVD command unavailable or timed out') from None
        if result.returncode:
            raise RuntimeError('AVD command failed')
        return result.stdout.decode(errors='replace').strip()
    if (not re.fullmatch(r'emulator-\d+', adb[2]) or query('shell','getprop','ro.kernel.qemu') != '1'
            or query('emu','avd','name').splitlines()[0] != 'Medium_Phone_API_37.0'
            or not summary['model'].startswith('sdk_')):
        raise RuntimeError('Only the dedicated test emulator can receive synthetic PDUs')
    for suffix, key in [('', 'apkSha256'), ('.test', 'testApkSha256')]:
        path = query('shell','pm','path','com.kongye.keyboard'+suffix).splitlines()[0].removeprefix('package:')
        if query('shell','sha256sum',path).split()[0] != summary[key]:
            raise RuntimeError('Installed APK differs from local build')
    batches = [] if mode == 'sms-resume-guards' else fixtures(token, mode.endswith('-locked'))
    sent = 0
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                          text=True, errors='replace') as proc, log.open('w', encoding='utf8') as out:
        watchdog = threading.Timer(300, proc.kill)
        watchdog.start()
        try:
            for line in proc.stdout:
                out.write(line)
                out.flush()
                if 'KONGYE_UNLOCK_TEST_AVD' in line:
                    print('Unlock the dedicated test AVD now', flush=True)
                match = re.search(r'KONGYE_PDU_'+token+r'_(\d+)\b', line)
                if not match:
                    continue
                if int(match[1]) != sent or sent >= len(batches):
                    raise RuntimeError('Unexpected injection sequence')
                # This AVD acknowledges "sms pdu" without radio delivery.
                # "sms send" performs actual segmentation in the emulator.
                if query('emu','sms','send','5550100',batches[sent]) != 'OK':
                    raise RuntimeError('AVD rejected synthetic SMS')
                sent += 1
        finally:
            watchdog.cancel()
            if proc.poll() is None and proc.stdout and not proc.stdout.closed:
                proc.wait(timeout=100)
    return (proc.returncode if sent == len(batches) else 1), log.read_text('utf8')
