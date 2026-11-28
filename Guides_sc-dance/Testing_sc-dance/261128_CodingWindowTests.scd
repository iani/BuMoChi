{
var received = List.new, oldPort, frame, route = 39540;
var c, root = "/tmp/bmc_coding_fixture";
var assert = { |ok, text| if(ok.not) { Error(text).throw } };
ShutDown.removeAll;
File.mkdir(root);
File.use(root +/+ "test.scd", "w", { |f| f.write("//:--[0]\n42;\n") });
try {
c = CodingWindow(root);
0.5.wait;
assert.(c.scriptBrowser.notNil, "Embedded browser built");
assert.(c.assetEditor.window === c.window, "Shared asset window");
assert.(c.scriptBrowser.window === c.window, "Shared script window");
assert.(c.scriptBrowser.snippets.size == 1, "Browser loaded source");
assert.(c.liveCodeField.isKindOf(TextView), "Multiline live editor");
assert.(c.liveCodeField.bounds.height >= 72, "Three-line live editor height");
c.liveCodeField.string_("~codingWindowTest = 121;\n~codingWindowTest = ~codingWindowTest + 1;\n~codingWindowTest = ~codingWindowTest + 1;");
c.liveCodeField.keyDownAction.value(c.liveCodeField, Char.nl, 131072, 13, 0, 16r1000004);
assert.(~codingWindowTest == 123, "Live Shift-Enter evaluates");
oldPort = Bmc.decoderPort;
frame = BmcFrame("test", "coding").asOSCMessage;
protect {
    Bmc.decoderPort_(NetAddr.langPort);
    OSCdef(\codingRouteTest, { |msg| received.add(msg) }, '/bunraku/vmc/frame', recvPort: NetAddr.langPort);
    c.scriptBrowser.targetPortProvider_({ route });
    c.scriptBrowser.sendEvaluationResult(frame);
    route = 39541;
    c.scriptBrowser.sendEvaluationResult(frame);
    0.15.wait;
    assert.(received.size == 2, "Two routed frames");
    assert.(received[0][2] == 39540 and: { received[1][2] == 39541 }, "Target changes route subsequent frames");
    assert.(frame[1] == 1, "Source frame unchanged");
} {
    Bmc.decoderPort_(oldPort); OSCdef(\codingRouteTest).free;
};
c.scriptBrowser.scriptText.string_("//:--[0]\n43;\n");
c.close;
assert.(c.window.isClosed.not, "Unsaved browser edits protect combined window");
assert.(c.scriptBrowser.save, "Save embedded source");
c.close;
assert.(c.window.isClosed, "Combined close");
"CODING_WINDOW_TESTS_PASSED".postln; 0.exit;
} { |error| error.reportError; 1.exit };
}.fork(AppClock);
