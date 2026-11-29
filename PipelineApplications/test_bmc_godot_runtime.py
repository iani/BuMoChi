"""Real headless Godot + UDP tests; no production scene/pipeline is touched."""
import json
import os
from pathlib import Path
import shutil
import socket
import struct
import subprocess
import tempfile
import time
import unittest

GODOT = os.environ.get('GODOT', shutil.which('godot') or '/Applications/Godot.app/Contents/MacOS/Godot')
RUNTIME = Path(__file__).with_name('bmc_godot_runtime.gd').resolve()


def osc(address, *args):
    def string(value):
        data = value.encode() + b'\0'
        return data + b'\0' * (-len(data) % 4)
    tags = ',' + ''.join('s' if isinstance(v, str) else 'i' if isinstance(v, int) else 'f' for v in args)
    return string(address) + string(tags) + b''.join(
        string(v) if isinstance(v, str) else struct.pack('>i' if isinstance(v, int) else '>f', v) for v in args)


@unittest.skipUnless(Path(GODOT).is_file(), 'Godot executable unavailable')
class RuntimeTests(unittest.TestCase):
    def test_visibility_transform_and_ignored_packets(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'project.godot').write_text('[application]\nconfig/name="BmcRuntimeTest"\n[rendering]\nrenderer/rendering_method="gl_compatibility"\n')
            (root / 'watch.gd').write_text('''extends Node3D
var avatar: Node3D
func _ready():
    avatar = $Avatar
func _process(_dt):
    var file = FileAccess.open("res://state.json", FileAccess.WRITE)
    file.store_string(JSON.stringify({"visible": avatar.is_visible_in_tree(), "x": avatar.global_position.x, "y": avatar.global_position.y, "z": avatar.global_position.z}))
    file.close()
''')
            (root / 'main.tscn').write_text('''[gd_scene load_steps=2 format=3]
[ext_resource type="Script" path="res://watch.gd" id="1"]
[node name="Stage" type="Node3D"]
script = ExtResource("1")
[node name="Avatar" type="Node3D" parent="."]
''')
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
                sock.bind(('127.0.0.1', 0))
                port = sock.getsockname()[1]
            ready = root / 'ready'
            with (root / 'runtime.log').open('w+') as log:
                process = subprocess.Popen([GODOT, '--headless', '--path', str(root), '--script', str(RUNTIME), '--', '--bmc-scene', 'res://main.tscn', '--bmc-ready', str(ready), '--bmc-control-port', str(port)], stdout=log, stderr=subprocess.STDOUT)
                try:
                    deadline = time.monotonic() + 8
                    while not ready.exists() and process.poll() is None and time.monotonic() < deadline:
                        time.sleep(.05)
                    log.flush(); log.seek(0)
                    self.assertTrue(ready.exists(), log.read())
                    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
                        def send(message):
                            sock.sendto(message, ('127.0.0.1', port))
                            time.sleep(.15)
                        def state():
                            for _ in range(20):
                                try:
                                    return json.loads((root / 'state.json').read_text())
                                except (ValueError, FileNotFoundError):
                                    time.sleep(.01)
                            self.fail('No scene state')
                        send(osc('/bmc/avatar/visible', 'Avatar', 0))
                        self.assertFalse(state()['visible'])
                        send(osc('/bmc/avatar/transform', 'Avatar', 1., 2., 3., 0., 0., 0., 1.))
                        self.assertEqual([state()[k] for k in ('x', 'y', 'z')], [1., 2., 3.])
                        send(osc('/bmc/avatar/visible', 'Avatar', 1))
                        self.assertTrue(state()['visible'])
                        for packet in (b'bad', osc('/bmc/unknown', 'Avatar'), osc('/bmc/avatar/transform', 'Avatar', 9.)):
                            send(packet)
                        self.assertIsNone(process.poll())
                        self.assertEqual(state()['x'], 1.)
                finally:
                    process.terminate()
                    process.wait(timeout=5)

if __name__ == '__main__':
    unittest.main()
