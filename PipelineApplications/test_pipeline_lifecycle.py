"""Lifecycle regression tests (POSIX; requires local UDP and ps access)."""
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch
import bmc_pipeline_lifecycle as lifecycle

APP = Path(__file__).resolve().parent


class LifecycleTests(unittest.TestCase):
    def test_reset_selects_only_this_installations_helpers(self):
        listing = (f"101 python3 -u {APP}/BunrakuOSCEncoder.py --listen-port 39537\n"
                   "102 python3 /tmp/other/BunrakuOSCEncoder.py\n"
                   "103 /Applications/SuperCollider.app/Contents/MacOS/sclang\n")
        with patch.object(lifecycle.subprocess, 'check_output', return_value=listing):
            self.assertEqual(lifecycle.pipeline_pids(), {101})

    def test_inherited_socket_is_closed_before_exec(self):
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
            sock.bind(('127.0.0.1', 0))
            code = ('import os,sys\ntry: os.fstat(int(sys.argv[1]))\n'
                    'except OSError: sys.exit(0)\nelse: sys.exit(1)')
            result = subprocess.run(
                [sys.executable, str(APP / 'bmc_pipeline_lifecycle.py'), '--',
                 sys.executable, '-c', code, str(sock.fileno())],
                pass_fds=(sock.fileno(),), timeout=10)
            self.assertEqual(result.returncode, 0)

    def test_parent_exit_releases_pipeline_ports(self):
        ports = []
        for _ in range(2):
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
                sock.bind(('127.0.0.1', 0))
                ports.append(sock.getsockname()[1])
        parent = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(30)'])
        with tempfile.TemporaryDirectory() as logs:
            pipeline = subprocess.Popen([
                '/bin/bash', str(APP / 'start_bumochi_pipeline.sh'),
                '--no-godot-service', '--parent-pid', str(parent.pid),
                '--encoder-port', str(ports[0]), '--decoder-port', str(ports[1]),
                '--log-dir', logs], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
            try:
                deadline = time.monotonic() + 10
                occupied = set()
                while time.monotonic() < deadline and len(occupied) < 2:
                    self.assertIsNone(pipeline.poll())
                    for port in ports:
                        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
                            try:
                                sock.bind(('127.0.0.1', port))
                            except OSError:
                                occupied.add(port)
                    time.sleep(0.1)
                self.assertEqual(len(occupied), 2)
                parent.terminate()
                parent.wait(timeout=5)
                output, _ = pipeline.communicate(timeout=15)
                self.assertEqual(pipeline.returncode, 0, output)
                for port in ports:
                    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
                        sock.bind(('127.0.0.1', port))
            finally:
                if parent.poll() is None:
                    parent.terminate()
                parent.wait(timeout=5)
                if pipeline.poll() is None:
                    pipeline.terminate()
                pipeline.communicate(timeout=15)


if __name__ == '__main__':
    unittest.main()
