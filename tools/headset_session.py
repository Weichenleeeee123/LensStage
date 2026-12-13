"""Connect an already running LensStage Test process to local developer accounts via USB."""
import json
from pathlib import Path
import subprocess
import sys
import time


def main(serial):
    package = 'com.lensstage.app.device'
    env = {}
    for line in (Path(__file__).resolve().parents[1] / '.env').read_text(encoding='utf-8-sig').splitlines():
        key, sep, value = line.strip().partition('=')
        if sep and not key.startswith('#'):
            env[key.strip()] = value.strip().strip('"').strip("'")
    data = dict(llm=env['DEEPSEEK_API_KEY'], base=env['VERTEX_PROXY_URL'], token=env['VERTEX_PROXY_ACCESS_TOKEN'])
    if not all(data.values()) or not data['base'].startswith('https://'):
        raise SystemExit("Incomplete developer configuration")
    adb = ['adb', '-s', serial, 'shell', '-T']
    for _ in range(20):
        status = subprocess.run(adb + ['run-as', package, 'test', '-p', 'files/headset-session'],
                                capture_output=True, timeout=5)
        if status.returncode == 0:
            break
        time.sleep(.5)
    else:
        raise SystemExit("Open LensStage Test on the target headset first")
    # Only the private FIFO receives the payload. Never put credentials in argv or logs.
    cmd = "run-as com.lensstage.app.device sh -c 'test -p files/headset-session && cat > files/headset-session'"
    subprocess.run(adb + [cmd], input=(json.dumps(data) + '\n').encode(), check=True, timeout=8)
    for _ in range(10):
        pid = subprocess.check_output(adb + ['pidof', package], text=True).strip()
        if pid.isdigit():
            events = subprocess.check_output(adb + ['logcat', '-d', '--pid=' + pid, '-s', 'LensStageSession:I'])
            if b'Ready: direct LLM, private media, trial off' in events:
                print('LensStage Test connected for this process.')
                return
        time.sleep(.3)
    raise SystemExit("The test app did not confirm the connection")


if __name__ == '__main__':
    main(sys.argv[1])
