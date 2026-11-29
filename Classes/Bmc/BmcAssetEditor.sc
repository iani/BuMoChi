BmcAssetEditor {
	var <window, <projectView, <selectedProject, <selectedScene;
	var projectList, sceneList, avatarList, details, statusText, inspection;
	var avatarNameField, confirmAvatarButton, avatarMappings;
	var assetPathField, projectRevision = 0;
	var playSceneButton, runningBox, listeningBox, statusUpdater, statusPending = false;
	var clipPresetView, clipList, presetList, bodyPartsList;
	var selectAllBodiesButton, unselectAllBodiesButton;
	var addPresetButton, playPresetButton, stopPresetButton;
	var selectedClipName, selectedPresetName, scenePresetAssignments;
	var animateCameraButton, recordClipButton;
	var newClipNameField, frameCountBox, cameraDataBox, statusTick = 0, activeRecordingName;
	var pipelineWaiter;
	var hostWindow, compact = false, readyAction;
	var <>targetSelectionAction;

	*new { |hostWindow, compact = false, readyAction| ^super.new.init(hostWindow, compact, readyAction) }

	init { |argHostWindow, argCompact = false, argReadyAction|
		hostWindow = argHostWindow; compact = argCompact; readyAction = argReadyAction;
		avatarMappings = IdentityDictionary.new;
		scenePresetAssignments = IdentityDictionary.new;
		this.build;
		^this
	}

	setStatus { |text| statusText.string_(text.asString) }

	startPipeline {
		Bmc.startPipeline;
		this.setStatus("Starting BuMoChi pipeline; waiting for Godot service...");
		if(pipelineWaiter.notNil) { pipelineWaiter.stop };
		pipelineWaiter = Routine({
			var waited = 0;
			// Allow the launcher's port checks and child-process checks to finish.
			2.wait;
			while { Bmc.pipelineRunning and: { Bmc.godotServiceReady.not }
				and: { waited < 15 } } {
				0.25.wait;
				waited = waited + 0.25
			};
			if(Bmc.pipelineRunning and: { Bmc.godotServiceReady }) {
				this.reloadAssets
			} {
				this.setStatus(Bmc.pipelineError ?? {
					"Pipeline did not become ready. See the post window and pipeline logs."
				})
			}
		}).play(AppClock);
		^this
	}

	stopPipeline {
		if(pipelineWaiter.notNil) {
			pipelineWaiter.stop;
			pipelineWaiter = nil
		};
		this.setStatus("Stopping BuMoChi pipeline...");
		Bmc.stopPipeline({ |exitCode|
			this.setStatus(if(exitCode == 0) {
				"BuMoChi pipeline stopped."
			} { Bmc.pipelineError ?? { "Pipeline cleanup is already running." } })
		});
		^this
	}

	showError { |error|
		// Exception.asString only says "an Error". errorString contains the
		// explanatory message supplied when the Error was created.
		this.setStatus(error.tryPerform(\errorString) ?? { error.asString });
		error.reportError;
		^this
	}

	currentSceneReport {
		var scenes;
		if(inspection.isNil or: { selectedScene.isNil }) { ^nil };
		scenes = inspection[\scenes] ?? { #[] };
		^scenes.detect { |scene| scene[\path] == selectedScene }
	}

	currentAvatars {
		var scene = this.currentSceneReport;
		if(scene.isNil) { ^#[] };
		^scene[\avatarCandidates] ?? { #[] }
	}

	avatarKey { |avatar|
		^"%|%|%".format(selectedProject, selectedScene, avatar[\nodePath]).asSymbol
	}

	targetNameFor { |avatar|
		^if(Bmc.session.project == selectedProject and: { Bmc.session.scene == selectedScene }) {
			Bmc.session.targetName(avatar[\nodePath], avatar[\name])
		} { avatarMappings[this.avatarKey(avatar)] ?? { avatar[\name].asSymbol } }
	}

	targetNames {
		^this.currentAvatars.collect { |avatar| this.targetNameFor(avatar) }
	}

	expectedPorts {
		^this.currentAvatars.collect { |avatar| avatar[\vmcPort].asInteger }
			.select { |port| port > 0 }.asSet.asArray.sort
	}

	refreshAvatarList { |selectedIndex = 0|
		var avatars = this.currentAvatars;
		avatarList.items_(avatars.collect { |avatar|
			"% — port % (%)".format(
				this.targetNameFor(avatar), avatar[\vmcPort],
				if(avatarMappings.includesKey(this.avatarKey(avatar))) {
					"confirmed"
				} {
					avatar[\confidence]
				})
		});
		if(avatars.notEmpty) {
			selectedIndex = selectedIndex.clip(0, avatars.size - 1);
			avatarList.value_(selectedIndex);
			this.selectAvatarAt(selectedIndex)
		} {
			avatarNameField.string_("")
		};
		^this
	}

	selectAvatarAt { |index|
		var avatars = this.currentAvatars;
		if(index.inclusivelyBetween(0, avatars.size - 1)) {
			avatarNameField.string_(this.targetNameFor(avatars[index]).asString);
			if(Bmc.session.targets.includesKey(this.targetNameFor(avatars[index]))) {
				Bmc.session.selectTarget(this.targetNameFor(avatars[index]))
			}
		};
		targetSelectionAction.value(this);
		^this
	}

	selectedTargetPort {
		var avatars = this.currentAvatars, index = avatarList.value, port;
		if(index.isNil or: { index < 0 } or: { index >= avatars.size }) { ^nil };
		port = avatars[index][\vmcPort];
		if(port.isNil or: { port.asInteger < 1 } or: { port.asInteger > 65535 }) { ^nil };
		^port.asInteger
	}

	confirmAvatarName {
		var avatars = this.currentAvatars;
		var index = avatarList.value;
		var avatar, name, duplicate;
		if(index.inclusivelyBetween(0, avatars.size - 1).not) {
			Error("Select an avatar before confirming its target name").throw
		};
		name = avatarNameField.string.stripWhiteSpace;
		if(name.isEmpty) { Error("Avatar target name may not be empty").throw };
		avatar = avatars[index];
		duplicate = avatars.detect { |other|
			(other !== avatar) and: { this.targetNameFor(other) == name.asSymbol }
		};
		if(duplicate.notNil) {
			Error("Target name is already used in this Scene: %".format(name)).throw
		};
		avatarMappings[this.avatarKey(avatar)] = name.asSymbol;
		Bmc.session.renameTarget(avatar[\nodePath], name);
		this.refreshAvatarList(index);
		this.setStatus("Confirmed target % for node %"
			.format(name, avatar[\nodePath]));
		^name.asSymbol
	}

	sceneKey {
		if(selectedProject.isNil or: { selectedScene.isNil }) { ^nil };
		^"%|%".format(selectedProject, selectedScene).asSymbol
	}

	assignmentKey {
		if(this.sceneKey.isNil or: { selectedClipName.isNil }
			or: { selectedPresetName.isNil }) { ^nil };
		^"%|%|%".format(this.sceneKey, selectedClipName, selectedPresetName).asSymbol
	}

	refreshClips {
		var names;
		Bmc.refreshSavedClips;
		names = Bmc.savedClips;
		clipList.items_(names.collect(_.asString));
		selectedClipName = if(names.includes(selectedClipName)) {
			selectedClipName
		} {
			names.first
		};
		if(selectedClipName.notNil) {
			clipList.value_(names.indexOfEqual(selectedClipName));
			this.selectClipAt(clipList.value)
		} {
			presetList.items_(#[]);
			selectedPresetName = nil;
			frameCountBox.value_(0);
			bodyPartsList.selection_(#[])
		};
		^this
	}

	selectClipAt { |index|
		var names = Bmc.savedClips;
		if(index.inclusivelyBetween(0, names.size - 1).not) { ^this };
		selectedClipName = names[index];
		this.updateFrameCount;
		this.refreshPresets;
		^this
	}

	updateFrameCount {
		var clip;
		if(Bmc.isRecording) {
			frameCountBox.value_(Bmc.recordingFrameCount);
			^this
		};
		clip = if(selectedClipName.isNil) { nil } { Bmc.clip(selectedClipName) };
		frameCountBox.value_(if(clip.isNil) { 0 } { clip.size });
		^this
	}

	refreshPresets {
		var names;
		if(selectedClipName.isNil) { presetList.items_(#[]); ^this };
		names = Bmc.clipPresets(selectedClipName);
		presetList.items_(names.collect(_.asString));
		selectedPresetName = names.first;
		if(names.notEmpty) {
			presetList.value_(0);
			this.loadSelectedPresetBones
		} {
			bodyPartsList.selection_(#[])
		};
		^this
	}

	selectPresetAt { |index|
		var names;
		if(selectedClipName.isNil) { ^this };
		names = Bmc.clipPresets(selectedClipName);
		if(index.inclusivelyBetween(0, names.size - 1)) {
			selectedPresetName = names[index];
			this.loadSelectedPresetBones
		};
		^this
	}

	loadSelectedPresetBones {
		var preset, bones, indexes;
		if(selectedClipName.isNil or: { selectedPresetName.isNil }) {
			bodyPartsList.selection_(#[]);
			^this
		};
		preset = Bmc.clipPreset(selectedClipName, selectedPresetName);
		bones = BmcBoneSets.resolve(preset.bones);
		indexes = bones.collect { |bone| Bmc.boneNames.indexOfEqual(bone) }
			.reject(_.isNil);
		bodyPartsList.selection_(indexes);
		^this
	}

	selectedBones {
		var indexes = bodyPartsList.selection ?? { #[] };
		var bones = indexes.collect { |index| Bmc.boneNames[index] };
		if(bones.size == Bmc.boneNames.size) { ^\all };
		^bones
	}

	selectedTargetNames {
		var avatars = this.currentAvatars, index = avatarList.value;
		if(index.inclusivelyBetween(0, avatars.size - 1)) {
			^[this.targetNameFor(avatars[index])]
		};
		^this.targetNames
	}

	addSelectedPresetToScene {
		var preset, targets, assigned;
		if(this.currentSceneReport.isNil) {
			Error("Select a Godot-verified Scene first").throw
		};
		if(selectedClipName.isNil or: { selectedPresetName.isNil }) {
			Error("Select a Clip and Preset first").throw
		};
		targets = this.selectedTargetNames;
		if(targets.isEmpty) { Error("The selected Scene has no avatar target").throw };
		preset = Bmc.clipPreset(selectedClipName, selectedPresetName);
		assigned = BmcClipPreset(preset.name, preset.sourceClip, preset.startFrame,
			preset.endFrame, preset.looping, preset.speed, this.selectedBones, targets,
			preset.sonificationCode, preset.modificationCode);
		scenePresetAssignments[this.assignmentKey] = assigned;
		this.setStatus("Added preset % to % for target %; % body part(s)"
			.format(selectedPresetName, selectedScene, targets.join(", "),
				BmcBoneSets.resolve(assigned.bones).size));
		^assigned
	}

	prepareAssignedTargets { |preset|
		var avatars = this.currentAvatars;
		preset.targets.do { |target|
			var detected = avatars.detect { |avatar| this.targetNameFor(avatar) == target };
			var bmcAvatar;
			if(detected.isNil) { Error("Scene target is unavailable: %".format(target)).throw };
			bmcAvatar = Bmc.avatar(target) ?? { Bmc.addAvatar(target, target.asString) };
			bmcAvatar.vmcPort_(detected[\vmcPort]);
		};
		^this
	}

	playAssignedPreset {
		var preset = scenePresetAssignments[this.assignmentKey];
		var clip, targets;
		if(preset.isNil) {
			if(selectedClipName.isNil) { Error("Select an animation Clip first").throw };
			targets = this.selectedTargetNames;
			if(targets.isEmpty) { Error("Select a Godot Scene avatar target first").throw };
			clip = Bmc.clip(selectedClipName);
			if(clip.isNil or: { clip.isEmpty }) { Error("The selected Clip is empty").throw };
			preset = if(selectedPresetName.notNil) {
				Bmc.clipPreset(selectedClipName, selectedPresetName)
			} {
				BmcClipPreset(\fullClip, selectedClipName, 0, clip.size - 1)
			};
			preset = BmcClipPreset(preset.name, preset.sourceClip, preset.startFrame,
				preset.endFrame, preset.looping, preset.speed, preset.bones, targets,
				preset.sonificationCode, preset.modificationCode);
		};
		this.prepareAssignedTargets(preset);
		Bmc.playPresetObject(preset);
		this.setStatus("Playing preset % on %".format(preset.name, preset.targets.join(", ")));
		^this
	}

	stopAssignedPreset {
		Bmc.playerNames.select { |name| name.asString.beginsWith("clipEditor") }
			.do { |name| Bmc.stopPlayback(name) };
		this.setStatus("Preset playback stopped");
		^this
	}

	toggleCameraAnimation { |enabled|
		var avatars = this.currentAvatars, index = avatarList.value;
		var detected, target, bmcAvatar;
		if(enabled.not) {
			Bmc.stopCameraAnimation;
			this.setStatus("Camera animation stopped; incoming data and recording remain available");
			^this
		};
		if(index.inclusivelyBetween(0, avatars.size - 1).not) {
			Error("Select a Scene avatar target first").throw
		};
		detected = avatars[index];
		target = this.targetNameFor(detected);
		bmcAvatar = Bmc.avatar(target) ?? { Bmc.addAvatar(target, target.asString) };
		bmcAvatar.vmcPort_(detected[\vmcPort]);
		Bmc.cameraTarget_(target);
		this.setStatus("Animating % from camera data".format(target));
		^this
	}

	toggleClipRecording { |enabled|
		var name = newClipNameField.string.stripWhiteSpace;
		if(enabled) {
			if(name.isEmpty) { Error("Enter a new Clip name before recording").throw };
			if(Bmc.savedClips.includes(name.asSymbol)) {
				Error("Clip name already exists: %".format(name)).throw
			};
			Bmc.record(name.asSymbol, nil, Bmc.cameraSource, \rawFrame,
				(project: selectedProject, godotScene: selectedScene));
			activeRecordingName = name.asSymbol;
			frameCountBox.value_(0);
			this.setStatus("Recording Clip %".format(name))
		} {
			if(Bmc.isRecording) {
				Bmc.stopRecording;
				selectedClipName = activeRecordingName;
				activeRecordingName = nil;
				this.refreshClips;
				this.setStatus("Clip recording saved")
			}
		};
		^this
	}

	playSelectedScene {
		var scene = this.currentSceneReport;
		var project = selectedProject, scenePath = selectedScene;
		var revision = projectRevision;
		if(scene.isNil) { Error("Select a Godot-verified Scene before playing").throw };
		if(scene[\loadable] != true) { Error("The selected Godot Scene is not loadable").throw };
		if(Bmc.godotServiceReady.not) { Error("The BuMoChi Godot service is not running").throw };
		this.setStatus("Launching %...".format(scenePath));
		Bmc.playGodotScene(project, scenePath, this.expectedPorts, { |data, error|
			{
				if(revision == projectRevision and: { project == selectedProject }
					and: { scenePath == selectedScene }) {
					if(error.notNil) {
						runningBox.value_(0);
						listeningBox.value_(0);
						playSceneButton.value_(0);
						this.setStatus("Godot launch failed: " ++ error)
					} {
						runningBox.value_(data[\running].asInteger);
						playSceneButton.value_(data[\running].asInteger);
						this.setStatus("Godot Scene launched; checking VMC listener...")
					}
				}
			}.defer
		});
		^this
	}

	stopSelectedScene {
		var project = selectedProject, scenePath = selectedScene;
		var revision = projectRevision;
		if(project.isNil or: { scenePath.isNil }) { ^this };
		this.setStatus("Stopping Godot Scene...");
		Bmc.stopGodotScene(project, scenePath, { |data, error|
			{
				if(revision == projectRevision) {
					if(error.notNil) {
						this.setStatus("Could not stop Godot Scene: " ++ error)
					} {
						runningBox.value_(0);
						listeningBox.value_(0);
						playSceneButton.value_(0);
						this.setStatus("Godot Scene stopped")
					}
				}
			}.defer
		});
		^this
	}

	updateRuntimeStatus {
		var project = selectedProject, scenePath = selectedScene;
		var revision = projectRevision;
		var ports;
		if(statusPending or: { inspection.isNil } or: { scenePath.isNil }
			or: { Bmc.godotServiceReady.not }) { ^this };
		ports = this.expectedPorts;
		statusPending = true;
		Bmc.godotSceneStatus(project, scenePath, ports, { |data, error|
			{
				statusPending = false;
				if(revision == projectRevision and: { project == selectedProject }
					and: { scenePath == selectedScene }) {
					if(error.notNil) {
						runningBox.value_(0);
						listeningBox.value_(0);
						playSceneButton.value_(0)
					} {
						runningBox.value_(data[\running].asInteger);
						playSceneButton.value_(data[\running].asInteger);
						listeningBox.value_(data[\listening].asInteger)
					}
				}
			}.defer
		});
		^this
	}

	selectAssetFolder {
		FileDialog({ |paths|
			if(paths.notEmpty) {
				try { this.setAssetFolder(paths.first) } { |error|
					this.showError(error)
				}
			}
		}, fileMode: 2);
		^this
	}

	setAssetFolder { |path|
		Bmc.setDataFolder(path);
		avatarMappings.clear;
		scenePresetAssignments.clear;
		selectedClipName = nil;
		selectedPresetName = nil;
		^this.reloadAssets
	}

	reloadAssets {
		this.refreshClips;
		this.refreshProjects;
		^this
	}

	refreshProjects {
		var projects = Bmc.projects;
		projectRevision = projectRevision + 1;
		assetPathField.string_(Bmc.dataFolder);
		selectedProject = nil;
		selectedScene = nil;
		inspection = nil;
		runningBox.value_(0);
		listeningBox.value_(0);
		playSceneButton.value_(0);
		avatarNameField.string_("");
		details.string_("");
		projectList.items_(projects.collect(_.asString));
		if(projects.isEmpty) {
			this.setStatus("No Godot Projects found. Please copy some projects in the GodotProjects folder and reload");
			sceneList.items_(#[]);
			avatarList.items_(#[])
		} {
			projectList.value_(projects.indexOfEqual(Bmc.session.project) ?? { 0 });
			this.selectProject(projects[projectList.value])
		};
		^this
	}

	selectProject { |projectName|
		var filesystemScenes, revision, sessionRevision;
		projectRevision = projectRevision + 1;
		revision = projectRevision;
		playSceneButton.value_(0);
		avatarNameField.string_("");
		selectedProject = projectName.asSymbol;
		Bmc.session.selectProject(projectName);
		sessionRevision = Bmc.session.revision;
		selectedScene = nil;
		runningBox.value_(0);
		listeningBox.value_(0);
		inspection = nil;
		filesystemScenes = Bmc.projectScenes(selectedProject);
		sceneList.items_(filesystemScenes);
		avatarList.items_(#[]);
		details.string_(if(compact) {
			"Godot Project: %    |    Scene: %    |    Root node: awaiting inspection"
			.format(selectedProject, filesystemScenes.first ?? { "none" })
		} {
			"Project folder: %\nGodot inspection pending".format(BmcGodotProjectLibrary.projectPath(selectedProject))
		});
		if(filesystemScenes.notEmpty) {
			sceneList.value_(0);
			selectedScene = filesystemScenes.first
		};
		if(Bmc.godotServiceReady.not) {
			this.setStatus("Filesystem Scenes shown. Start the BuMoChi pipeline to verify them in Godot.");
			^this
		};
		this.setStatus("Inspecting % with Godot...".format(selectedProject));
		Bmc.inspectProjectData(selectedProject, { |data, error|
			{
				if(revision == projectRevision and: { selectedProject == projectName.asSymbol }
					and: { sessionRevision == Bmc.session.revision }) {
					if(error.notNil) {
						this.setStatus("Inspection failed: " ++ error)
					} {
						this.applyInspection(data)
					}
				}
			}.defer
		});
		^this
	}

	applyInspection { |data|
		var scenes;
		inspection = data;
		scenes = data[\scenes] ?? { #[] };
		sceneList.items_(scenes.collect { |scene| scene[\path].asString });
		if(scenes.notEmpty) {
			sceneList.value_(sceneList.items.indexOfEqual(Bmc.session.scene) ?? { 0 });
			this.selectSceneAt(sceneList.value)
		} {
			selectedScene = nil;
			avatarList.items_(#[])
		};
		this.setStatus("Godot verified % Scene(s) in %"
			.format(scenes.size, selectedProject));
		^this
	}

	selectSceneAt { |index|
		var scenes, scene, avatars;
		if(inspection.isNil) {
			selectedScene = sceneList.items[index];
			if(compact) {
				details.string_("Godot Project: %    |    Scene: %    |    Root node: awaiting inspection"
					.format(selectedProject, selectedScene));
			};
			^this
		};
		scenes = inspection[\scenes] ?? { #[] };
		if(index.inclusivelyBetween(0, scenes.size - 1).not) { ^this };
		scene = scenes[index];
		selectedScene = scene[\path];
		Bmc.session.adopt(selectedProject, selectedScene, inspection);
		avatars = scene[\avatarCandidates] ?? { #[] };
		this.refreshAvatarList;
		details.string_(if(compact) {
			"Godot Project: %    |    Scene: %    |    Root node: %"
			.format(inspection[\projectName], scene[\path], scene[\rootName])
		} {
			"Godot project: %\nScene: %\nRoot node: %\nLoadable: %\nAvatars: %"
			.format(inspection[\projectName], scene[\path], scene[\rootName], scene[\loadable], avatars.size)
		});
		^this
	}

	build {
		{
			var controlRows;
			var reloadButton = Button().states_([["Reload"]]);
			var selectAssetFolderButton = Button().states_([["Select Asset Folder"]]);
			var startPipelineButton = Button().states_([
				["Start BuMoChi pipeline"], ["Stop BuMoChi pipeline"]
			]).value_(Bmc.pipelineRunning.asInteger);
			var resetPipelineButton = Button().states_([["Reset ports & restart"]]);
			var openXRAnimatorButton = Button().states_([["Open XR-Animator"]]);
			window = hostWindow ?? { Window("BuMoChi Asset Editor", Rect(120, 80, 1000, 720)) };
			assetPathField = TextField().string_(Bmc.dataFolder).setProperty(\readOnly, true);
			selectAssetFolderButton.action_({ this.selectAssetFolder });
			startPipelineButton.action_({ |button|
				try {
					if(Bmc.pipelineRunning) { this.stopPipeline } { this.startPipeline }
				} { |error| this.showError(error) };
				button.value_(Bmc.pipelineRunning.asInteger)
			});
			resetPipelineButton.action_({ |button|
				button.enabled_(false);
				if(pipelineWaiter.notNil) { pipelineWaiter.stop; pipelineWaiter = nil };
				this.setStatus("Closing pipeline helpers and restarting...");
				Bmc.restartPipeline({ |exitCode|
					button.enabled_(true);
					if(exitCode == 0) { this.startPipeline } {
						this.setStatus(Bmc.pipelineError ?? { "Pipeline cleanup is already running." })
					}
				})
			});
			openXRAnimatorButton.action_({
				try {
					this.setStatus("Opening XR-Animator...");
					Bmc.openXRAnimator({ |exitCode|
						{
							this.setStatus(if(exitCode == 0) {
								"XR-Animator launch requested. Select the camera and enable VMC output in XR-Animator."
							} {
								"XR-Animator could not open. See the Post window for details."
							})
						}.defer
					})
				} { |error| this.showError(error) }
			});
			projectList = ListView().minWidth_(210);
			sceneList = ListView().minWidth_(280);
			avatarList = ListView().minWidth_(260);
			avatarNameField = TextField();
			confirmAvatarButton = Button().states_([["Confirm target name"]]);
			playSceneButton = Button().states_([
				["Open Scene"], ["Close Scene"]
			]);
			runningBox = CheckBox().string_("Godot Scene running").enabled_(false);
			listeningBox = CheckBox().string_("VMC listening").enabled_(false);
			cameraDataBox = CheckBox().string_("Camera data on").enabled_(false);
			details = if(compact) {
				TextField().setProperty(\readOnly, true).fixedHeight_(24)
			} { TextView().editable_(false).minHeight_(55).maxHeight_(75) };
			statusText = TextView().editable_(false).minHeight_(32).maxHeight_(48);
			clipList = ListView().minWidth_(220);
			presetList = ListView().minWidth_(220);
			bodyPartsList = ListView().minWidth_(220).selectionMode_(\multi);
			bodyPartsList.items_(Bmc.boneNames.collect(_.asString));
			selectAllBodiesButton = Button().states_([["Select all"]]);
			unselectAllBodiesButton = Button().states_([["Unselect all"]]);
			addPresetButton = Button().states_([["Add to Scene"]]);
			playPresetButton = Button().states_([["Play"]]);
			stopPresetButton = Button().states_([["Stop"]]);
			animateCameraButton = Button().states_([
				["Animate from Camera"], ["Stop Camera Animation"]
			]).value_(Bmc.cameraAnimationActive.asInteger);
			recordClipButton = Button().states_([
				["Record animation clip"], ["Stop recording"]
			]);
			newClipNameField = TextField();
			frameCountBox = NumberBox().decimals_(0).clipLo_(0)
				.enabled_(false).value_(0).fixedWidth_(85);
			projectList.action_({ |view|
				var names = Bmc.projects;
				if(view.value.inclusivelyBetween(0, names.size - 1)) {
					this.selectProject(names[view.value])
				}
			});
			sceneList.action_({ |view| this.selectSceneAt(view.value) });
			clipList.action_({ |view| this.selectClipAt(view.value) });
			presetList.action_({ |view| this.selectPresetAt(view.value) });
			avatarList.action_({ |view| this.selectAvatarAt(view.value) });
			confirmAvatarButton.action_({
				try { this.confirmAvatarName } { |error|
					this.showError(error)
				}
			});
			playSceneButton.action_({ |button|
				try {
					if(button.value == 1) { this.playSelectedScene } { this.stopSelectedScene }
				} { |error|
					button.value_(runningBox.value.asInteger);
					this.showError(error)
				}
			});
			addPresetButton.action_({
				try { this.addSelectedPresetToScene } { |error|
					this.showError(error)
				}
			});
			playPresetButton.action_({
				try { this.playAssignedPreset } { |error|
					this.showError(error)
				}
			});
			stopPresetButton.action_({ this.stopAssignedPreset });
			selectAllBodiesButton.action_({
				bodyPartsList.selection_((0 .. (Bmc.boneNames.size - 1)))
			});
			unselectAllBodiesButton.action_({ bodyPartsList.selection_(#[]) });
			animateCameraButton.action_({ |button|
				try { this.toggleCameraAnimation(button.value == 1) } { |error|
					button.value_(Bmc.cameraAnimationActive.asInteger);
					this.showError(error)
				}
			});
			recordClipButton.action_({ |button|
				try { this.toggleClipRecording(button.value == 1) } { |error|
					button.value_(Bmc.isRecording.asInteger);
					this.showError(error)
				}
			});
			reloadButton.action_({
				try { this.reloadAssets } { |error| this.showError(error) }
			});
			if(compact) {
				startPipelineButton.states_([["Start pipeline"], ["Stop pipeline"]]);
				resetPipelineButton.states_([["Reset & restart"]]);
				openXRAnimatorButton.states_([["XR-Animator"]]);
				listeningBox.string_("VMC listening");
				cameraDataBox.string_("Camera data");
				runningBox.string_("Scene running");
				animateCameraButton.states_([["Animate camera"], ["Stop camera"]]);
				controlRows = HLayout(startPipelineButton, resetPipelineButton, openXRAnimatorButton,
					listeningBox, cameraDataBox, runningBox, playSceneButton, animateCameraButton).spacing_(4);
			} {
				controlRows = VLayout(
					HLayout(startPipelineButton, resetPipelineButton, openXRAnimatorButton),
					HLayout(listeningBox, cameraDataBox, runningBox, playSceneButton, animateCameraButton));
			};
			projectView = View(window).maxHeight_(if(compact) { 270 } { 420 });
			projectView.layout = VLayout(
				controlRows,
				HLayout(assetPathField, reloadButton, selectAssetFolderButton),
				statusText,
				HLayout(
					VLayout(StaticText().string_("Godot projects"), projectList),
					VLayout(StaticText().string_("Godot Scenes"), sceneList),
					VLayout(
						StaticText().string_("Scene targets / detected avatars"),
						avatarList,
						StaticText().string_("Target name"),
						avatarNameField,
						confirmAvatarButton
					)
				), details
			);
			if(compact) {
				projectView.layout.margins_(0).spacing_(4);
			} {
				projectView.layout.add(HLayout(addPresetButton, playPresetButton, stopPresetButton));
			};
			clipPresetView = View(window);
			clipPresetView.layout = VLayout(
				HLayout(
					StaticText().string_("Animation clip name"),
					newClipNameField,
					recordClipButton,
					frameCountBox,
					StaticText().string_("frames")
				),
				HLayout(
					VLayout(StaticText().string_("Animation clips"), clipList),
					VLayout(StaticText().string_("Presets"), presetList),
					VLayout(
						StaticText().string_("Body parts controlled"),
						HLayout(selectAllBodiesButton, unselectAllBodiesButton),
						bodyPartsList
					)
				)
			);
			if(compact) {
				clipPresetView.visible_(false);
				addPresetButton.visible_(false); playPresetButton.visible_(false); stopPresetButton.visible_(false);
			} { window.layout = VLayout(projectView, clipPresetView) };
			statusUpdater = Routine({
				loop {
					startPipelineButton.value_(Bmc.pipelineRunning.asInteger);
					cameraDataBox.value_(Bmc.animationDataInputActive.asInteger);
					animateCameraButton.value_(Bmc.cameraAnimationActive.asInteger);
					recordClipButton.value_(Bmc.isRecording.asInteger);
					this.updateFrameCount;
					if(statusTick == 0) { this.updateRuntimeStatus };
					statusTick = (statusTick + 1) % 4;
					0.25.wait
				}
			}).play(AppClock);
			window.onClose_(window.onClose.addFunc({
				statusUpdater.stop;
				Bmc.session.removeDependant(this);
				if(pipelineWaiter.notNil) { pipelineWaiter.stop }
			}));
			this.refreshProjects;
			Bmc.session.addDependant(this);
			this.refreshClips;
			readyAction.value(this);
			if(hostWindow.isNil) { window.front }
		}.defer;
		^this
	}

	update { |session, what|
		if(window.isNil or: { window.isClosed }) { ^this };
		if(what == \project and: { selectedProject != session.project }) {
			projectList.value_(Bmc.projects.indexOfEqual(session.project) ?? { 0 });
			this.selectProject(session.project);
		};
		if(what == \selection and: { session.inspection.notNil }) {
			selectedProject = session.project;
			projectList.value_(Bmc.projects.indexOfEqual(selectedProject) ?? { 0 });
			inspection = session.inspection;
			sceneList.items_(inspection[\scenes].collect { |item| item[\path] });
			sceneList.value_(sceneList.items.indexOfEqual(session.scene) ?? { 0 });
			this.selectSceneAt(sceneList.value);
		};
		if(what == \target) {
			var index = this.currentAvatars.detectIndex { |item| this.targetNameFor(item) == session.selectedTarget };
			if(index.notNil) { avatarList.value_(index); avatarNameField.string_(session.selectedTarget.asString) };
		};
	}

	close {
		if(statusUpdater.notNil) { statusUpdater.stop };
		this.stopAssignedPreset;
		if(window.notNil) { window.close };
		^this
	}
}
