// Browse, edit and evaluate .scd snippets. Selection never executes code.
ScriptBrowser {
	var <window, <contentView, <directory, <currentDirectory, <folders, <files, <selectedFile;
	var folderList, fileList, <scriptText, statusText, runButton, enterButton, upButton, <pathText, <pathErrorWindow;
	var <snippetList, <snippets, <snippetIndex = 0, saveButton, portMenu, <targetPorts = #[];
	var <timeRangeSlider, <rangeStartBox, <rangeEndBox, <rangeStartTime, <rangeEndTime;
	var <rangeStartIndex, <rangeEndIndex, timedIndices = #[], rangeTask;
	var <playTask, <saveAsButton, <fileNameField;
	var <>targetPortProvider;
	var lastEvaluationSent = false;
	var <progressView, <progressPosition, <progressTime;
	var cursorProgressTask;
	var savedSource = "", diskSource = "", loadingText = false, updater, outerIndex, innerIndex, parsedSource, parseTask;

	*new { |directory, hostWindow| ^super.new.init(directory, hostWindow) }

	init { |path, hostWindow|
		directory = PathName((path ?? { BmcDataFolder.scripts }).standardizePath).fullPath;
		while { directory.endsWith("/") and: { directory.size > 1 } } {
			directory = directory.drop(-1)
		};
		if(File.type(directory) != \directory) {
			Error("Script folder is unavailable: %".format(directory)).throw
		};
		currentDirectory = directory;
		window = hostWindow ?? { Window("BuMoChi ScriptBrowser", Rect(120, 100, 900, 650)) };
		contentView = View(window);
		// Match FileNavigator's outer/inner selection palettes in sc-hacks-redux.
		folderList = ListView().minHeight_(160).palette_(QPalette.light
			.highlight_(Color(1.0, 0.9, 0.4))
			.highlightText_(Color(0.0, 0.0, 1.0)));
		fileList = ListView().minHeight_(160).palette_(QPalette.light
			.highlight_(Color(0.4, 0.9, 1.0))
			.highlightText_(Color(1.0, 0.0, 0.0)));
		scriptText = TextView().editable_(true).font_(Font.monospace(13))
			.enterInterpretsSelection_(false).palette_(QPalette.light
				.highlight_(Color(0.1, 0.1, 0.7)).highlightText_(Color(1, 1, 0)));
		scriptText.connectFunction('textChanged()', { if(loadingText.not) { this.editorChanged } });
		// Programmatic selection moves the Qt cursor several times. Do not
		// query Qt again from its cursor-change signal for those intermediate
		// positions. Only direct editor gestures need a cursor lookup.
		scriptText.mouseUpAction_({ this.scheduleCursorProgress });
		scriptText.keyUpAction_({ this.scheduleCursorProgress });
		scriptText.keyDownAction_({ |view, char, modifiers, unicode, keycode, key|
			if([13, 10, 3].includes(unicode) or: { [16r1000004, 16r1000005].includes(key) }) {
				if(modifiers.isShift) { this.evaluateSnippet(true); true } { nil }
			} { nil }
		});
		snippetList = ListView().minWidth_(150).maxWidth_(150).palette_(QPalette.dark
			.highlight_(Color(0.1, 0.1, 0.7)).highlightText_(Color(1, 1, 0)))
			.action_({ this.selectSnippet(snippetList.value) });
		snippetList.keyDownAction_({ |view, char, modifiers, unicode, keycode, key|
			if([13, 10, 3].includes(unicode) or: { [16r1000004, 16r1000005].includes(key) }) {
				if(modifiers.isShift) { this.evaluateSnippet; true } { nil }
			} { nil }
		});
		saveButton = Button().states_([["Save"], ["Save *"]]).enabled_(false)
			.action_({ this.save });
		timeRangeSlider = RangeSlider().orientation_(\horizontal).minWidth_(160).maxHeight_(24)
			.enabled_(false).action_({ |slider|
				var first = snippets[timedIndices.first][\time], last = snippets[timedIndices.last][\time];
				this.setTimeRange(slider.lo.linlin(0, 1, first, last), slider.hi.linlin(0, 1, first, last), true)
			});
		rangeStartBox = NumberBox().minWidth_(80).maxWidth_(100).maxDecimals_(3).enabled_(false)
			.action_({ |box| this.setTimeRange(box.value.min(rangeEndTime), rangeEndTime, true) });
		rangeEndBox = NumberBox().minWidth_(80).maxWidth_(100).maxDecimals_(3).enabled_(false)
			.action_({ |box| this.setTimeRange(rangeStartTime, box.value.max(rangeStartTime), true) });
		portMenu = PopUpMenu().items_(["No active scene targets"]).enabled_(false);
		// A custom track stays exactly five pixels wide, independent of native
		// slider style. Only this tiny view repaints during playback.
		progressView = UserView().minWidth_(5).maxWidth_(5).canFocus_(false)
			.background_(Color.gray(0.25)).drawFunc_({ |view|
				if(progressPosition.notNil) {
					Pen.fillColor = Color(1, 0.9, 0.4);
					Pen.fillRect(Rect(0, progressPosition * (view.bounds.height - 5).max(0), 5, 5));
				}
			});
		fileNameField = TextField().enabled_(false);
		saveAsButton = Button().states_([["Save as:"]]).enabled_(false)
			.action_({ this.saveAs });
		statusText = StaticText().string_(directory);
		runButton = Button().states_([["RUN"]]).enabled_(false)
			.action_({ if(playTask.notNil) { this.stopRun } { this.runSelected } });
		enterButton = Button().states_([[">"]]).action_({ this.enterFolder });
		upButton = Button().states_([["^"]]).action_({ this.up });
		if(hostWindow.notNil) {
			folderList.maxHeight_(160); fileList.maxHeight_(160);
			scriptText.minHeight_(180);
		};
		pathText = TextField().string_(currentDirectory)
			.action_({ |field| this.setRoot(field.string) });
		folderList.action_({ this.selectFolder(folderList.value) });
		folderList.enterKeyAction_({ this.enterFolder });
		fileList.action_({ this.selectFile(fileList.value) });
		fileList.enterKeyAction_({ this.enterInnerFolder });
		contentView.layout = VLayout(
			HLayout(Button().states_([["Root:"]]).action_({ this.chooseRoot }),
				[pathText, stretch: 1]),
			HLayout(
				VLayout(HLayout(StaticText().string_("Current folder contents"), enterButton, upButton,
					Button().states_([["TOP"]]).action_({ this.top })), folderList),
				VLayout(StaticText().string_("Selected folder contents"), fileList,
					HLayout(saveAsButton, [fileNameField, stretch: 1]))
			),
			HLayout([timeRangeSlider, stretch: 1], rangeStartBox, rangeEndBox,
				StaticText().string_("s"), runButton,
				Button().states_([["Refresh"]]).action_({ this.refresh }), portMenu, saveButton),
			HLayout(progressView, snippetList, [scriptText, stretch: 1]),
			statusText
		);
		if(hostWindow.isNil) { window.layout = VLayout(contentView) };
		this.refresh;
		this.refreshTargets;
		updater = Routine({ loop { 1.wait; this.refreshTargets } }).play(AppClock);
		CmdPeriod.add(this);
		window.onClose_(window.onClose.addFunc({
			if(cursorProgressTask.notNil) { cursorProgressTask.stop };
			this.stopRun; CmdPeriod.remove(this);
			updater.stop; selectedFile = nil;
			if(parseTask.notNil) { parseTask.stop };
			if(rangeTask.notNil) { rangeTask.stop };
			if(pathErrorWindow.notNil and: { pathErrorWindow.isClosed.not }) { pathErrorWindow.close }
		}));
		if(hostWindow.isNil) { window.front };
		^this
	}

	chooseRoot {
		if(this.canLeave.not) { ^this };
		FileDialog({ |paths|
			if(window.isClosed.not and: { paths.notEmpty }) { this.setRoot(paths.first) }
		}, fileMode: 2, path: currentDirectory);
		^this
	}

	setRoot { |path|
		var candidate = path.asString.stripWhiteSpace.standardizePath;
		try {
			if(candidate.isEmpty) { Error("Folder path is empty.").throw };
			if(PathName(candidate).isRelativePath) { candidate = currentDirectory +/+ candidate };
			if(File.exists(candidate).not) {
				Error("Folder path does not exist:\n" ++ path).throw
			};
			candidate = candidate.standardizePath;
			if(File.type(candidate) != \directory) {
				Error("Path is not a folder:\n" ++ path).throw
			};
			while { candidate.endsWith("/") and: { candidate.size > 1 }
				and: { candidate.endsWith(":/").not } } { candidate = candidate.drop(-1) };
			// Validate before changing either the browsing root or the displayed path.
			this.class.entryPaths(candidate);
		} { |error|
			pathText.string_(currentDirectory);
			this.showPathError(error.errorString);
			^false
		};
		if(this.canLeave.not) { pathText.string_(currentDirectory); ^false };
		directory = candidate;
		this.navigateTo(candidate);
		^true
	}

	showPathError { |message|
		var panel;
		if(pathErrorWindow.notNil and: { pathErrorWindow.isClosed.not }) { pathErrorWindow.close };
		panel = Window("ScriptBrowser — folder error", Rect(180, 160, 600, 180));
		pathErrorWindow = panel;
		panel.layout = VLayout(
			TextView().editable_(false).string_(message),
			Button().states_([["OK"]]).action_({ panel.close })
		);
		statusText.string_(message);
		panel.front;
	}

	// Both columns show real entries only; folders are marked with a trailing slash.
	*folderPaths { |root|
		^PathName(root).folders.select { |child|
			File.type(child.fullPath.drop(-1)) != \symlink
		}.collect { |child| child.fullPath.drop(-1) }.sort
	}

	*entryPaths { |root|
		^this.folderPaths(root) ++ this.scriptPaths(root)
	}

	*entryName { |path|
		^PathName(path).fileName ++ if(File.type(path) == \directory) { "/" } { "" }
	}

	enterFolder {
		var index = folderList.value;
		if(index.notNil and: { index >= 0 } and: { index < folders.size }) {
			if(File.type(folders[index]) == \directory) { this.navigateTo(folders[index]) }
		};
		^this
	}

	enterInnerFolder {
		var index = fileList.value;
		if(index.notNil and: { index >= 0 } and: { index < files.size }) {
			if(File.type(files[index]) == \directory) { this.navigateTo(files[index]) }
		};
		^this
	}

	up {
		var previous = currentDirectory, index, parent;
		if(currentDirectory != directory) {
			parent = PathName(currentDirectory).pathOnly;
			if(parent.size > 1) { parent = parent.drop(-1) };
			this.navigateTo(parent);
			index = folders.indexOfEqual(previous);
			if(index.notNil) { this.selectFolder(index) }
		};
		^this
	}

	top { ^this.navigateTo(directory) }

	navigateTo { |path|
		if(this.canLeave.not) { ^this };
		if(File.type(path) != \directory) {
			this.reportError(Error("Script folder is unavailable: %".format(path)));
			^this
		};
		currentDirectory = path;
		folders = nil;
		this.refresh;
		^this
	}

	*scriptPaths { |folder|
		^PathName(folder).files.select { |path|
			path.extension.asString.toLower == "scd" and: { File.type(path.fullPath) == \regular }
		}.collect(_.fullPath).sort
	}

	refresh {
		var previous = if(folders.notNil and: { folderList.value.notNil }) {
			folders[folderList.value]
		} { nil };
		if(this.canLeave.not) { ^this };
		this.refreshTargets;
		try {
			folders = this.class.entryPaths(currentDirectory);
			folderList.items_(folders.collect { |path| this.class.entryName(path) });
			pathText.string_(currentDirectory);
			upButton.enabled_(currentDirectory != directory);
			folderList.value_(folders.indexOfEqual(previous) ?? { 0 });
			this.selectFolder(folderList.value);
		} { |error| this.reportError(error) };
		^this
	}

	clearSelection {
		this.stopRun;
		selectedFile = nil;
		fileNameField.string_("").enabled_(false); saveAsButton.enabled_(false);
		loadingText = true; scriptText.string_(""); loadingText = false;
		savedSource = ""; parsedSource = nil; snippets = #[]; snippetList.items_(#[]);
		this.clearTimeRange;
		saveButton.enabled_(false).value_(0); window.userCanClose_(true);
		runButton.enabled_(false);
	}

	selectFolder { |index|
		var path;
		if(this.canLeave.not) { folderList.value_(outerIndex); ^this };
		outerIndex = index;
		this.clearSelection;
		enterButton.enabled_(false);
		files = #[];
		fileList.items_(#[]);
		statusText.string_(currentDirectory);
		if(index.isNil or: { index < 0 } or: { index >= folders.size }) { ^this };
		folderList.value_(index);
		path = folders[index];
		try {
			if(File.type(path) == \directory) {
				enterButton.enabled_(true);
				files = this.class.entryPaths(path);
				fileList.items_(files.collect { |entry| this.class.entryName(entry) });
				statusText.string_("% — % entries".format(path, files.size));
				if(files.notEmpty) { fileList.value_(0); this.selectFile(0) }
			} { this.previewFile(path) };
		} { |error| this.reportError(error) };
		^this
	}

	selectFile { |index|
		if(this.canLeave.not) { fileList.value_(innerIndex); ^this };
		innerIndex = index;
		this.clearSelection;
		if(index.isNil or: { index < 0 } or: { index >= files.size }) { ^this };
		fileList.value_(index);
		if(File.type(files[index]) == \directory) {
			statusText.string_(files[index])
		} { this.previewFile(files[index]) };
		^this
	}

	previewFile { |path|
		try {
			if(File.type(path) != \regular) {
				Error("Script is unavailable: %".format(path)).throw
			};
			diskSource = File.readAllString(path);
			loadingText = true; scriptText.string_(diskSource); loadingText = false;
			savedSource = scriptText.string;
			selectedFile = path;
			fileNameField.string_(PathName(path).fileName).enabled_(true);
			saveAsButton.enabled_(true);
			saveButton.enabled_(true).value_(0);
			this.rebuildSnippets(savedSource);
			this.selectSnippet(0);
			runButton.enabled_(true);
			statusText.string_(selectedFile);
		} { |error| this.reportError(error) };
		^this
	}

	// Native delimiter search, as in sc-hacks-redux. No per-character SC loops.
	*parseSnippets { |source|
		var starts = source.findRegexp("^//:").collect { |match| match[0] };
		var qtOffset = 0, selectionOffset = 0;
		if(starts.isEmpty or: { starts.first > 0 }) { starts = [0] ++ starts };
		^starts.collect { |start, i|
			var end = if(i + 1 < starts.size) { starts[i + 1] } { source.size };
			var text = if(end > start) { source.copyRange(start, end - 1) } { "" };
			var selectionLength = this.qtTextLength(text, false);
			var qtStart = qtOffset, qtLength = selectionLength + text.findRegexp("[\\xF0-\\xF4]").size;
			var selectionStart = selectionOffset;
			var label = if(text.beginsWith("//:")) { text.copyRange(0, (text.find("\n") ?? { text.size }) - 1) } {
				if(starts.size == 1) { "Whole file" } { "Preamble" }
			};
			selectionOffset = selectionOffset + selectionLength;
			qtOffset = qtOffset + qtLength;
			(start: start, length: end - start, qtStart: qtStart, qtLength: qtLength, selectionStart: selectionStart, selectionLength: selectionLength, text: text,
				label: label, time: this.headerTime(label))
		}.asArray
	}

	// SC strings use UTF-8 bytes. Qt cursor properties use UTF-16 units,
	// while TextView.select moves by Unicode characters (including surrogate pairs).
	*qtTextLength { |text, utf16 = true|
		var size = text.size - text.findRegexp("[\\x80-\\xBF]").size;
		if(utf16) { size = size + text.findRegexp("[\\xF0-\\xF4]").size };
		^size
	}

	isEdited { ^selectedFile.notNil and: { scriptText.string != savedSource } }

	canLeave {
		if(this.isEdited) {
			statusText.string_("Unsaved edits: Save before changing files, refreshing or closing.");
			^false
		};
		^true
	}

	editorChanged {
		if(selectedFile.notNil) {
			// Qt also queues textChanged after programmatic file loads. Coalesce
			// notifications and never rebuild an already indexed buffer.
			window.userCanClose_(false);
			if(parseTask.notNil) { parseTask.stop };
			parseTask = Routine({
				var source, edited;
				0.2.wait;
				if(selectedFile.notNil and: { window.isClosed.not }) {
					source = scriptText.string;
					edited = source != savedSource;
					saveButton.value_(edited.asInteger);
					window.userCanClose_(edited.not);
					this.rebuildSnippets(source);
					statusText.string_(selectedFile ++ if(edited) { " — unsaved edits" } { "" })
				}
			}).play(AppClock)
		}
	}

	rebuildSnippets { |source|
		source = source ?? { scriptText.string };
		if(source == parsedSource) { ^this };
		snippets = this.class.parseSnippets(source);
		parsedSource = source;
		snippetIndex = snippetIndex.clip(0, snippets.size - 1);
		snippetList.items_(snippets.collect { |entry| entry[\label] }).value_(snippetIndex);
		this.updateTimeRange;
		^this
	}

	*headerTime { |label|
		var match, value;
		// Accept only numeric timestamps, never interpret header contents as code.
		match = label.findRegexp("^//:(--)?\\[[ \t]*[+-]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)([eE][+-]?[0-9]+)?[ \t]*\\]");
		if(match.isEmpty) { ^nil };
		value = match.first[1];
		value = value.copyRange(value.find("[") + 1, value.size - 2).asFloat;
		^if(value.abs < inf) { value } { nil }
	}

	clearTimeRange {
		if(cursorProgressTask.notNil) { cursorProgressTask.stop; cursorProgressTask = nil };
		snippets.do { |entry| entry[\progress] = nil };
		if(rangeTask.notNil) { rangeTask.stop; rangeTask = nil };
		timedIndices = #[];
		rangeStartTime = nil; rangeEndTime = nil;
		rangeStartIndex = nil; rangeEndIndex = nil;
		timeRangeSlider.enabled_(false).setSpan(0, 1);
		rangeStartBox.enabled_(false).value_(0);
		rangeEndBox.enabled_(false).value_(0);
		this.updateProgress(nil);
	}

	updateProgress { |time, first, last|
		var position;
		progressTime = time;
		if(first.isNil and: { timedIndices.notEmpty }) {
			first = snippets[timedIndices.first][\time];
			last = snippets[timedIndices.last][\time];
		};
		position = if(time.notNil and: { first.notNil } and: { last.notNil }) {
			if(last > first) { ((time - first) / (last - first)).clip(0, 1) } { 0 }
		} { nil };
		this.setProgressPosition(position);
		^this
	}

	setProgressPosition { |position|
		if(position != progressPosition) {
			progressPosition = position;
			if(progressView.notNil and: { window.isClosed.not }) { progressView.refresh };
		};
	}

	updateSnippetProgress { |index|
		var entry = snippets[index];
		progressTime = entry[\time];
		this.setProgressPosition(entry[\progress]);
	}

	scheduleCursorProgress {
		if(cursorProgressTask.notNil) { cursorProgressTask.stop };
		cursorProgressTask = Routine({
			0.03.wait;
			cursorProgressTask = nil;
			if(window.isClosed.not and: { loadingText.not } and: { playTask.isNil }) {
				this.updateCursorProgress
			};
		}).play(AppClock);
	}

	updateCursorProgress {
		var cursor, low = 0, high, middle;
		if(snippets.isNil or: { snippets.isEmpty }) { ^this };
		cursor = scriptText.selectionStart;
		high = snippets.size;
		// Binary search cached UTF-16 offsets; never copy or reparse the buffer
		// for cursor motion in a large animation file.
		while { low < high } {
			middle = ((low + high) / 2).floor.asInteger;
			if(snippets[middle][\qtStart] <= cursor) { low = middle + 1 } { high = middle };
		};
		this.updateSnippetProgress((low - 1).max(0));
	}

	updateTimeRange {
		var previousStart = rangeStartTime, previousEnd = rangeEndTime, ordered = true, times;
		if(rangeTask.notNil) { rangeTask.stop; rangeTask = nil };
		timedIndices = (0 .. (snippets.size - 1)).select { |i| snippets[i][\time].notNil };
		if(timedIndices.isEmpty) { this.clearTimeRange; ^this };
		times = timedIndices.collect { |i| snippets[i][\time] };
		times.do { |time, i| if(i > 0 and: { time < times[i - 1] }) { ordered = false } };
		if(ordered.not) { this.clearTimeRange; ^this };
		// Cache normalized positions once per parse, preserving actual time
		// spacing (snippet index alone would distort irregular timestamps).
		snippets.do { |entry|
			entry[\progress] = if(entry[\time].notNil) {
				if(times.last > times.first) {
					(entry[\time] - times.first) / (times.last - times.first)
				} { 0 }
			} { nil };
		};
		timeRangeSlider.enabled_(times.last > times.first);
		rangeStartBox.enabled_(true).clipLo_(times.first).clipHi_(times.last);
		rangeEndBox.enabled_(true).clipLo_(times.first).clipHi_(times.last);
		this.setTimeRange(previousStart ?? { times.first }, previousEnd ?? { times.last });
		if(playTask.isNil) { this.updateSnippetProgress(snippetIndex) };
	}

	setTimeRange { |start, end, highlight = false|
		var first, last, low, high, startPosition, endPosition;
		if(timedIndices.isEmpty) { ^this };
		first = snippets[timedIndices.first][\time]; last = snippets[timedIndices.last][\time];
		low = start.min(end).clip(first, last); high = start.max(end).clip(first, last);
		startPosition = timedIndices.minItem { |i| (snippets[i][\time] - low).abs };
		endPosition = timedIndices.minItem { |i| (snippets[i][\time] - high).abs };
		rangeStartTime = snippets[startPosition][\time]; rangeEndTime = snippets[endPosition][\time];
		// Include all snippets sharing either boundary timestamp.
		rangeStartIndex = timedIndices.detect { |i| snippets[i][\time] == rangeStartTime };
		rangeEndIndex = timedIndices.reverse.detect { |i| snippets[i][\time] == rangeEndTime };
		rangeStartBox.value_(rangeStartTime); rangeEndBox.value_(rangeEndTime);
		timeRangeSlider.setSpan(
			if(last > first) { rangeStartTime.linlin(first, last, 0, 1) } { 0 },
			if(last > first) { rangeEndTime.linlin(first, last, 0, 1) } { 1 });
		if(highlight) {
			if(playTask.isNil) { this.updateProgress(rangeStartTime) };
			// Keep dragging responsive: apply the text highlight after a short pause.
			if(rangeTask.notNil) { rangeTask.stop };
			rangeTask = Routine({ 0.15.wait; this.highlightTimeRange }).play(AppClock)
		};
		^this
	}

	highlightTimeRange {
		var start, end, previewEnd, limited;
		if(rangeStartIndex.isNil or: { window.isClosed }) { ^this };
		start = snippets[rangeStartIndex][\selectionStart];
		end = snippets[rangeEndIndex][\selectionStart] + snippets[rangeEndIndex][\selectionLength];
		// TextView.select walks the characters using Qt visual cursor movement.
		// A reverse selection over megabytes stalls the GUI. Keep the complete
		// range in the model, but bound the editor preview independently.
		limited = (end - start) > 16384;
		previewEnd = if(limited) {
			start + snippets[rangeStartIndex][\selectionLength].min(16384)
		} { end };
		scriptText.select(previewEnd, start - previewEnd);
		if(playTask.isNil) { this.updateProgress(rangeStartTime) };
		statusText.string_("Selected range: %–% seconds (% snippets)%".format(
			rangeStartTime, rangeEndTime, rangeEndIndex - rangeStartIndex + 1,
			if(limited) { " — highlighting beginning only" } { "" }));
		^this
	}

	selectSnippet { |index|
		var entry, movingForward = index.notNil and: { index > snippetIndex };
		var lookAhead, lastPosition;
		if(cursorProgressTask.notNil) { cursorProgressTask.stop; cursorProgressTask = nil };
		if(rangeTask.notNil) { rangeTask.stop; rangeTask = nil };
		this.rebuildSnippets;
		if(index.isNil or: { snippets.isNil } or: { index < 0 } or: { index >= snippets.size }) { ^this };
		snippetIndex = index;
		snippetList.value_(index);
		entry = snippets[index];
		this.updateSnippetProgress(index);
		if(movingForward) {
			// Move only about one viewport beyond the header, never to EOF.
			// Monospaced glyphs are wider than half the font size, so this
			// bounded character count covers a screen even with wrapped lines.
			lookAhead = ((scriptText.bounds.width / scriptText.font.size * 2)
				* ((scriptText.bounds.height / scriptText.font.size) + 2)).ceil.asInteger;
			lastPosition = snippets.last[\selectionStart] + snippets.last[\selectionLength];
			scriptText.select((entry[\selectionStart] + lookAhead).min(lastPosition), 0);
		};
		// Select backwards: Qt scrolls to the active cursor, which must be at
		// the snippet's beginning rather than its end (the next header).
		scriptText.select(entry[\selectionStart] + entry[\selectionLength],
			entry[\selectionLength].neg);
		^this
	}

	saveAs {
		var name = fileNameField.string.stripWhiteSpace, path, file, source = scriptText.string, index;
		if(selectedFile.isNil) { ^false };
		try {
			if(name.isEmpty or: { name.contains($/) } or: { name.contains($\\) }
				or: { name == "." } or: { name == ".." }) {
				Error("Enter a filename without a folder path").throw
			};
			if(name.endsWith(".scd").not) { name = name ++ ".scd" };
			path = PathName(selectedFile).pathOnly +/+ name;
			if(path == selectedFile) { ^this.save };
			if(File.exists(path)) { Error("File already exists: " ++ path).throw };
			file = File(path, "w");
			if(file.isOpen.not) { Error("Could not create script: " ++ path).throw };
			protect { file.write(source) } { file.close };
			if(File.readAllString(path) != source) { Error("Script save could not be verified").throw };
			this.stopRun;
			savedSource = source; diskSource = source;
			this.refresh;
			index = folders.indexOfEqual(path);
			if(index.notNil) { this.selectFolder(index) } {
				index = files.indexOfEqual(path);
				if(index.notNil) { this.selectFile(index) } { this.previewFile(path) };
			};
			statusText.string_("Saved: " ++ path);
		} { |error| this.reportError(error); ^false };
		^true
	}

	save {
		var file, source = scriptText.string;
		if(selectedFile.isNil) { ^false };
		try {
			if(File.readAllString(selectedFile) != diskSource) {
				Error("File changed on disk; save refused. Copy your edits, then undo changes before reopening.").throw
			};
			file = File(selectedFile, "w");
			if(file.isOpen.not) { Error("Could not open script for saving").throw };
			protect { file.write(source) } { file.close };
			if(File.readAllString(selectedFile) != source) { Error("Script save could not be verified").throw };
			savedSource = source; diskSource = source;
			saveButton.value_(0); window.userCanClose_(true);
			statusText.string_("Saved: " ++ selectedFile);
		} { |error| saveButton.value_(this.isEdited.asInteger); this.reportError(error); ^false };
		^true
	}

	refreshTargets {
		var previous = targetPorts[portMenu.value], ports = BmcGodotInspector.activeTargetPorts;
		if(targetPortProvider.notNil) {
			previous = targetPortProvider.value;
			ports = if(previous.notNil) { [previous] } { #[] };
		};
		if(ports != targetPorts) {
			targetPorts = ports;
			portMenu.items_(if(ports.isEmpty) { ["No active scene targets"] } { ports.collect(_.asString) });
			portMenu.value_(ports.indexOfEqual(previous) ?? { 0 });
		};
		portMenu.enabled_(ports.notEmpty and: { targetPortProvider.isNil });
	}

	*messageForResult { |result, port|
		var message;
		if(result.isKindOf(BmcFrame).not) {
			Error("Shift-Return requires the snippet to return a BmcFrame for single-frame preview").throw
		};
		message = result.withTargetPort(port).asOSCMessage;
		Bmc.validateMessage(message);
		^message
	}

	sendFrame { |frame, port|
		var message = this.class.messageForResult(frame, port);
		NetAddr("127.0.0.1", Bmc.decoderPort).sendMsg(*message);
		^message
	}

	// Keep address dispatch separate from evaluation so new commands can get
	// their own validation and destination later.
	*automaticSendAddresses { ^#['/bunraku/vmc/frame'] }

	*automaticMessage { |result|
		var head;
		if(result.isKindOf(Array).not or: { result.isEmpty }) { ^nil };
		head = result.first;
		if(head.isKindOf(Symbol).not and: { head.isKindOf(String).not }) { ^nil };
		if(this.automaticSendAddresses.includes(head.asSymbol).not) { ^nil };
		Bmc.validateMessage(result);
		^result
	}

	sendEvaluationResult { |result|
		var message = this.class.automaticMessage(result), port;
		lastEvaluationSent = false;
		if(message.notNil) {
			if(targetPortProvider.notNil) {
				port = targetPortProvider.value;
				if(port.isNil) { Error("Select a scene target with a VMC port before sending frames.").throw };
				message = BmcFrame.fromOSC(message).withTargetPort(port).asOSCMessage;
			};
			NetAddr("127.0.0.1", Bmc.decoderPort).sendMsg(*message)
		};
		lastEvaluationSent = message.notNil;
		^result
	}

	*sentFrameStatus { |result, time|
		// Untimestamped snippets can still return frames with their own time.
		time = time ?? { result[if([2, 4].includes(result[1].asInteger)) { 6 } { 5 }] };
		^"Sent osc frame %".format(time.asFloat)
	}

	evaluateSnippet { |atCursor = false|
		var text, result, cursor = scriptText.selectionStart;
		if(selectedFile.isNil) { ^nil };
		try {
			this.rebuildSnippets;
			if(atCursor) {
				snippets.do { |entry, index| if(entry[\qtStart] <= cursor) { snippetIndex = index } }
			};
			this.selectSnippet(snippetIndex);
			text = snippets[snippetIndex][\text];
			result = this.evaluateText(text);
			statusText.string_(if(lastEvaluationSent) {
				this.class.sentFrameStatus(result, snippets[snippetIndex][\time])
			} { "Evaluated snippet: " ++ snippets[snippetIndex][\label] });
		} { |error| this.reportError(error) };
		^result
	}

	evaluateText { |text|
		var function, result, savedPath = thisProcess.nowExecutingPath;
		protect {
			thisProcess.nowExecutingPath = selectedFile;
			function = text.compile;
			if(function.isNil) { Error("Script compilation failed; see the Post window").throw };
			result = function.value;
			this.sendEvaluationResult(result);
		} { thisProcess.nowExecutingPath = savedPath };
		^result
	}

	runSelected {
		var entries, firstTime, lastTime;
		if(selectedFile.isNil) { ^this };
		this.stopRun;
		try {
			this.rebuildSnippets;
			if(rangeStartIndex.isNil) {
				Error("RUN requires ordered numeric snippet timestamps and a selected time range.").throw
			};
			// Snapshot the edited code and endpoints. Slider moves and edits during
			// playback apply to the next run, never to this schedule.
			entries = snippets.copyRange(rangeStartIndex, rangeEndIndex);
			firstTime = snippets[timedIndices.first][\time];
			lastTime = snippets[timedIndices.last][\time];
			if(entries.any { |entry| entry[\time].isNil }) {
				Error("Every snippet in the playback range must have a numeric timestamp.").throw
			};
			runButton.states_([["STOP"]]);
			playTask = Routine({
				var started = Main.elapsedTime, origin = entries.first[\time];
				try {
					entries.do { |entry|
						var delay = started + entry[\time] - origin - Main.elapsedTime, result;
						// Absolute deadlines avoid adding evaluation time to every gap.
						if(delay > 0) { delay.wait };
						this.updateProgress(entry[\time], firstTime, lastTime);
						result = this.evaluateText(entry[\text]);
						statusText.string_(if(lastEvaluationSent) {
							this.class.sentFrameStatus(result, entry[\time])
						} { "Playing: % seconds".format(entry[\time]) });
					};
					statusText.string_("Finished range: %–% seconds (% snippets)".format(
						origin, entries.last[\time], entries.size));
				} { |error| this.reportError(error) };
				playTask = nil;
				if(window.isClosed.not) { runButton.states_([["RUN"]]) };
			}).play(AppClock);
		} { |error| this.reportError(error) };
		^this
	}

	stopRun {
		if(playTask.notNil) {
			playTask.stop; playTask = nil;
			if(window.isClosed.not) {
				runButton.states_([["RUN"]]);
				statusText.string_("Playback stopped");
			}
		};
		^this
	}

	cmdPeriod { this.stopRun }

	reportError { |error|
		if(window.isClosed.not) { statusText.string_(error.errorString) };
		error.reportError;
	}

	close { if(this.canLeave) { window.close }; ^this }
}
