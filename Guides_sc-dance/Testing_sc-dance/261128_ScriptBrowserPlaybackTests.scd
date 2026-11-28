// Run in an isolated sclang process.
{
var root = "/tmp/bmc_playback_test", browser, source, started;
var assert = { |ok, label| if(ok.not) { Error(label).throw } };
ShutDown.removeAll;
File.mkdir(root);
source = "//: Preamble\n~playEvents.add([99, Main.elapsedTime]);\n";
[0, 10, 10.15, 10.15, 10.3, 20].do { |time, i|
    source = source ++ "//:--[%]\n~playEvents.add([%, Main.elapsedTime, thisProcess.nowExecutingPath]);\n".format(time, i)
};
File.use(root +/+ "clip.scd", "w", { |f| f.write(source) });
try {
browser = ScriptBrowser(root);
~playEvents = List.new;
browser.setTimeRange(10, 10.3);
started = Main.elapsedTime;
browser.runSelected;
// Range changes must not alter the in-flight snapshot.
browser.setTimeRange(0, 20);
0.5.wait;
assert.(~playEvents.collect(_[0]).asArray == [1,2,3,4], "Only selected snippets, including equal timestamps");
assert.((~playEvents.first[1] - started) < 0.12, "First snippet runs immediately despite nonzero timestamp");
assert.((~playEvents[1][1] - ~playEvents[0][1]) >= 0.12, "Timestamp delay respected");
assert.((~playEvents.last[1] - ~playEvents.first[1]) >= 0.27, "Full range duration respected");
assert.(~playEvents.every { |event| event[2] == (root +/+ "clip.scd") }, "Execution path preserved");
assert.(browser.playTask.isNil, "Completed task cleared");
assert.((browser.progressPosition - (10.3 / 20)).abs < 0.00001, "Playback progress uses full file duration, not selected range");
assert.(browser.progressView.bounds.width == 5, "Progress track is five pixels wide");
browser.selectSnippet(2);
assert.(browser.progressPosition == 0.5, "Manual snippet selection updates progress");
assert.(browser.snippets[2][\progress] == 0.5, "Normalized time position cached");
browser.scriptText.select(browser.snippets.last[\selectionStart], 0);
browser.scriptText.keyUpAction.value;
0.06.wait;
assert.(browser.progressPosition == 1, "Cursor navigation reaches end of timeline");
browser.selectSnippet(0);
assert.(browser.progressPosition.isNil, "Untimestamped preamble has no marker");
~playEvents.clear;
browser.setTimeRange(10, 10.3); browser.runSelected;
0.05.wait; browser.stopRun; 0.35.wait;
assert.(~playEvents.size == 1, "STOP cancels future snippets");
~playEvents.clear;
browser.runSelected; 0.05.wait; browser.cmdPeriod; 0.35.wait;
assert.(~playEvents.size == 1, "Cmd-period cancels future snippets");
~playEvents.clear;
browser.runSelected; 0.05.wait; browser.close; 0.35.wait;
assert.(~playEvents.size == 1, "Close cancels future snippets");
// Error stops the sequence before later snippets execute.
File.use(root +/+ "clip.scd", "w", { |f| f.write("//:--[0]\nError(\"expected playback test error\").throw;\n//:--[0.05]\n~playEvents.add(123);\n") });
browser = ScriptBrowser(root); ~playEvents.clear;
browser.runSelected; 0.15.wait;
assert.(~playEvents.isEmpty and: { browser.playTask.isNil }, "Error stops playback and clears task");
browser.close;
"PLAYBACK_TESTS_PASSED".postln; 0.exit;
} { |error| error.reportError; 1.exit };
}.fork(AppClock);
