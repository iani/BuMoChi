{
var lists, names, frame;
var assert = { |ok, label| if(ok.not) { Error(label).throw } };
ShutDown.removeAll;
try {
names = BmcProject.list;
if(names.notEmpty) { BmcProject.load(names.first) };
frame = BmcFrame("test", "lists").asOSCMessage;
Bmc.library.add(\lists_fixture, BmcMocapClip([[0, frame]]));
lists = Bmc.lists;
0.15.wait;
assert.(lists.window.isClosed.not, "Lists window opened");
assert.(lists.pipelineButton.states.size == 2, "Pipeline toggle present");
assert.(lists.sceneButton.states.size == 2, "Scene toggle present");
assert.(lists.listeningBox.enabled.not and: { lists.runningBox.enabled.not }, "Connection indicators are read-only");
if(names.notEmpty) {
assert.(lists.projectList.item == names.first.asString, "Current project selected");
Bmc.session.adopt(names.first, "res://lists_fixture.tscn", (scenes: [
    (path:"res://lists_fixture.tscn", avatarCandidates:[
        (name:"ListsA", nodePath:"ListsA", vmcPort:39540),
        (name:"ListsB", nodePath:"ListsB", vmcPort:39541)])]));
0.05.wait;
assert.(lists.avatarList.items == ["ListsA", "ListsB"], "Scene avatars updated");
lists.avatarList.value_(1); lists.avatarList.doAction;
assert.(Bmc.session.selectedTarget == \ListsB, "Avatar selection updates session");
};
assert.(lists.clipList.items.indexOfEqual("lists_fixture").notNil, "Loaded clips listed");
lists.clipList.value_(lists.clipList.items.indexOfEqual("lists_fixture")); lists.clipList.doAction;
assert.(Bmc.library.currentName == \lists_fixture, "Clip selected");
assert.(Bmc.players.values.any(_.isPlaying).not, "Selecting assets never starts playback");
Image.fromWindow(lists.window).write("/tmp/bmc-lists.png", "png");
lists.close;
assert.(lists.window.isClosed, "Window closed");
"LISTS_TESTS_PASSED".postln; 0.exit;
} { |error| error.reportError; 1.exit };
}.fork(AppClock);
