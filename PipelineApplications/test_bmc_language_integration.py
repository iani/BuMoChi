"""Exercise the SC language against an isolated service and headless Godot scene."""
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import time
import unittest

APP = Path(__file__).resolve().parent
GODOT = os.environ.get('GODOT', shutil.which('godot') or '/Applications/Godot.app/Contents/MacOS/Godot')
SCLANG = os.environ.get('SCLANG', shutil.which('sclang') or '/Applications/SuperCollider.app/Contents/MacOS/sclang')

@unittest.skipUnless(Path(GODOT).is_file() and Path(SCLANG).is_file(), 'Godot and sclang required')
class LanguageIntegrationTests(unittest.TestCase):
    def test_language_without_gui(self):
        with tempfile.TemporaryDirectory(prefix='bmc-language-') as directory:
            root = Path(directory)
            spool = root / 'spool'; spool.mkdir()
            assets = root / 'assets'
            project = assets / 'GodotProjects' / 'Test'; project.mkdir(parents=True)
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
                sock.bind(('127.0.0.1', 0)); port = sock.getsockname()[1]
            (project / 'project.godot').write_text('[application]\nconfig/name="LanguageIntegration"\n[rendering]\nrenderer/rendering_method="gl_compatibility"\n')
            (project / 'listener.gd').write_text(f'''extends Node3D
var udp = PacketPeerUDP.new()
func _ready():
    udp.bind({port}, "127.0.0.1")
''')
            (project / 'main.tscn').write_text(f'''[gd_scene load_steps=2 format=3]
[ext_resource type="Script" path="res://listener.gd" id="1"]
[node name="Stage" type="Node3D"]
script = ExtResource("1")
[node name="A" type="Node3D" parent="."]
metadata/bumochi_avatar_name = "A"
metadata/bumochi_vmc_port = {port}
[node name="B" type="Node3D" parent="."]
metadata/bumochi_avatar_name = "B"
metadata/bumochi_vmc_port = {port}
''')
            # This wrapper affects only the test's executable setting, not saved preferences.
            wrapper = root / 'godot-headless'
            wrapper.write_text('#!/bin/sh\nexec ' + "'" + GODOT.replace("'", "'\\''") + "' --headless \"$@\"\n")
            wrapper.chmod(0o755)
            script = root / 'test.scd'
            script.write_text(r'''
{
var assert = { |ok, label| if(ok.not) { Error(label).throw } };
var waitUntil = { |fn, label| var deadline = Main.elapsedTime + 20; while { fn.value.not and: { Main.elapsedTime < deadline } } { 0.05.wait }; assert.(fn.value, label) };
var lists;
var scene, closed = false, error, a, b, p, q, frame, stopFile;
ShutDown.removeAll;
try {
// Isolated-process fixture: replace only the in-memory asset root, never preferences.
thisProcess.instVarAt(0).put(BmcDataFolder.classVarIndex, "ASSETS");
BmcGodotInspector.serviceSpoolDirectory_("SPOOL");
thisProcess.instVarAt(0).put(BmcGodotInspector.classVarIndex + BmcGodotInspector.classVarNames.indexOf(\godotExecutable), "WRAPPER");
assert.(BmcProject.list == [\Test], "Project discovery");
BmcProject.load(\Test);
assert.(BmcGodotScene.list == ["res://main.tscn"], "Scene discovery");
lists = Bmc.gui;
0.1.wait;
assert.(lists.sceneList.items == ["res://main.tscn"], "Scenes GUI populated");
assert.(Bmc.session.scene.isNil, "Listing scene does not load it");
assert.(Bmc.godotServiceReady.not, "Cold service before Enter");
assert.(lists.pipelineButton.value == 0, "Stopped pipeline button shows Start");
lists.sceneList.value_(0);
lists.sceneList.enterKeyAction.value(lists.sceneList);
waitUntil.({ Bmc.session.scene == "res://main.tscn" }, "Scene Enter load timed out");
0.1.wait;
assert.(lists.avatarList.items == ["A", "B"], "Scene Enter updates avatars GUI");
assert.(Bmc.session.ready.not, "Scene Enter does not launch Godot");
lists.updateControls;
assert.(lists.pipelineButton.value == 1, "Service startup changes pipeline button to Stop");
scene = BmcGodotScene(\main);
assert.(BmcAvatar.list == [\A, \B], "Avatar discovery");
// Stop only the isolated test service, then exercise Shift-Enter cold too.
stopFile = File(BmcGodotInspector.serviceDirectory +/+ "service.stop", "w"); stopFile.close;
waitUntil.({ Bmc.godotServiceReady.not }, "Test service stop timed out");
lists.updateControls;
assert.(lists.pipelineButton.value == 0, "Service shutdown changes pipeline button to Start");
lists.sceneList.keyDownAction.value(lists.sceneList, $\r, 131072, 13, 0, 16r1000004);
waitUntil.({ Bmc.session.ready }, "Shift-Enter start timed out");
lists.updateControls;
assert.(lists.pipelineButton.value == 1, "Scene start keeps pipeline button on Stop");
lists.close;
assert.(error.isNil and: { Bmc.session.ready }, "Launch ready: " ++ error.asString);
a = BmcAvatar.named(\A); b = BmcAvatar.named(\B);
// Capture compositor output, so test animation data never reaches another process.
a.output_({ |msg| }); b.output_({ |msg| });
frame = BmcFrame("fixture", "test").asOSCMessage;
Bmc.library.add(\walk, BmcMocapClip([[0, frame], [0.1, frame], [0.2, frame]]));
p = a.play(\walk, loop: true);
q = b.play(\walk, loop: true, bones: [\Head]);
0.15.wait;
assert.(p.name != q.name and: { p.isPlaying and: { q.isPlaying } }, "Independent players");
a.stop;
assert.(p.isPlaying.not and: { q.isPlaying }, "Per-avatar stop");
q.stop;
a.goto([1,0,0]); a.hide; a.show;
Bmc.session.renameTarget("A", \Renamed);
assert.(BmcAvatar.list.includes(\Renamed), "Target rename");
scene.close({ |value, err| error = err; closed = true });
waitUntil.({ closed }, "Close callback timed out");
assert.(error.isNil and: { Bmc.session.ready.not }, "Scene close");
"LANGUAGE_INTEGRATION_PASSED".postln; 0.exit;
} { |exception| exception.reportError; 1.exit };
}.fork(AppClock);
'''.replace('ASSETS', str(assets)).replace('SPOOL', str(spool)).replace('WRAPPER', str(wrapper)))
            try:
                with (root / 'sclang.log').open('w+') as sc_log:
                    result = subprocess.run([SCLANG, '-u', '57128', '-D', str(script)], cwd=APP.parent, stdout=sc_log, stderr=subprocess.STDOUT, text=True, timeout=90)
                    sc_log.seek(0); output = sc_log.read()
                self.assertEqual(result.returncode, 0, output)
                self.assertIn('LANGUAGE_INTEGRATION_PASSED', output)
            finally:
                (spool / 'service.stop').touch()
                deadline = time.monotonic() + 10
                while (spool / 'service.ready').exists() and time.monotonic() < deadline:
                    time.sleep(.05)

if __name__ == '__main__':
    unittest.main()
