"""Actual deadline probes; WSL uses the same route as the normal runner."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import time
import uuid
from owned_process import run_owned

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--distribution', required=True)
    parser.add_argument('--wsl-user')
    args = parser.parse_args()
    output = ROOT/'runs/repairs-v1'/('process-'+uuid.uuid4().hex)
    output.mkdir(parents=True)
    results = []
    prefix = ['wsl', '-d', args.distribution]
    if args.wsl_user:
        prefix += ['-u', args.wsl_user]
    prefix += ['--exec']
    for route in ['windows', 'wsl']:
        marker = output/(route+'-late.txt')
        native_marker = str(marker)
        interpreter = sys.executable
        launch = []
        if route == 'wsl':
            native_marker = subprocess.check_output(prefix+['wslpath', '-a', str(marker)], text=True).strip()
            interpreter = 'python3'
            launch = prefix
        child = 'import time,pathlib; time.sleep(3); pathlib.Path('+repr(native_marker)+').write_text("late")'
        parent = 'import subprocess,time; subprocess.Popen(['+repr(interpreter)+',"-c",'+repr(child)+']); time.sleep(10)'
        with (output/(route+'.log')).open('wb') as log:
            code = run_owned(launch+[interpreter, '-c', parent], timeout=1, cwd=ROOT, stdout=log)
            normal = run_owned(launch+[interpreter, '-c', 'print("normal completion")'], timeout=5, cwd=ROOT, stdout=log)
        time.sleep(3.2)
        assert code == 124 and normal == 0 and not marker.exists(), (route, code, normal, marker.exists())
        results.append({'route': route, 'timeout_exit': code, 'normal_exit': normal, 'delayed_marker': False,
                        'wait_after_timeout_seconds': 3.2})
    (output/'checks.json').write_text(json.dumps(results, indent=2)+'\n')
    print(json.dumps({'status': 'PASS', 'checks': results, 'evidence': str(output)}, indent=2))


if __name__ == '__main__':
    main()
