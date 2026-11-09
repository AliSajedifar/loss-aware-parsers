"""A deadline for one stage, including its Windows tree or WSL process session."""
import os
from pathlib import Path
import signal
import subprocess
import sys
import time


def run_owned(command, *, timeout, cwd, stdout, env=None):
    command = list(map(str, command))
    split = next((i+1 for i, value in enumerate(command) if value in ('--', '--exec')), 0)
    wsl = Path(command[0]).stem.lower() == 'wsl' and split != 0
    if wsl:
        prefix = command[:split]
        script = subprocess.check_output(prefix+['wslpath', '-a', str(Path(__file__).resolve())], text=True).strip()
        command = prefix+['python3', script, '--linux', str(timeout), *command[split:]]
    process = subprocess.Popen(command, cwd=cwd, env=env, stdout=stdout, stderr=subprocess.STDOUT,
                               start_new_session=os.name != 'nt')
    try:
        code = process.wait(timeout=timeout+15 if wsl else timeout)
    except subprocess.TimeoutExpired:
        if os.name == 'nt':
            subprocess.run(['taskkill', '/PID', str(process.pid), '/T', '/F'], stdout=stdout, stderr=subprocess.STDOUT)
        else:
            os.killpg(process.pid, signal.SIGKILL)
        process.wait()
        code = 124
    if code == 124:
        stdout.write(b'Runner timeout; owned stage terminated; orchestration exit 124.\n')
        stdout.flush()
    return code


def linux_main(timeout, command):
    # Subreaping permits waiting for grandchildren after terminating the group.
    import ctypes
    if ctypes.CDLL(None, use_errno=True).prctl(36, 1, 0, 0, 0) != 0:
        raise OSError('Cannot enable child subreaping')
    process = subprocess.Popen(command, start_new_session=True)
    try:
        return process.wait(timeout=timeout)
    except subprocess.TimeoutExpired:
        for sig in (signal.SIGTERM, signal.SIGKILL):
            try:
                os.killpg(process.pid, sig)
            except ProcessLookupError:
                pass
            if sig == signal.SIGTERM:
                time.sleep(0.2)
        process.wait()
        while True:
            try:
                os.waitpid(-1, 0)
            except ChildProcessError:
                break
        return 124


if __name__ == '__main__':
    if sys.argv[1] != '--linux':
        raise SystemExit('Internal Linux stage supervisor')
    raise SystemExit(linux_main(float(sys.argv[2]), sys.argv[3:]))
