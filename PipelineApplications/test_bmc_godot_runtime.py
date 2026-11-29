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
            root = Path(directory) / 'assets' / 'GodotProjects' / 'Test'
            root.mkdir(parents=True)
            (root / 'project.godot').write_text('[application]\nconfig/name="BmcRuntimeTest"\n[rendering]\nrenderer/rendering_method="gl_compatibility"\n')
            (root / 'watch.gd').write_text('''extends Node3D
var avatar: Node3D
func _ready():
    avatar = $Avatar
func _process(_dt):
    var file = FileAccess.open("res://state.json", FileAccess.WRITE)
    file.store_string(JSON.stringify({"visible": avatar.is_visible_in_tree(), "x": avatar.global_position.x, "y": avatar.global_position.y, "z": avatar.global_position.z, "camera_x": $Camera.global_position.x, "camera_y": $Camera.global_position.y, "camera_z": $Camera.global_position.z, "fits": _fits(), "camera_fov": $Camera.fov, "camera_forward_x": -$Camera.global_basis.z.x, "active_camera": str(get_viewport().get_camera_3d().name)}))
    file.close()
func _fits():
    var mesh = avatar.get_node("Body")
    var camera = $Camera
    var rect = get_viewport().get_visible_rect()
    for i in range(8):
        var point = mesh.global_transform * mesh.get_aabb().get_endpoint(i)
        if camera.is_position_behind(point) or not rect.has_point(camera.unproject_position(point)):
            return false
    return true
''')
            (root / 'main.tscn').write_text('''[gd_scene load_steps=3 format=3]
[ext_resource type="Script" path="res://watch.gd" id="1"]
[sub_resource type="BoxMesh" id="BodyMesh"]
size = Vector3(1, 2, 0.5)
[node name="Stage" type="Node3D"]
script = ExtResource("1")
[node name="Avatar" type="Node3D" parent="."]
[node name="Body" type="MeshInstance3D" parent="Avatar"]
position = Vector3(0, 1, 0)
mesh = SubResource("BodyMesh")
[node name="Camera" type="Camera3D" parent="."]
current = true
[node name="SideCamera" type="Camera3D" parent="."]
''')
            inspection = root / 'inspection.json'
            inspected = subprocess.run([GODOT, '--headless', '--path', str(root), '--script', str(RUNTIME.with_name('bmc_godot_inspector.gd')), '--', '--output', str(inspection)], capture_output=True, text=True, timeout=15)
            self.assertEqual(inspected.returncode, 0, inspected.stdout + inspected.stderr)
            cameras = json.loads(inspection.read_text())['scenes'][0]['cameras']
            self.assertEqual([camera['nodePath'] for camera in cameras], ['Camera', 'SideCamera'])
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
                        send(osc('/bmc/camera/activate', 'Camera'))
                        self.assertEqual(state()['active_camera'], 'Camera')
                        send(osc('/bmc/camera/position', '@current', 3., 2., 5.))
                        self.assertEqual(state()['camera_x'], 3.)
                        send(osc('/bmc/camera/fov', 'Camera', 40.))
                        self.assertEqual(state()['camera_fov'], 40.)
                        send(osc('/bmc/camera/look_at', 'Camera', 4., 2., 5.))
                        self.assertAlmostEqual(state()['camera_forward_x'], 1.)
                        send(osc('/bmc/camera/transform', 'Camera', 7., 2., 5., 0., 0., 0., 1.))
                        self.assertEqual(state()['camera_x'], 7.)
                        self.assertAlmostEqual(state()['camera_forward_x'], 0.)
                        send(osc('/bmc/camera/activate', 'SideCamera'))
                        self.assertEqual(state()['active_camera'], 'SideCamera')
                        send(osc('/bmc/camera/reset', 'Camera'))
                        self.assertEqual(state()['camera_x'], 0.)
                        self.assertEqual(state()['camera_fov'], 75.)
                        send(osc('/bmc/camera/fov', 'Camera', 180.))
                        send(osc('/bmc/camera/transform', 'Camera', 9., 0., 0., 0., 0., 0., 0.))
                        self.assertEqual(state()['camera_x'], 0.)
                        self.assertEqual(state()['camera_fov'], 75.)
                        send(osc('/bmc/camera/frame', 'Camera', 'Avatar', 1.15, 'front'))
                        self.assertTrue(state()['fits'])
                        self.assertGreater(state()['camera_z'], state()['z'])
                        self.assertAlmostEqual(state()['camera_y'], state()['y'] + 1.)
                        send(osc('/bmc/camera/frame', 'Camera', 'Avatar', 1.15, 'back'))
                        self.assertTrue(state()['fits'])
                        self.assertLess(state()['camera_z'], state()['z'])
                        send(osc('/bmc/camera/frame', 'Camera', 'Avatar', 1.15, 'left'))
                        self.assertTrue(state()['fits'])
                        self.assertGreater(state()['camera_x'], state()['x'])
                        send(osc('/bmc/avatar/forward', 'Avatar', 0., 0., -1.))
                        send(osc('/bmc/camera/frame', 'Camera', 'Avatar', 1.15, 'front'))
                        self.assertTrue(state()['fits'])
                        self.assertLess(state()['camera_z'], state()['z'])
                        sock.settimeout(2)
                        send(osc('/bmc/avatar/position', 'Avatar', 'query-1'))
                        reply = sock.recv(2048)
                        self.assertIn(b'query-1', reply)
                        self.assertEqual(struct.unpack('>fff', reply[-12:]), (1., 2., 3.))
                        send(osc('/bmc/avatar/position', 'missing', 'query-2'))
                        self.assertIn(b'Avatar not found', sock.recv(2048))
                        for packet in (b'bad', osc('/bmc/unknown', 'Avatar'), osc('/bmc/avatar/transform', 'Avatar', 9.)):
                            send(packet)
                        self.assertIsNone(process.poll())
                        self.assertEqual(state()['x'], 1.)
                    sclang = '/Applications/SuperCollider.app/Contents/MacOS/sclang'
                    if Path(sclang).is_file():
                        spool = root / 'test-spool'
                        spool.mkdir()
                        script = root / 'query.scd'
                        script.write_text(r'''
{
var done = false, answer, failure, project = \Test, deadline;
ShutDown.removeAll;
try {
thisProcess.instVarAt(0).put(BmcDataFolder.classVarIndex, ASSETS);
BmcGodotInspector.serviceSpoolDirectory_(SPOOL);
File.use(SPOOL +/+ "service.ready", "w", { |f| f.write(thisProcess.pid.asString) });
Bmc.session.adopt(project, "res://main.tscn", (scenes: [
(path:"res://main.tscn", avatarCandidates:[(name:"Avatar", nodePath:"Avatar", vmcPort:0)], cameras:[(nodePath:"Camera")])
]));
Bmc.session.instVarPut(BmcSession.instVarNames.indexOf(\controlPort), PORT);
Bmc.session.markRuntime(project, "res://main.tscn", (pid:thisProcess.pid, running:true, controlReady:true, listening:true), nil);
BmcAvatar.named(\Avatar).position({ |position, error| answer = position; failure = error; done = true });
deadline = Main.elapsedTime + 5;
while { done.not and: { Main.elapsedTime < deadline } } { 0.05.wait };
if(done.not or: { failure.notNil } or: { answer != [1.0, 2.0, 3.0] }) { Error("Position round trip failed: " ++ failure).throw };
BmcCamera.named(\Camera).frame(\Avatar, view: \front);
"CAMERA_QUERY_PASSED".postln; 0.exit;
} { |error| error.reportError; 1.exit };
}.fork(AppClock);
'''.replace('ASSETS', json.dumps(str(root.parent.parent))).replace('SPOOL', json.dumps(str(spool))).replace('PORT', str(port)))
                        with (root / 'sclang.log').open('w+') as sc_log:
                            checked = subprocess.run([sclang, '-u', '57129', '-D', str(script)], stdout=sc_log, stderr=subprocess.STDOUT, timeout=20)
                            sc_log.seek(0)
                            sc_output = sc_log.read()
                        self.assertEqual(checked.returncode, 0, sc_output)
                        self.assertIn('CAMERA_QUERY_PASSED', sc_output)
                finally:
                    process.terminate()
                    process.wait(timeout=5)

if __name__ == '__main__':
    unittest.main()
