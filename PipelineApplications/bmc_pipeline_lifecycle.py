#!/usr/bin/env python3
"""Close inherited SC sockets, or stop this checkout's POSIX pipeline processes."""
import argparse
import os
from pathlib import Path
import resource
import signal
import subprocess
import time


def close_inherited_fds():
    limit = resource.getrlimit(resource.RLIMIT_NOFILE)[1]
    os.closerange(3, int(limit if limit != resource.RLIM_INFINITY else 1048576))


def pipeline_pids():
    app = Path(__file__).resolve().parent
    names = {'start_bumochi_pipeline.sh', 'BunrakuOSCEncoder.py',
             'BunrakuOSCDecoder.py', 'bmc_godot_service.py', 'OscGroupClient'}
    output = subprocess.check_output(['ps', '-axo', 'pid=,command='], text=True)
    found = set()
    for row in output.splitlines():
        pid, _, command = row.strip().partition(' ')
        # ps does not quote paths containing spaces. Locate the complete script
        # path ending at the known filename, then resolve extension symlinks.
        for name in names:
            end = command.find('/' + name)
            if end < 0:
                continue
            end += len(name) + 1
            for start in range(end):
                if command[start] == '/' and (start == 0 or command[start - 1] == ' '):
                    candidate = Path(command[start:end]).resolve()
                    owned = candidate == app / name
                    if name == 'OscGroupClient':
                        owned = candidate.is_relative_to(app.parent / 'HelperAppsAndExamples/OSCGroups')
                    if owned:
                        found.add(int(pid))
                        break
    return found - {os.getpid()}


def reset():
    pids = pipeline_pids()
    for pid in pids:
        try:
            os.kill(pid, signal.SIGTERM)
        except ProcessLookupError:
            pass
    deadline = time.monotonic() + 10
    while pids and time.monotonic() < deadline:
        pids &= pipeline_pids()
        if pids:
            time.sleep(0.1)
    for pid in pids & pipeline_pids():
        try:
            os.kill(pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
    deadline = time.monotonic() + 3
    while pipeline_pids() and time.monotonic() < deadline:
        time.sleep(0.1)
    if pipeline_pids():
        raise RuntimeError('Pipeline processes did not stop')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--reset', action='store_true')
    parser.add_argument('command', nargs=argparse.REMAINDER)
    args = parser.parse_args()
    close_inherited_fds()
    if args.reset:
        reset()
    else:
        command = args.command
        if command and command[0] == '--':
            command = command[1:]
        os.execvp(command[0], command)
