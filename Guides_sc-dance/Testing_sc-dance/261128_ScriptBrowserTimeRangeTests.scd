(
{
var root = "/tmp/bmc_range_test", browser;
var assert = { |condition, label| if(condition.not) { Error(label).throw } };
ShutDown.removeAll;
File.mkdir(root);
File.use(root +/+ "range.scd", "w", { |f|
    f.write("// preamble\n//:--[0.0]\n0;\n//:--[0.5]\n1;\n//:--[2.0]\n2;\n//:--[2.0]\n3;\n")
});
try {
assert.(ScriptBrowser.headerTime("//:--[1.25]") == 1.25, "Timestamp parse");
assert.(ScriptBrowser.headerTime("//:[1e-2]") == 0.01, "Scientific timestamp");
assert.(ScriptBrowser.headerTime("//:--[1+2]").isNil, "Expressions rejected");
browser = ScriptBrowser(root);
assert.(browser.rangeStartTime == 0 and: { browser.rangeEndTime == 2 }, "Initial full range");
browser.setTimeRange(0.4, 1.9);
assert.(browser.rangeStartTime == 0.5 and: { browser.rangeEndTime == 2 }, "Timestamp snapping");
assert.(browser.rangeStartIndex == 2 and: { browser.rangeEndIndex == 4 }, "Indices include duplicate end timestamps");
browser.highlightTimeRange;
assert.(browser.scriptText.selectedString == browser.snippets.copyRange(2,4).collect { |s| s[\text] }.join, "Range text highlighted");
browser.rangeStartBox.value_(0); browser.rangeStartBox.doAction;
assert.(browser.rangeStartTime == 0, "Numeric range edit");
browser.timeRangeSlider.setSpan(0.25, 0.25); browser.timeRangeSlider.doAction;
assert.(browser.rangeStartTime == 0.5 and: { browser.rangeEndTime == 0.5 }, "Slider action snaps in seconds");
browser.scriptText.string_("//:--[0]\n0;\n//:--[1]\n" ++ String.fill(20000, $x) ++ "\n");
browser.rebuildSnippets;
browser.setTimeRange(0, 1);
browser.highlightTimeRange;
assert.(browser.rangeStartTime == 0 and: { browser.rangeEndTime == 1 }, "Large range retains both endpoints");
assert.(browser.scriptText.selectedString == browser.snippets.first[\text], "Large range highlights first snippet only");
assert.(browser.scriptText.selectionSize <= 16384, "Preview size bounded");
browser.scriptText.string_(File.readAllString(root +/+ "range.scd"));
browser.rebuildSnippets;
browser.rebuildSnippets("//:--[1]\n1;\n//:--[1]\n2;");
assert.(browser.rangeStartTime == 1 and: { browser.rangeEndTime == 1 }, "Clamp after timestamp edits");
assert.(browser.timeRangeSlider.enabled.not, "Zero-duration slider disabled");
assert.(browser.rangeStartIndex == 0 and: { browser.rangeEndIndex == 1 }, "Equal timestamps include both snippets");
browser.rebuildSnippets("//: Untimed\n1;");
assert.(browser.rangeStartTime.isNil and: { browser.rangeStartBox.enabled.not }, "Untimed controls disabled");
browser.rebuildSnippets("//:--[2]\n1;\n//:--[1]\n2;");
assert.(browser.rangeStartTime.isNil, "Decreasing timestamps disable range");
browser.close;
"TIME_RANGE_TESTS_PASSED".postln;
0.exit;
} { |error| error.reportError; 1.exit };
}.defer;
)
