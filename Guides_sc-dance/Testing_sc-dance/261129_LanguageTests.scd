{
var assert = { |ok, label| if(ok.not) { Error(label).throw } };
var clip, frame, range, player, missingProjectError;
ShutDown.removeAll;
try {
try { BmcGodotScene.list } { |error| missingProjectError = error.errorString };
assert.(missingProjectError.notNil and: { missingProjectError.contains("No Godot project selected") }, "Missing project explains selection step");
frame = BmcFrame("test", "unit").asOSCMessage;
clip = BmcMocapClip([[0, frame], [0.1, frame], [0.4, frame]], (originalStartTime: 10));
Bmc.library.add(\language_test, clip);
range = BmcClip.resolveSegment('language_test_10.08_10.35');
assert.(range[1] == 1 and: { range[2] == 2 }, "Segment suffix resolves original timestamps");
assert.(clip.nearestFrame(0.25) == 1, "Nearest tie chooses earlier frame");
player = BmcClipPlayer(clip, { |msg| }, \language_unit);
player.rate_(-1); player.range_(0,2); player.play;
0.5.wait;
assert.(player.isPlaying.not, "Reverse playback completes");
player.clip_(BmcMocapClip([[0,frame]])); player.rate_(1); player.loop_(true); player.play;
0.1.wait;
assert.(player.isPlaying, "Single-frame loop yields without hanging"); player.stop;
"LANGUAGE_UNIT_TESTS_PASSED".postln; 0.exit;
} { |error| error.reportError; 1.exit };
}.fork(AppClock);
