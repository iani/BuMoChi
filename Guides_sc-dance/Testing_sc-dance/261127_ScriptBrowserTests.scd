// Run in a fresh sclang process; opens and closes the browser.
(
{
var root = "/tmp/bmc_scriptbrowser_fixture", browser, lists, newRoot, missingPath;
// Do not stop a separate live BuMoChi pipeline when this test process exits.
ShutDown.removeAll;
File.mkdir(root);
File.mkdir(root +/+ "Nested");
File.mkdir(root +/+ "Nested/Category");
File.use(root +/+ "test.scd", "w", { |f| f.write("~browserTestPath = thisProcess.nowExecutingPath; ~browserTestValue = 42;") });
File.use(root +/+ "ignored.txt", "w", { |f| f.write("ignored") });
try {
if(ScriptBrowser.folderPaths(root).size != 1) { Error("Folder enumeration failed").throw };
if(ScriptBrowser.scriptPaths(root).size != 1) { Error("File filtering failed").throw };
browser = Bmc.scriptBrowser(root);
browser.selectFolder(1);
if(~browserTestValue.notNil) { Error("Selection executed code").throw };
browser.evaluateSnippet;
if(~browserTestValue != 42) { Error("Execution failed").throw };
if(~browserTestPath != (root +/+ "test.scd")) { Error("Execution path failed").throw };
browser.selectFolder(0);
if(browser.selectedFile.notNil) { Error("Empty folder retained selection").throw };
lists = browser.contentView.children.select { |view| view.isKindOf(ListView) };
if(lists.size != 3) { Error("Expected two navigation lists and snippets").throw };
lists[0].enterKeyAction.value(lists[0]);
if(browser.currentDirectory != (root +/+ "Nested")) { Error("Enter failed").throw };
browser.selectFolder(0);
browser.enterFolder;
if(browser.currentDirectory != (root +/+ "Nested/Category")) { Error("Nested navigation failed").throw };
if(browser.folders.notEmpty or: { browser.files.notEmpty } or: { browser.selectedFile.notNil }) { Error("Empty folder retained entries").throw };
browser.refresh; // empty folders remain safe to refresh
browser.enterFolder; // harmless when empty
browser.up;
if(browser.currentDirectory != (root +/+ "Nested")) { Error("Up failed").throw };
browser.up;
if(lists[0].value != 0) { Error("Up did not reselect previous folder").throw };
browser.selectFile(0);
lists[1].enterKeyAction.value(lists[1]);
if(browser.currentDirectory != (root +/+ "Nested/Category")) { Error("Inner Return navigation failed").throw };
browser.top;
if(browser.currentDirectory != root) { Error("Top failed").throw };
browser.up;
if(browser.currentDirectory != root) { Error("Up escaped root").throw };
newRoot = root +/+ "Nested";
browser.pathText.string_(newRoot ++ "/");
browser.pathText.doAction; // same action as Return in the path field
newRoot = newRoot.standardizePath;
if(browser.directory != newRoot or: { browser.currentDirectory != newRoot }) { Error("Edited path did not set new root").throw };
browser.enterFolder;
if(browser.currentDirectory != (newRoot +/+ "Category")) { Error("Enter under new root failed").throw };
browser.top;
if(browser.currentDirectory != newRoot) { Error("TOP ignored new root").throw };
browser.up;
if(browser.currentDirectory != newRoot) { Error("Up escaped new root").throw };
missingPath = newRoot +/+ "missing-folder-261128";
browser.pathText.string_(missingPath);
browser.pathText.doAction;
if(browser.directory != newRoot or: { browser.currentDirectory != newRoot }) { Error("Missing path changed root").throw };
if(browser.pathText.string != newRoot) { Error("Missing path was not reverted").throw };
if(browser.pathErrorWindow.isClosed) { Error("Missing path error panel not shown").throw };
if(browser.pathErrorWindow.view.children.detect { |view| view.isKindOf(TextView) }.string.contains(missingPath).not) {
    Error("Error panel omitted missing path").throw
};
browser.pathErrorWindow.close;
if(browser.setRoot(root +/+ "test.scd")) { Error("File accepted as directory").throw };
browser.pathErrorWindow.close;
if(browser.setRoot(root).not) { Error("Folder selection did not set root").throw };
if(browser.directory != root.standardizePath) { Error("Folder selection root incorrect").throw };
browser.close;
"SCRIPT_BROWSER_TEST_PASSED".postln;
0.exit;
} { |e| e.reportError; 1.exit };
}.defer;
)
