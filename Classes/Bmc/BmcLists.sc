// A compact, extensible inventory of the live-coding session's assets.
BmcLists {
	var <window, <projectList, <sceneList, <avatarList, <clipList, <statusText;
	var <pipelineButton, <resetButton, <xrButton, <sceneButton, <cameraButton;
	var <listeningBox, <cameraDataBox, <runningBox;
	var <loopBox, <runButton;
	var lastRunCode, interfacePlayers, avatarSettings, selectedAvatars = #[], controllingAvatar, changingControls = false;
	var <controllingMenu, <avatarCodeLines = #[];
	var avatarCodeByName;
	var <recordConflictWindow, <overwriteRecordButton, <renameRecordButton;
	var <bodyPartsList, <liveCodeField, <recordNameField, <recordButton, <clipCodeEditor;
	var statusPending = false, tick = 0, sceneRequest = 0;
	var scenes = #[], listedProject, listedScene;
	var projects = #[], avatars = #[], clips = #[], updater;
	*new { ^super.new.init }

	init {
		interfacePlayers = IdentitySet.new; avatarSettings = IdentityDictionary.new; avatarCodeByName = IdentityDictionary.new;
		{
			window = Window("BuMochi main", Rect(160, 120, 1200, 470));
			projectList = this.makeList;
			sceneList = this.makeList;
			sceneList.enterKeyAction_({ this.loadSelectedScene });
			sceneList.keyDownAction_({ |view, char, modifiers, unicode, keycode, key|
				if(modifiers.isShift and: {
					[13, 10, 3].includes(unicode) or: { [16r1000004, 16r1000005].includes(key) }
				}) { this.loadSelectedScene(true); true } { nil }
			});
			avatarList = this.makeList.selectionMode_(\multi);
			controllingMenu = PopUpMenu().items_(#[]).enabled_(false)
				.action_({ |menu| this.controlAvatar(selectedAvatars[menu.value]) });
			clipList = this.makeList;
			clipList.enterKeyAction_({ this.editSelectedClip });
			clipList.keyDownAction_({ |view, char, modifiers, unicode, keycode, key|
				if(modifiers.isShift and: {
					[13, 10, 3].includes(unicode) or: { [16r1000004, 16r1000005].includes(key) }
				}) { this.editSelectedClip; true } { nil }
			});
			bodyPartsList = this.makeList.selectionMode_(\multi)
				.items_(Bmc.boneNames.collect(_.asString)).selection_([])
				.selectionAction_({ this.bodyPartsChanged });
			liveCodeField = TextView().font_(Font.monospace(13)).fixedHeight_(72)
				.enterInterpretsSelection_(false);
			liveCodeField.keyDownAction_({ |view, char, modifiers, unicode, keycode, key|
				if(modifiers.isShift and: {
					[13, 10, 3].includes(unicode) or: { [16r1000004, 16r1000005].includes(key) }
				}) { this.evaluateLiveCode; true } { nil }
			});
			statusText = StaticText();
			runButton = Button().states_([["Run"], ["Stop"]]).action_({
				if(this.showStopButton) { this.stopInterfacePlayers } { this.evaluateLiveCode };
			});
			liveCodeField.connectFunction('textChanged()', { this.updateControls });
			loopBox = CheckBox().string_("loop").value_(false).action_({ this.generateClipCode });
			recordNameField = TextField();
			recordButton = Button().states_([["Record"], ["Stop recording"]])
				.action_({ this.performControl({ this.toggleRecording }) });
			pipelineButton = Button().states_([["Start BuMoChi pipeline"], ["Stop BuMoChi pipeline"]])
				.action_({ this.performControl({
					if(this.pipelineControlsActive) {
						Bmc.stopPipeline({ |code| this.setStatus(if(code == 0) { "Pipeline stopped" } { Bmc.pipelineError }) })
					} { Bmc.startPipeline; this.setStatus("Starting BuMoChi pipeline...") };
				}) });
			resetButton = Button().states_([["Reset ports & restart"]]).action_({
				this.performControl({
					resetButton.enabled_(false);
					this.setStatus("Resetting ports and restarting pipeline...");
					Bmc.restartPipeline({ |code|
						if(window.isClosed.not) { resetButton.enabled_(true) };
						this.setStatus(if(code == 0) { "Pipeline restart requested" } { Bmc.pipelineError });
					});
				})
			});
			xrButton = Button().states_([["Open XR-Animator"]]).action_({
				this.performControl({
					Bmc.openXRAnimator;
					this.setStatus("XR-Animator launch requested; enable camera and VMC output there.");
				})
			});
			listeningBox = CheckBox().string_("VMC listening").enabled_(false);
			cameraDataBox = CheckBox().string_("Camera data on").enabled_(false);
			runningBox = CheckBox().string_("Godot Scene running").enabled_(false);
			sceneButton = Button().states_([["Open Scene"], ["Close Scene"]]).action_({ |button|
				this.performControl({
					var scene = BmcGodotScene(Bmc.session.scene, Bmc.session.project);
					var done = { |value, error|
						this.setStatus(error ?? { "Scene command completed" });
						if(window.isClosed.not) { this.pollRuntime };
					};
					if(button.value == 1) { scene.open(done) } { scene.close(done) };
				})
			});
			cameraButton = Button().states_([["Animate from Camera"], ["Stop Camera Animation"]])
				.action_({ |button| this.performControl({
					if(button.value == 1) {
						Bmc.cameraTarget_(Bmc.session.avatar.avatarID);
					} { Bmc.stopCameraAnimation };
				}) });
			projectList.action_({ |view|
				this.atSelection(projects, view.value, { |name|
					BmcProject.load(name);
					this.refresh;
				})
			});
			avatarList.selectionAction_({ this.avatarSelectionChanged });
			avatarList.action_({ this.avatarSelectionChanged });
			clipList.action_({ |view|
				this.atSelection(clips, view.value, { |name|
					BmcClip.load(name); Bmc.library.select(name);
					this.generateClipCode;
				})
			});
			window.layout = VLayout(
				HLayout(pipelineButton, resetButton, xrButton),
				HLayout(listeningBox, cameraDataBox, runningBox, sceneButton, cameraButton),
				HLayout(
					[this.listColumn("Projects", projectList), stretch: 1],
					[this.listColumn("Scenes (enter to load,\nshift-enter to start)", sceneList), stretch: 1],
					[VLayout(HLayout(StaticText().string_("Avatars"), StaticText().string_("Now controlling:")),
						controllingMenu, avatarList), stretch: 1],
					[this.listColumn("Clips (type enter to\nedit selected clip)", clipList), stretch: 1],
					[this.listColumn("Body parts", bodyPartsList), stretch: 1]
				),
				HLayout(StaticText().string_("Live code (Shift-Enter to run)"),
					runButton, loopBox),
				liveCodeField,
				HLayout(Button().states_([["Refresh"]]).action_({ this.refresh }), [statusText, stretch: 1]),
				HLayout(StaticText().string_("Enter name of clip to record"),
					[recordNameField, stretch: 1], recordButton)
			);
			Bmc.session.addDependant(this);
			this.refresh;
			// Library selection has no change notification yet. Poll its cached
			// names/current selection, without loading clips or scanning disk.
			updater = Routine({ loop {
				this.updateControls;
				if(tick == 0) { this.updateClipSelection; this.pollRuntime };
				tick = (tick + 1) % 4;
				0.25.wait;
			} }).play(AppClock);
			window.onClose_({
				Bmc.session.removeDependant(this); updater.stop;
				if(recordConflictWindow.notNil) { recordConflictWindow.close };
			});
			window.front;
		}.defer;
		^this
	}

	setStatus { |text|
		if(window.isClosed.not) { statusText.string_(text.asString) };
	}
	performControl { |action|
		try { action.value } { |error|
			this.setStatus(error.errorString);
			resetButton.enabled_(true);
		};
		this.updateControls;
	}
	// Scene loading can start the service without the full pipeline launcher.
	// Use the same state for the button label and its start/stop action.
	pipelineControlsActive {
		^Bmc.pipelineRunning or: { Bmc.godotServiceReady }
	}
	toggleRecording {
		var name = recordNameField.string.stripWhiteSpace;
		if(Bmc.isRecording) {
			Bmc.stopRecording;
			this.refresh;
			this.setStatus("XR-Animator clip saved");
		} {
			if(name.isEmpty) { Error("Enter a clip name before recording").throw };
			if(name.contains($/) or: { name.contains($\\) } or: { name == "." } or: { name == ".." }) {
				Error("Enter a clip name, without a folder path").throw;
			};
			if(name.endsWith(".scd")) { name = name.drop(-4) };
			if(name.isEmpty) { Error("Enter a clip name before recording").throw };
			if(BmcClip.list.includes(name.asSymbol) or: { Bmc.savedClips.includes(name.asSymbol) }) {
				this.confirmRecordingOverwrite(name); ^this;
			};
			this.beginClipRecording(name);
		};
		^this
	}
	beginClipRecording { |name, path|
		var metadata = (project: Bmc.session.project, godotScene: Bmc.session.scene);
		if(path.notNil and: { PathName(path).extension == "bmc" }) {
			Bmc.recordBmc(name.asSymbol, nil, Bmc.cameraSource, \rawFrame, metadata, path);
		} {
			Bmc.record(name.asSymbol, nil, Bmc.cameraSource, \rawFrame, metadata, path);
		};
		recordNameField.string_(name);
		this.setStatus("Recording XR-Animator input: " ++ name);
		this.updateControls;
	}
	confirmRecordingOverwrite { |name|
		var clip = BmcClip.load(name), path = clip.path;
		if(recordConflictWindow.notNil) { recordConflictWindow.close };
		recordConflictWindow = Window("Clip already exists", Rect(220, 200, 560, 150));
		renameRecordButton = Button().states_([["Use a different name"]]).action_({
			recordConflictWindow.close;
			recordNameField.focus;
			this.setStatus("Enter a different clip name, then press Record.");
		});
		overwriteRecordButton = Button().states_([["Overwrite"]]).action_({
			recordConflictWindow.close;
			if(window.isClosed.not) { this.performControl({ this.beginClipRecording(name, path) }) };
		});
		recordConflictWindow.layout = VLayout(
			StaticText().string_("Clip '%' already exists.\nUse a different name, or overwrite it when recording stops.".format(name)),
			HLayout(renameRecordButton, overwriteRecordButton)
		);
		recordConflictWindow.front;
		renameRecordButton.focus;
		this.updateControls;
	}

	updateControls {
		runButton.value_(this.showStopButton.asInteger);
		recordButton.value_(Bmc.isRecording.asInteger);
		recordNameField.enabled_(Bmc.isRecording.not);
		pipelineButton.value_(this.pipelineControlsActive.asInteger);
		pipelineButton.enabled_(Bmc.pipelineStopping.not);
		cameraDataBox.value_(Bmc.animationDataInputActive.asInteger);
		cameraButton.value_(Bmc.cameraAnimationActive.asInteger);
		sceneButton.enabled_(Bmc.session.project.notNil and: { Bmc.session.scene.notNil } and: { Bmc.godotServiceReady });
		if(sceneButton.enabled.not) {
			runningBox.value_(false); listeningBox.value_(false); sceneButton.value_(0);
		};
	}
	pollRuntime {
		var project = Bmc.session.project, scene = Bmc.session.scene;
		if(statusPending or: { project.isNil } or: { scene.isNil } or: { Bmc.godotServiceReady.not }) { ^this };
		statusPending = true;
		try {
			Bmc.godotSceneStatus(project, scene, Bmc.session.ports, { |data, error|
				statusPending = false;
				if(window.isClosed.not and: { Bmc.session.project == project } and: { Bmc.session.scene == scene }) {
					runningBox.value_(error.isNil and: { data.notNil } and: { data[\running] == true });
					listeningBox.value_(error.isNil and: { data.notNil } and: { data[\listening] == true });
					sceneButton.value_(runningBox.value.asInteger);
				};
			});
		} { |error| statusPending = false; this.setStatus(error.errorString) };
	}

	listColumn { |label, list|
		^VLayout(StaticText().string_(label).minWidth_(150).fixedHeight_(36), list)
	}
	editSelectedClip {
		this.atSelection(clips, clipList.value, { |name|
			var clip = BmcClip.load(name), path = clip.path;
			if(path.isNil or: { PathName(path).extension != "scd" }) {
				path = if(path.isNil) { Bmc.library.defaultScdPathFor(name) } {
					PathName(path).pathOnly +/+ (PathName(path).fileNameWithoutExtension ++ ".scd")
				};
				// Preserve any existing editable script when opening a binary clip.
				if(File.exists(path).not) { clip.writeScd(path) };
			};
			clipCodeEditor = ScriptBrowser(PathName(path).pathOnly);
			clipCodeEditor.targetPortProvider_({
				var target = Bmc.session.selectedTarget;
				if(target.notNil) { Bmc.session.avatar(target).vmcPort } { nil }
			});
			clipCodeEditor.refreshTargets;
			clipCodeEditor.previewFile(path);
		});
		^this
	}

	selectedClipName {
		var index = clipList.value;
		^if(index.notNil and: { index >= 0 } and: { index < clips.size }) { clips[index] } { nil }
	}

	avatarSelectionChanged {
		var names = avatarList.selection.sort.collect { |index| avatars[index] }.reject(_.isNil);
		var clip = this.selectedClipName ?? { Bmc.library.currentName };
		if(changingControls or: { names == selectedAvatars }) { ^this };
		selectedAvatars = names;
		selectedAvatars.do { |name|
			if(avatarSettings[name].isNil or: { avatarSettings[name][\clip].isNil }) {
				avatarSettings[name] = (clip: clip, bones: this.selectedBones.copy, loop: loopBox.value);
			};
		};
		controllingMenu.items_(selectedAvatars.collect(_.asString)).enabled_(selectedAvatars.notEmpty);
		if(selectedAvatars.includes(controllingAvatar).not) { controllingAvatar = selectedAvatars.first };
		this.controlAvatar(controllingAvatar);
		this.renderAvatarCode;
	}
	controlAvatar { |name|
		var settings;
		controllingAvatar = name;
		if(name.isNil) { ^this };
		controllingMenu.value_(selectedAvatars.indexOf(name));
		settings = avatarSettings[name];
		if(settings[\clip].isNil) { settings[\clip] = this.selectedClipName ?? { Bmc.library.currentName } };
		changingControls = true;
		bodyPartsList.selection_(settings[\bones].collect { |bone| Bmc.boneNames.indexOf(bone) });
		loopBox.value_(settings[\loop]);
		clipList.value_(clips.indexOf(settings[\clip]));
		if(settings[\clip].notNil) { BmcClip.load(settings[\clip]); Bmc.library.select(settings[\clip]) };
		changingControls = false;
		if(Bmc.session.selectedTarget != name) { Bmc.session.selectTarget(name) };
		this.renderAvatarCode;
	}
	generateClipCode {
		var settings;
		if(changingControls) { ^this };
		if(controllingAvatar.isNil) { liveCodeField.string_(""); ^this };
		settings = avatarSettings[controllingAvatar];
		settings[\clip] = this.selectedClipName ?? { settings[\clip] ?? { Bmc.library.currentName } };
		settings[\bones] = this.selectedBones;
		settings[\loop] = loopBox.value;
		// Avatars selected before the first clip inherit that initial choice.
		selectedAvatars.do { |name|
			if(avatarSettings[name][\clip].isNil) { avatarSettings[name] = settings.copy };
		};
		this.renderAvatarCode;
		^this
	}
	avatarPlaybackCode { |avatar|
		var settings = avatarSettings[avatar], code;
		if(settings.isNil or: { settings[\clip].isNil }) { ^nil };
		code = "BmcAvatar.named(%).play(%".format(avatar.asString.asCompileString, settings[\clip].asString.asCompileString);
		if(settings[\loop]) { code = code ++ ", loop: true" };
		if(settings[\bones].notEmpty) {
			code = code ++ ", bones: [" ++ settings[\bones].collect(_.asCompileString).join(", ") ++ "]";
		};
		^code ++ ");"
	}
	renderAvatarCode {
		// Keep each avatar's command independently, then assemble it in list order.
		selectedAvatars.do { |avatar| avatarCodeByName[avatar] = this.avatarPlaybackCode(avatar) };
		avatarCodeLines = selectedAvatars.collect { |avatar| avatarCodeByName[avatar] }.reject(_.isNil);
		liveCodeField.string_(avatarCodeLines.join("\n"));
		this.setStatus(if(avatarCodeLines.isEmpty) {
			"Select avatars and a clip to generate playback code."
		} { "Updated playback code for selected avatars." });
	}

	selectedBones {
		^bodyPartsList.selection.sort.collect { |index| Bmc.boneNames[index] }
	}
	bodyPartsChanged {
		var bones = this.selectedBones;
		var rule = if(bones.isEmpty) { \overwrite } { bones };
		if(changingControls) { ^this };
		this.generateClipCode;
		interfacePlayers = interfacePlayers.select { |player| player.isPlaying };
		interfacePlayers.do { |player|
			if(player.avatar.notNil and: { player.avatar.avatarID == controllingAvatar }) { player.compositionRule_(rule) };
		};
		^this
	}
	showStopButton { ^this.interfacePlaying and: { liveCodeField.string == lastRunCode } }
	interfacePlaying { ^interfacePlayers.any { |player| player.isPlaying } }
	stopInterfacePlayers {
		interfacePlayers.do { |player| if(player.isPlaying) { player.stop } };
		interfacePlayers.clear;
		this.setStatus("Playback stopped");
		this.updateControls;
		^this
	}

	evaluateLiveCode {
		var result, previous = IdentityDictionary.new;
		this.stopInterfacePlayers;
		lastRunCode = liveCodeField.string;
		Bmc.players.values.do { |player| previous[player] = player.task };
		protect {
			try {
				result = lastRunCode.interpret;
				this.setStatus("Live code evaluated");
			} { |error| this.setStatus(error.errorString); error.reportError };
		} {
			// Track actual players started here, including multiple commands and
			// restarted named players. Other windows' players are left alone.
			interfacePlayers = interfacePlayers.select { |player| player.isPlaying };
			Bmc.players.values.do { |player|
				if(player.isPlaying and: {
					previous.includesKey(player).not or: { previous[player] !== player.task }
				}) { interfacePlayers.add(player) };
			};
			this.updateControls;
		};
		^result
	}

	makeList {
		^ListView().minWidth_(150).palette_(QPalette.light
			.highlight_(Color(1, 0.9, 0.4)).highlightText_(Color(0, 0, 0.7)))
	}
	atSelection { |names, index, action|
		if(index.notNil and: { index >= 0 } and: { index < names.size }) {
			try { action.value(names[index]) } { |error| statusText.string_(error.errorString) };
		};
	}
	loadSelectedScene { |start = false|
		var project = Bmc.session.project, revision = Bmc.session.revision;
		if(project.isNil or: { listedProject != project }) { ^this };
		this.atSelection(scenes, sceneList.value, { |path|
			var request, done;
			sceneRequest = sceneRequest + 1; request = sceneRequest;
			done = { |scene, error|
				if(window.isClosed.not and: { request == sceneRequest } and: { Bmc.session.project == project }) {
					if(error.notNil) { this.setStatus(error) } {
						this.syncSession; this.updateControls; this.pollRuntime;
						this.setStatus("% scene: % — % avatars".format(if(start) { "Started" } { "Loaded" }, path, avatars.size));
					};
				};
			};
			this.setStatus(if(Bmc.godotServiceReady) { "Loading scene: " ++ path } { "Starting BuMoChi Godot service..." });
			BmcGodotInspector.ensureService({ |error|
				if(window.isClosed.not and: { request == sceneRequest } and: { Bmc.session.revision == revision }) {
					if(error.notNil) { this.setStatus(error) } {
						this.performControl({
							var scene = BmcGodotScene(path, project);
							if(start) { scene.open(done) } { scene.load(done) };
						});
					};
				};
			});
		});
		^this
	}

	refreshScenes {
		listedProject = Bmc.session.project;
		scenes = if(listedProject.isNil) { #[] } { BmcGodotScene.list(listedProject) };
		sceneList.items_(scenes);
		listedScene = Bmc.session.scene;
		sceneList.value_(scenes.indexOfEqual(listedScene) ?? { if(scenes.isEmpty) { -1 } { 0 } });
	}
	refresh {
		if(window.isNil or: { window.isClosed }) { ^this };
		projects = BmcProject.list;
		clips = BmcClip.list;
		projectList.items_(projects.collect(_.asString));
		clipList.items_(clips.collect(_.asString));
		this.refreshScenes;
		this.syncSession;
		this.updateClipSelection;
		^this
	}
	syncSession {
		var currentAvatars = BmcAvatar.list;
		if(listedProject != Bmc.session.project) { this.refreshScenes };
		if(listedScene != Bmc.session.scene) {
			listedScene = Bmc.session.scene;
			sceneList.value_(scenes.indexOfEqual(listedScene) ?? { -1 });
		};
		if(currentAvatars != avatars) {
			changingControls = true;
			avatars = currentAvatars; avatarList.items_(avatars.collect(_.asString));
			avatarSettings.clear; avatarCodeByName.clear; selectedAvatars = #[]; controllingAvatar = nil;
			avatarList.selection_([avatars.indexOf(Bmc.session.selectedTarget)].reject(_.isNil));
			changingControls = false;
			this.avatarSelectionChanged;
		};
		projectList.value_(projects.indexOfEqual(Bmc.session.project) ?? { -1 });
		statusText.string_(if(Bmc.session.project.isNil) {
			"Select a project; load a scene to discover its avatars."
		} {
			if(Bmc.session.scene.isNil) {
				"Project: % — select a scene and press Enter to list avatars.".format(Bmc.session.project)
			} { "Project: %    Scene: %".format(Bmc.session.project, Bmc.session.scene) }
		});
	}
	updateClipSelection {
		var names = (clips ++ Bmc.library.names).asSet.asArray.sort;
		if(names != clips) { clips = names; clipList.items_(clips.collect(_.asString)) };
		clipList.value_(clips.indexOfEqual(Bmc.library.currentName) ?? { -1 });
	}
	update { |session, what|
		if([\project, \selection, \target].includes(what)) {
			{ if(window.notNil and: { window.isClosed.not }) { this.syncSession; this.updateControls; this.pollRuntime } }.defer;
		};
	}
	close { if(window.notNil) { window.close }; ^this }
}

+Bmc {
	*gui { ^this.lists }
	*lists { ^BmcLists.new }
}
