// A compact, extensible inventory of the live-coding session's assets.
BmcLists {
	var <window, <projectList, <sceneList, <avatarList, <clipList, <statusText;
	var <pipelineButton, <resetButton, <xrButton, <sceneButton, <cameraButton;
	var <listeningBox, <cameraDataBox, <runningBox;
	var statusPending = false, tick = 0, sceneRequest = 0;
	var scenes = #[], listedProject, listedScene;
	var projects = #[], avatars = #[], clips = #[], updater;
	*new { ^super.new.init }

	init {
		{
			window = Window("BuMoChi Lists", Rect(160, 120, 1200, 430));
			projectList = this.makeList;
			sceneList = this.makeList;
			sceneList.enterKeyAction_({ this.loadSelectedScene });
			sceneList.keyDownAction_({ |view, char, modifiers, unicode, keycode, key|
				if(modifiers.isShift and: {
					[13, 10, 3].includes(unicode) or: { [16r1000004, 16r1000005].includes(key) }
				}) { this.loadSelectedScene(true); true } { nil }
			});
			avatarList = this.makeList;
			clipList = this.makeList;
			statusText = StaticText();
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
			avatarList.action_({ |view|
				this.atSelection(avatars, view.value, { |name| Bmc.session.selectTarget(name) })
			});
			clipList.action_({ |view|
				this.atSelection(clips, view.value, { |name|
					BmcClip.load(name); Bmc.library.select(name);
					statusText.string_("Selected clip: " ++ name);
				})
			});
			window.layout = VLayout(
				HLayout(pipelineButton, resetButton, xrButton),
				HLayout(listeningBox, cameraDataBox, runningBox, sceneButton, cameraButton),
				HLayout(
					VLayout(StaticText().string_("Projects"), projectList),
					VLayout(StaticText().string_("Scenes (enter to load, shift-enter to start)"), sceneList),
					VLayout(StaticText().string_("Avatars"), avatarList),
					VLayout(StaticText().string_("Clips"), clipList)
				),
				HLayout(Button().states_([["Refresh"]]).action_({ this.refresh }), [statusText, stretch: 1])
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
			window.onClose_({ Bmc.session.removeDependant(this); updater.stop });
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
	updateControls {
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

	makeList {
		^ListView().minWidth_(200).palette_(QPalette.light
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
		avatars = BmcAvatar.list;
		clips = BmcClip.list;
		projectList.items_(projects.collect(_.asString));
		avatarList.items_(avatars.collect(_.asString));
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
			avatars = currentAvatars; avatarList.items_(avatars.collect(_.asString));
		};
		projectList.value_(projects.indexOfEqual(Bmc.session.project) ?? { -1 });
		avatarList.value_(avatars.indexOfEqual(Bmc.session.selectedTarget) ?? { -1 });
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
