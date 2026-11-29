// Bunraku-Mocap-Copy: fixed-frame bone selection and merging.
//
// Bmc(target, source, bones) returns a copy of target in which the selected
// 7-value transforms have been replaced by values from source. Both arguments
// may be raw /bunraku/vmc/frame messages or OscRecorder timed frame entries of the
// form [recordingTime, message]. The input objects are never modified.

Bmc {
	classvar <boneNames;
	classvar <dispatcher, <recorder, <players, <library, <avatars, <wires, <modifiers;
	classvar <soundFileLoader, <takeSonifier, <presetLibrary, <clipEditorWindow, <assetEditorWindow;
	classvar <defaultAvatar, recordingName, recordingFormat, recordingPath, recorderPublisher;
	classvar <defaultXrAnimatorOutputPort, <defaultInputPort, <defaultDecoderPort;
	classvar <defaultAvatarID, <defaultAvatarName, <defaultAvatarVmcPort;
	classvar <scenes, <currentScene;
	classvar <decoderPort, <forwardDecoder;
	classvar <compositor;
	classvar <cameraSource, <cameraTarget, <cameraAnimationActive = true;
	classvar <pipelineProcessID, <pipelineError, <pipelineStopping = false;
	classvar <sceneCompositorWindow;

	*initClass {
		boneNames = #[
			\Hips, \Spine, \Chest, \Neck, \Head,
			\LeftShoulder, \LeftUpperArm, \LeftLowerArm, \LeftHand,
			\RightShoulder, \RightUpperArm, \RightLowerArm, \RightHand,
			\LeftUpperLeg, \LeftLowerLeg, \LeftFoot, \LeftToes,
			\RightUpperLeg, \RightLowerLeg, \RightFoot, \RightToes
		];
		defaultXrAnimatorOutputPort = 39537;
		defaultInputPort = 57130;
		defaultDecoderPort = 39538;
		defaultAvatarID = \Ishidomaru;
		defaultAvatarName = "Ishidomaru";
		defaultAvatarVmcPort = 39539;
		this.initializeEnvironment;
		// Register this during language startup, before the first server boot.
		StartUp.add({
			ServerBoot.add({ |server| this.loadSoundFiles(server) });
		});
		StartUp.add({ this.start(defaultInputPort) });
		// Recompilation and application quit run ShutDown before SuperCollider
		// disconnects its network resources. Release Bmc's OSC responder and
		// compositor here so the custom UDP receive port is not left active while
		// the language closes its sockets.
		ShutDown.add({ this.stopPipeline; this.stop });
	}

	*initializeEnvironment {
		library = BmcClipLibrary.new;
		presetLibrary = BmcClipPresetLibrary.new;
		dispatcher = BmcDispatcher.new(defaultInputPort);
		recorder = BmcClipRecorder.new;
		avatars = IdentityDictionary.new;
		wires = List.new;
		modifiers = IdentityDictionary.new;
		decoderPort = defaultDecoderPort;
		forwardDecoder = true;
		defaultAvatar = BmcAvatar(defaultAvatarID, defaultAvatarName);
		defaultAvatar.vmcPort_(defaultAvatarVmcPort);
		defaultAvatar.output_({ |message| this.sendOutput(message) });
		avatars[defaultAvatarID] = defaultAvatar;
		avatars[\default] = defaultAvatar;
		dispatcher.registerAvatar(defaultAvatar);
		players = IdentityDictionary.new;
		players[\default] = BmcClipPlayer(nil, defaultAvatar, \default);
		players[\default].addDependant(this);
		compositor = BmcCompositor({ avatars.values.asSet.asArray }, 60.0);
		scenes = IdentityDictionary.new;
		currentScene = nil;
		cameraSource = nil;
		cameraTarget = defaultAvatarID;
		// Direct avatar matching animates the default avatar at startup.
		cameraAnimationActive = true;
		dispatcher.liveFrameFilter_({ |sourceName, inputAvatar|
			this.allowCameraFrame(sourceName, inputAvatar)
		});
		takeSonifier = BmcTakeSonifier(Server.default);
	}

	// This utility class returns the merged data directly; it has no instance.
	*new { |target, source, bones|
		^this.combine(target, source, bones)
	}

	// ----- top-level system -----
	*xrAnimatorPath {
		var root = PathName(this.filenameSymbol.asString).pathOnly +/+ "../../XRAnimator/Bin";
		var relative = switch(thisProcess.platform.name,
			\osx, { "MacOS/Electron.app" },
			\windows, { "Windows/XR-Animator_electron-v35.1.2-win32-x64_SA/electron.exe" },
			\linux, { "Linux/XR-Animator_electron-v35.1.2-linux-x64_SA/electron" },
			{ Error("Unsupported XR-Animator platform").throw });
		^(root +/+ relative).standardizePath
	}

	*openXRAnimator { |action|
		var path = this.xrAnimatorPath;
		var mac = thisProcess.platform.name == \osx;
		var executable = if(mac) { path +/+ "Contents/MacOS/Electron" } { path };
		if(File.exists(executable).not) {
			Error("XR-Animator application not found: " ++ path).throw
		};
		^if(mac) { ["/usr/bin/open", path] } { [path] }.unixCmd({ |exitCode|
			if(exitCode != 0) {
				"XR-Animator exited with status %: %".format(exitCode, path).warn
			};
			action.value(exitCode)
		}, false)
	}

	*windowsPipelineCommand {
		^["python", BmcGodotInspector.applicationDirectory +/+ "start_bumochi_pipeline.py",
			"--spool-dir", BmcGodotInspector.serviceDirectory]
	}

	*pipelineStartPath {
		^BmcGodotInspector.applicationDirectory +/+ if(thisProcess.platform.name == \windows) {
			"start_bumochi_pipeline.py"
		} { "start_bumochi_pipeline.sh" }
	}

	*pipelineRunning {
		^pipelineProcessID.notNil and: { pipelineProcessID.pidRunning }
	}

	*pipelineReady { |action|
		^(if(thisProcess.platform.name == \windows) {
			this.windowsPipelineCommand
		} { ["/bin/bash", this.pipelineStartPath] } ++ ["--status",
			"--decoder-port", decoderPort.asString]).unixCmd({ |exitCode|
			{ action.value(exitCode == 0) }.defer
		}, false)
	}

	// Check the bridges as well as the service before starting animation.
	*ensurePipeline { |action|
		Routine {
			var ready = false, checked = false, error, deadline = Main.elapsedTime + 15;
			try {
				this.pipelineReady({ |value| ready = value; checked = true });
				while { checked.not and: { Main.elapsedTime < deadline } } { 0.1.wait };
				if(ready.not) {
					this.startPipeline;
					while { ready.not and: { Main.elapsedTime < deadline } } {
						checked = false;
						this.pipelineReady({ |value| ready = value; checked = true });
						while { checked.not and: { Main.elapsedTime < deadline } } { 0.1.wait };
						if(ready.not) { 0.25.wait };
					};
				};
				if(ready.not) { error = pipelineError ?? { "BuMoChi pipeline did not become ready; check encoder and decoder logs." } };
			} { |exception| error = exception.errorString };
			action.value(error);
		}.play(AppClock);
		^this
	}

	*startPipeline {
		var command;
		if(pipelineStopping) { Error("Pipeline cleanup is still running").throw };
		this.start(dispatcher.port);
		if(this.pipelineRunning) { ^this };
		if(File.exists(this.pipelineStartPath).not) {
			Error("BuMoChi pipeline launcher not found: " ++ this.pipelineStartPath).throw
		};
		pipelineError = nil;
		// Array arguments preserve paths containing spaces without shell interpolation.
		command = if(thisProcess.platform.name == \windows) {
			this.windowsPipelineCommand
		} { ["/bin/bash", this.pipelineStartPath] } ++ [
			"--parent-pid", thisProcess.pid.asString,
			"--bmc-port", dispatcher.port.asString,
			"--decoder-port", decoderPort.asString];
		pipelineProcessID = command.unixCmd({ |exitCode, pid|
			if(pipelineProcessID == pid) {
				pipelineProcessID = nil;
				if(exitCode != 0) {
					pipelineError = "BuMoChi pipeline exited with status %. See the post window for details."
						.format(exitCode);
					pipelineError.warn
				}
			}
		}, true);
		^this
	}

	*stopPipeline { |action|
		var command;
		if(pipelineStopping) { action.value(1); ^this };
		pipelineStopping = true;
		this.stop;
		// Scan only this installation's known helpers, including orphans from
		// an earlier language session. Never kill arbitrary port owners.
		command = if(thisProcess.platform.name == \windows) {
			this.windowsPipelineCommand ++ ["--stop"]
		} {
			["python3", BmcGodotInspector.applicationDirectory +/+ "bmc_pipeline_lifecycle.py", "--reset"]
		};
		command.unixCmd({ |exitCode|
			{
				pipelineStopping = false;
				if(exitCode == 0) {
					pipelineProcessID = nil;
					pipelineError = nil
				} {
					pipelineError = "Pipeline cleanup failed. See the post window.";
					pipelineError.warn
				};
				action.value(exitCode)
			}.defer
		}, true);
		^this
	}

	*restartPipeline { |action|
		this.stopPipeline({ |exitCode|
			if(exitCode == 0) {
				try { this.startPipeline; action.value(0) } { |error|
					pipelineError = error.errorString;
					error.reportError;
					action.value(1)
				}
			} { action.value(exitCode) }
		});
		^this
	}

	*start { |port = 57130|
		CmdPeriod.add(this);
		dispatcher.start(port);
		compositor.start;
		^this
	}

	*stop {
		CmdPeriod.remove(this);
		players.values.do { |clipPlayer| clipPlayer.stop };
		compositor.stop;
		if(takeSonifier.notNil and: {
			takeSonifier.isPending or: { takeSonifier.isPlaying }
		}) {
			takeSonifier.cancel
		};
		if(recorder.isRecording) { this.cancelRecording };
		dispatcher.stop;
		^this
	}

	*loadSoundFiles { |server, directory|
		if(soundFileLoader.notNil) { soundFileLoader.stopPlayback };
		soundFileLoader = BmcSoundFileLoader.new(
			server ?? { Server.default },
			directory,
			Library.global
		);
		^soundFileLoader.load
	}

	*playAudioBuffer { |name|
		if(soundFileLoader.isNil) {
			"Bmc: sound-file loader has not run yet".warn;
			^nil
		};
		^soundFileLoader.playBuffer(name)
	}

	*stopAudioBufferPlayback {
		if(soundFileLoader.notNil) { soundFileLoader.stopPlayback };
		^this
	}

	*audioBufferEntries {
		var buffers = Library.global.at(\buffers);
		if(buffers.isNil) { ^#[] };
		^buffers.keys.asArray.sort.collect { |name|
			var buffer = buffers[name];
			[
				name,
				if(buffer.respondsTo(\duration)) {
					buffer.duration.round(0.001)
				} {
					nil
				},
				if(buffer.respondsTo(\path)) {
					buffer.path ?? { "(path unavailable)" }
				} {
					"(path unavailable)"
				}
			]
		}
	}

	*listAudioBuffers {
		var entries = this.audioBufferEntries;
		if(entries.isEmpty) {
			"Bmc: no audio buffers loaded".postln;
		} {
			entries.do { |entry|
				"% — % — %".format(
					entry[0],
					if(entry[1].isNil) { "duration unavailable" } { "% s".format(entry[1]) },
					entry[2]
				).postln
			};
		};
		^entries
	}

	*showAudioBuffers {
		var entries = this.audioBufferEntries;
		{
			var window = Window("Bmc Audio Buffers", Rect(200, 200, 800, 320));
			var view = ListView();
			var playButton = Button().states_([["Play selected"]]);
			var stopButton = Button().states_([["Stop playback"]]);
			var playSelected;
			view.items = if(entries.isEmpty) {
				["No audio buffers loaded"]
			} {
				entries.collect { |entry|
					"% — % — %".format(
						entry[0],
						if(entry[1].isNil) { "duration unavailable" } { "% s".format(entry[1]) },
						entry[2]
					)
				}
			};
			// ListView visually highlights its first row before its internal value
			// necessarily reflects that selection. Initialize it explicitly.
			if(entries.notEmpty) { view.value = 0 };
			playSelected = {
				if(entries.notEmpty and: { view.value.inclusivelyBetween(0, entries.size - 1) }) {
					this.playAudioBuffer(entries[view.value][0]);
				};
			};
			view.enterKeyAction = playSelected;
			playButton.action = playSelected;
			stopButton.action = { this.stopAudioBufferPlayback };
			window.layout = VLayout(HLayout(playButton, stopButton), view);
			window.front;
		}.defer;
		^entries
	}

	// Cmd-. stops performance processes. Stop clip players explicitly so their
	// last caches cannot mask live camera motion. BmcCompositor independently
	// recreates its infrastructure Routine and preserves camera routing.
	*cmdPeriod {
		players.values.do { |clipPlayer| clipPlayer.stop };
		^this
	}

	*update { |changer, what|
		if(changer.isKindOf(BmcClipPlayer) and: { what == \end }) {
			this.changed(
				\clipPlaybackStopped,
				changer.clip.name,
				changer.name,
				changer.clip
			);
		};
	}

	*status {
		var result = dispatcher.status.copy.putAll((
			recording: recorder.isRecording,
			playing: players.values.any { |clipPlayer| clipPlayer.isPlaying },
			playerCount: players.size,
			playingPlayers: players.keys.select { |name| players[name].isPlaying },
			compositor: compositor.status,
			currentClip: library.currentName,
			clipCount: library.size,
			wireCount: wires.size,
			modifierCount: modifiers.size
		));
		result.postln;
		^result
	}
	*animationDataInputActive { |timeout = 0.5| ^dispatcher.inputActive(timeout) }

	*compositorRate { |value|
		if(value.isNil) { ^compositor.rate };
		compositor.rate_(value);
		^this
	}
	*compositorRate_ { |value| compositor.rate_(value); ^value }
	*startCompositor { compositor.start; ^this }
	*stopCompositor { compositor.stop; ^this }

	*help {
		var configuredAvatars = avatars.values.asSet.select { |avatar|
			avatar.vmcPort.notNil
		}.asArray.sort { |left, right|
			left.avatarName.asString < right.avatarName.asString
		};
		var avatarRoutes = if(configuredAvatars.isEmpty) {
			"  (none)"
		} {
			configuredAvatars.collect { |avatar|
				"  %: %".format(avatar.avatarName, avatar.vmcPort)
			}.join("\n")
		};
		var inputPort = dispatcher.port;
		var text = [
			"XR-Animator output port: %".format(defaultXrAnimatorOutputPort),
			"BunrakuOSCEncoder output port: %".format(inputPort),
			"SuperCollider VMC/OSC input port: %".format(inputPort),
			"SuperCollider VMC/OSC output port: %".format(decoderPort),
			"BunrakuOSCDecoder input port: %".format(decoderPort),
			"BunrakuOSCDecoder output ports:",
			avatarRoutes
		].join("\n");
		"-----------------------------".postln;
		text.postln;
		"-----------------------------".postln;
		^text
	}

	*showDispatcherStatus { |updateInterval = 0.25|
		updateInterval = updateInterval.asFloat.max(0.05);
		{
			var window = Window("Bmc OSC/VMC Input", Rect(0, 0, 300, 100));
			var listening = StaticText().string_(
				"Listening for '/bunraku/vmc/frame' on port: %".format(dispatcher.port)
			);
			var text = TextView().editable_(false);
			var updater;
			window.layout = VLayout(listening, text);
			updater = Routine({
				loop {
					text.string_(dispatcher.status.asCompileString);
					updateInterval.wait;
				}
			}).play(AppClock);
			window.onClose_({ updater.stop });
			window.front;
		}.defer;
		^this
	}

	*reset {
		this.stop;
		this.initializeEnvironment;
		this.start(defaultInputPort);
		^this
	}

	// ----- avatars and outputs -----
	*avatar { |name|
		if(name.isNil) { ^defaultAvatar };
		^avatars[name.asSymbol]
	}
	*addAvatar { |name, displayName|
		var object = BmcAvatar(name, displayName);
		object.output_({ |message| this.sendOutput(message) });
		avatars[name.asSymbol] = object;
		dispatcher.registerAvatar(object);
		^object
	}

	*selectAvatar { |name|
		defaultAvatar = this.avatar(name);
		if(defaultAvatar.isNil) { Error("Unknown Bmc avatar: %".format(name)).throw };
		this.player.output_(defaultAvatar);
		^defaultAvatar
	}

	*output { |destination|
		defaultAvatar.output_(destination);
		this.player.output_(defaultAvatar);
		^destination
	}

	*decoderPort_ { |port| decoderPort = this.validPort(port); ^decoderPort }
	*forwardDecoder_ { |flag = true| forwardDecoder = flag == true; ^forwardDecoder }

	// ----- live motion-source routing -----
	*motionSourceRoutes { ^dispatcher.sourceRoutes.copy }
	*routeMotionSource { |sourceName, avatarName|
		var target = this.avatar(avatarName);
		if(target.isNil) { Error("Unknown Bmc avatar: %".format(avatarName)).throw };
		avatars.values.asSet.do { |avatar| avatar.removeSourcesFor(sourceName) };
		dispatcher.routeSource(sourceName, target);
		^target
	}
	*removeMotionSourceRoute { |sourceName|
		avatars.values.asSet.do { |avatar| avatar.removeSourcesFor(sourceName) };
		^dispatcher.removeSourceRoute(sourceName)
	}
	*allowCameraFrame { |sourceName, inputAvatar|
		// Discover the camera even while stopped, without enabling animation.
		if(cameraSource.isNil and: { inputAvatar.asSymbol == defaultAvatarID }) {
			cameraSource = sourceName.asSymbol
		};
		if(sourceName.asSymbol == cameraSource) { ^cameraAnimationActive };
		^true
	}
	*cameraSource_ { |sourceName|
		if(sourceName.isNil) { Error("Bmc camera source cannot be nil").throw };
		if(cameraSource.notNil and: { cameraSource.asSymbol != sourceName.asSymbol }) {
			this.removeMotionSourceRoute(cameraSource)
		};
		cameraSource = sourceName.asSymbol;
		dispatcher.allowSource(cameraSource);
		this.routeMotionSource(cameraSource, cameraTarget);
		cameraAnimationActive = true;
		^cameraSource
	}
	*cameraTarget_ { |avatarName|
		var target = this.avatar(avatarName);
		if(target.isNil) { Error("Unknown Bmc camera target avatar: %".format(avatarName)).throw };
		cameraTarget = target.avatarID;
		cameraSource = cameraSource ?? { dispatcher.lastSourceFor(defaultAvatarID) };
		if(cameraSource.isNil) {
			// Before the first post-recompile frame, the encoder's host-derived
			// source name is unknown. The default avatar needs no explicit route:
			// direct avatar matching receives it and enables later discovery.
			if(cameraTarget == defaultAvatarID) {
				cameraAnimationActive = true;
				"Bmc: waiting for the first camera frame for %".format(defaultAvatarID).postln;
				^cameraTarget
			};
			Error("Bmc has not yet received a camera source for %. Set Bmc.cameraSource_ first."
				.format(defaultAvatarID)).throw
		};
		dispatcher.allowSource(cameraSource);
		this.routeMotionSource(cameraSource, cameraTarget);
		cameraAnimationActive = true;
		^cameraTarget
	}
	*stopCameraAnimation {
		cameraSource = cameraSource ?? { dispatcher.lastSourceFor(defaultAvatarID) };
		if(cameraSource.notNil) {
			dispatcher.ignoreSource(cameraSource);
			avatars.values.asSet.do { |avatar| avatar.removeSourcesFor(cameraSource) }
		};
		cameraAnimationActive = false;
		^this
	}

	*sendOutput { |message|
		if(forwardDecoder) { NetAddr("127.0.0.1", decoderPort).sendMsg(*message) };
		^message
	}

	*sendCalibrationFrame { |port|
		var frame = this.calibrationFrame;
		port = this.validPort(port ?? { decoderPort });
		NetAddr("127.0.0.1", port).sendMsg(*frame.asOSCMessage);
		^frame
	}

	*testBunrakuOSCDecoder { |inputPort = 39538, avatarPort, frameRate = 60, duration = 60.0, pose = \rest|
		^BunrakuOSCDecoderTest(inputPort, avatarPort, frameRate, duration, pose)
	}

	*calibrationFrame {
		var pose = BmcPose.neutral;
		var rotation = [0.0, 0.0, 0.0, 1.0];
		var positions = IdentityDictionary[
			\Hips -> [0.00, 1.00, 0.00],
			\Spine -> [0.00, 0.10, 0.00],
			\Chest -> [0.00, 0.14, 0.00],
			\Neck -> [0.00, 0.14, 0.00],
			\Head -> [0.00, 0.12, 0.00],
			\LeftShoulder -> [0.10, 0.08, 0.00],
			\LeftUpperArm -> [0.18, 0.00, 0.00],
			\LeftLowerArm -> [0.25, 0.00, 0.00],
			\LeftHand -> [0.20, 0.00, 0.00],
			\RightShoulder -> [-0.10, 0.08, 0.00],
			\RightUpperArm -> [-0.18, 0.00, 0.00],
			\RightLowerArm -> [-0.25, 0.00, 0.00],
			\RightHand -> [-0.20, 0.00, 0.00],
			\LeftUpperLeg -> [0.08, -0.40, 0.00],
			\LeftLowerLeg -> [0.00, -0.40, 0.00],
			\LeftFoot -> [0.00, -0.10, 0.05],
			\LeftToes -> [0.00, 0.00, 0.10],
			\RightUpperLeg -> [-0.08, -0.40, 0.00],
			\RightLowerLeg -> [0.00, -0.40, 0.00],
			\RightFoot -> [0.00, -0.10, 0.05],
			\RightToes -> [0.00, 0.00, 0.10]
		];
		if(defaultAvatar.isNil) { Error("Bmc has no selected avatar").throw };
		if(defaultAvatar.vmcPort.isNil) {
			Error("Bmc selected avatar has no VMC destination port").throw
		};
		positions.keysValuesDo { |name, position|
			pose.put(name, position ++ rotation);
		};
		^BmcFrame(
			defaultAvatar.avatarName,
			"bmc-calibration",
			0,
			SystemClock.seconds,
			pose
		).withTargetPort(defaultAvatar.vmcPort)
	}

	*validPort { |port|
		port = port.asInteger;
		if((port < 1) or: { port > 65535 }) {
			Error("Invalid Bmc output port: %".format(port)).throw
		};
		^port
	}

	// ----- recording -----
	*record { |name, avatar, source, capturePoint = \rawFrame, metadata, path|
		^this.startRecording(name, avatar, source, capturePoint, metadata, \scd, path)
	}

	*recordScd { |name, avatar, source, capturePoint = \rawFrame, metadata, path|
		^this.startRecording(name, avatar, source, capturePoint, metadata, \scd, path)
	}

	*recordBmc { |name, avatar, source, capturePoint = \rawFrame, metadata, path|
		^this.startRecording(name, avatar, source, capturePoint, metadata, \bmc, path)
	}

	*startRecording { |name, avatar, source, capturePoint, metadata, format, path|
		if(recorder.isRecording) { Error("Bmc is already recording").throw };
		recordingName = name;
		recordingFormat = format;
		recordingPath = path;
		recorder.record(avatar, source, capturePoint, metadata);
		recorderPublisher = if(capturePoint == \completedFrame) { defaultAvatar } { dispatcher };
		recorderPublisher.addDependant(recorder);
		^recorder
	}

	*stopRecording {
		var clip;
		if(recorder.isRecording.not) {
			"Bmc is not recording.".postln;
			^nil
		};
		recorderPublisher.removeDependant(recorder);
		recorderPublisher = nil;
		clip = recorder.stop;
		library.add(recordingName, clip);
		if(recordingFormat == \bmc) {
			library.save(recordingName, recordingPath)
		} {
			library.saveScd(recordingName, recordingPath)
		};
		this.changed(\clipRecordingStopped, recordingName, clip);
		recordingName = nil;
		recordingFormat = nil; recordingPath = nil;
		^clip
	}

	*cancelRecording {
		if(recorderPublisher.notNil) { recorderPublisher.removeDependant(recorder) };
		recorderPublisher = nil;
		recordingName = nil;
		recordingFormat = nil; recordingPath = nil;
		recorder.cancel;
		^this
	}

	*isRecording { ^recorder.isRecording }
	*recordingFrameCount { ^recorder.size }

	*sonifyTake { |clipName, sonifications, playerName = \default, record = false,
		screenCapture = false, loop = false, rate = 1.0, startFrame = 0, endFrame|
		^takeSonifier.start(
			clipName, sonifications, playerName, record, screenCapture,
			loop, rate, startFrame, endFrame
		)
	}
	*stopTake { takeSonifier.stop; ^this }
	*cancelTake { takeSonifier.cancel; ^this }
	*takeStatus { ^takeSonifier.status }
	*videoRecordingFolder { ^BmcTakeRecordingPath.recordingDirectory }
	*videoRecordingFolder_ { |path| ^BmcTakeRecordingPath.recordingDirectory_(path) }
	*chooseVideoRecordingFolder {
		{
			FileDialog({ |paths|
				if(paths.notEmpty) { this.videoRecordingFolder_(paths.first) }
			}, fileMode: 2)
		}.defer;
		^this
	}
	*dataFolder { ^BmcDataFolder.root }
	*animationClipDirectory { ^BmcDataFolder.animationClips }
	*scriptDirectory { ^BmcDataFolder.scripts }
	*animationScriptDirectory { ^BmcDataFolder.animationScripts }
	*videoDirectory { ^BmcDataFolder.videos }
	*scoreDirectory { ^BmcDataFolder.scores }
	*godotProjectDirectory { ^BmcDataFolder.godotProjects }
	*soundFileDirectory { ^BmcDataFolder.soundFiles }
	*soundScriptDirectory { ^BmcDataFolder.soundScripts }
	// Compatibility shortcuts for the former asset names.
	*sequenceDirectory { ^this.scoreDirectory }
	*projectDirectory { ^this.godotProjectDirectory }
	*projects { ^BmcGodotProjectLibrary.projectNames }
	*projectInfo { |name| ^BmcGodotProjectLibrary.projectInfo(name) }
	*projectScenes { |name| ^BmcGodotProjectLibrary.scenePaths(name) }
	*inspectProject { |name, action| ^BmcGodotInspector.inspect(name, action) }
	*inspectProjectData { |name, action| ^BmcGodotInspector.inspectData(name, action) }
	*playGodotScene { |project, scenePath, ports, action|
		^BmcGodotInspector.launchScene(project, scenePath, ports, action)
	}
	*godotSceneStatus { |project, scenePath, ports, action|
		^BmcGodotInspector.runtimeStatus(project, scenePath, ports, action)
	}
	*stopGodotScene { |project, scenePath, action|
		^BmcGodotInspector.stopScene(project, scenePath, action)
	}
	*godotServiceReady { ^BmcGodotInspector.serviceReady }
	*godotServiceStartPath { ^BmcGodotInspector.serviceStartPath }
	*godotExecutable { ^BmcGodotInspector.godotExecutable }
	*godotExecutable_ { |path| ^BmcGodotInspector.godotExecutable_(path) }
	*setDataFolder { |path|
		if(path.notNil) {
			BmcDataFolder.root_(path);
			BmcClipLibrary.defaultDirectory_(BmcDataFolder.animationClips);
			BmcTakeRecordingPath.recordingDirectory_(BmcDataFolder.videos);
			library.refreshSaved;
			"Bmc data will be stored in: %".format(BmcDataFolder.root).postln;
			^BmcDataFolder.root
		};
		{
			FileDialog({ |paths|
				if(paths.notEmpty) { this.setDataFolder(paths.first) }
			}, fileMode: 2)
		}.defer;
		^this
	}

	// ----- clip library -----
	*clips { ^library.clips }
	*clip { |name| ^library.at(name) }
	*selectClip { |name| ^library.select(name) }
	*currentClip { ^library.current }
	*listClips { ^library.list }
	*savedClips { ^library.savedNames }
	*listSavedClips {
		var names = this.savedClips;
		if(names.isEmpty) {
			"Bmc: no clips saved on disk".postln;
		} {
			names.do(_.postln);
		};
		^names
	}
	*clipDirectory { ^BmcClipLibrary.defaultDirectory }
	*clipDirectory_ { |path|
		BmcClipLibrary.defaultDirectory_(path);
		library.refreshSaved;
		^this.clipDirectory
	}
	*postClipDirectory { ^this.clipDirectory.postln }
	*refreshSavedClips { ^library.refreshSaved }
	*showClips { ^library.show }
	*codingWindow { |directory| ^CodingWindow(directory ?? { this.scriptDirectory }) }

	*scriptBrowser { |directory| ^ScriptBrowser(directory ?? { this.scriptDirectory }) }

	*clipEditor { |name|
		if(name.notNil) { library.select(name) };
		clipEditorWindow = BmcClipEditor(library, presetLibrary, name ?? { library.currentName });
		^clipEditorWindow
	}

	*assetEditor {
		if(assetEditorWindow.notNil) { assetEditorWindow.close };
		assetEditorWindow = BmcAssetEditor.new;
		^assetEditorWindow
	}
	*sceneCompositor {
		if(sceneCompositorWindow.notNil) { sceneCompositorWindow.close };
		sceneCompositorWindow = BmcSceneCompositor.new;
		^sceneCompositorWindow
	}
	*assetEditorTargets {
		if(assetEditorWindow.isNil) { ^#[] };
		^assetEditorWindow.targetNames
	}
	// Compatibility entry points for scripts written before the GUI rename.
	*assetManager { ^this.assetEditor }
	*assetManagerTargets { ^this.assetEditorTargets }
	*clipPresets { |clipName| ^presetLibrary.names(clipName ?? { library.currentName }) }
	*clipPreset { |clipName, presetName| ^presetLibrary.at(clipName, presetName) }
	*playPreset { |clipName, presetName| ^this.playPresetObject(presetLibrary.at(clipName, presetName)) }
	*playPresetObject { |preset|
		var targets, playersForPreset, rule;
		if(preset.isNil) { Error("Unknown Bmc clip preset").throw };
		preset.validateFor(library.at(preset.sourceClip));
		targets = if(preset.targets.isEmpty) { [defaultAvatar.avatarID] } { preset.targets };
		rule = if(preset.bones == \all) { \overwrite } { preset.bones };
		playersForPreset = targets.collect { |target, index|
			var playerName = if(index == 0) { \clipEditor } {
				("clipEditor_" ++ index).asSymbol
			};
			this.play(preset.sourceClip, preset.looping, preset.speed,
				preset.startFrame, preset.endFrame, playerName, target, rule)
		};
		^playersForPreset.first
	}
	*removeClip { |name| ^library.remove(name) }
	*renameClip { |oldName, newName| ^library.rename(oldName, newName) }
	*loadClip { |path, name| ^library.load(path, name) }
	*load { |path, name| ^this.loadClip(path, name) }
	*loadClipScd { |path, name| ^library.loadScd(path, name) }
	*saveClip { |name, path| ^library.save(name, path) }
	*save { |name, path| ^this.saveClip(name, path) }
	*saveClipScd { |name, path| ^library.saveScd(name, path) }
	*clipToScd { |name| ^library.exportScd(name) }
	*convertClipToScd { |name| ^this.clipToScd(name) }

	// ----- playback -----
	*player { |name = \default|
		var result = players[name.asSymbol];
		if(result.isNil) { Error("Unknown Bmc clip player: %".format(name)).throw };
		^result
	}
	*playerNames { ^players.keys.asArray.sort }
	*removePlayer { |name|
		var key = name.asSymbol;
		var result;
		if(key == \default) { Error("Bmc default player cannot be removed").throw };
		result = players.removeAt(key);
		if(result.notNil) { result.stop };
		^result
	}

	*play { |name, loop = false, rate = 1.0, startFrame = 0, endFrame,
		playerName = \default, avatarName, compositionRule = \overwrite, startTime|
		var selected = if(name.isNil) { library.current } { library.select(name) };
		var key = (playerName ?? { \default }).asSymbol;
		var clipPlayer;
		var targetAvatar = if(avatarName.isNil) { defaultAvatar } { this.avatar(avatarName) };
		if(selected.isNil) { Error("Bmc has no selected clip").throw };
		if(targetAvatar.isNil) { Error("Unknown Bmc avatar: %".format(avatarName)).throw };
		clipPlayer = players[key];
		if(clipPlayer.isNil) {
			clipPlayer = BmcClipPlayer(nil, defaultAvatar, key);
			clipPlayer.addDependant(this);
			players[key] = clipPlayer;
		};
		clipPlayer.output_(targetAvatar);
		clipPlayer.compositionRule_(compositionRule);
		clipPlayer.clip_(selected);
		clipPlayer.loop_(loop);
		clipPlayer.rate_(rate);
		clipPlayer.range_(startFrame, endFrame);
		clipPlayer.playAt(startTime ?? { SystemClock.seconds });
		^clipPlayer
	}
	*playClip { |name, loop = false, rate = 1.0, startFrame = 0, endFrame,
		playerName = \default, avatarName, compositionRule = \overwrite, startTime|
		^this.play(name, loop, rate, startFrame, endFrame,
			playerName, avatarName, compositionRule, startTime)
	}

	*pause { |playerName = \default| this.player(playerName).pause; ^this }
	*freeze { |playerName = \default| this.player(playerName).freeze; ^this }
	*resume { |playerName = \default| this.player(playerName).resume; ^this }
	*mutePlayback { |playerName = \default| this.player(playerName).mute; ^this }
	*unmutePlayback { |playerName = \default| this.player(playerName).unmute; ^this }
	*stopPlayback { |playerName = \default| this.player(playerName).stop; ^this }
	*restartPlayback { |playerName = \default| this.player(playerName).restart; ^this }
	*resetPlayback { |playerName = \default| this.player(playerName).reset; ^this }
	*seek { |seconds, playerName = \default| this.player(playerName).seek(seconds); ^this }
	*rate { |value, playerName = \default| this.player(playerName).rate_(value); ^this }
	*loop { |flag = true, playerName = \default| this.player(playerName).loop_(flag); ^this }

	// ----- playback scenes -----
	*saveScene { |name, motionSettings, avatarSettings, path, decoderSettings, project, godotScene|
		var scene = BmcScene(name, motionSettings, avatarSettings, decoderSettings,
			project, godotScene);
		scene.write(path);
		scenes[scene.name] = scene;
		currentScene = scene;
		^scene
	}

	*loadScene { |nameOrPath|
		var path = nameOrPath.asString;
		var scene;
		if(File.exists(path).not) {
			path = BmcScene.defaultDirectory +/+ (path ++ ".scd");
		};
		scene = BmcScene.read(path);
		scenes[scene.name] = scene;
		currentScene = scene;
		^scene
	}

	*applyScene { |name|
		var scene = if(name.isNil) { currentScene } { scenes[name.asSymbol] };
		if(scene.isNil) { Error("Unknown Bmc scene: %".format(name)).throw };
		if(scene.decoder.notNil) { this.decoderPort_(scene.decoder[\port]) };
		scene.avatars.keysValuesDo { |avatarName, route|
			var object = this.avatar(avatarName);
			if(object.isNil) { object = this.addAvatar(avatarName, avatarName.asString) };
			if(scene.decoder.isNil) {
				// Legacy scene: each avatar points at its dedicated decoder.
				object.vmcPort_(nil);
				object.output_(NetAddr(route[\host].asString, route[\port].asInteger));
			} {
				var vmcPort = route[\vmcPort] ?? { route[\port] };
				if(vmcPort.isNil) {
					Error("Scene avatar % requires vmcPort for routed decoding"
						.format(avatarName)).throw;
				};
				object.output_({ |message| this.sendOutput(message) });
				object.vmcPort_(vmcPort);
			};
		};
		currentScene = scene;
		^scene
	}

	*playSceneMotion { |key, sceneName|
		var scene = if(sceneName.isNil) { currentScene } { scenes[sceneName.asSymbol] };
		var settings, avatarObject, clip, clipPath;
		if(scene.isNil) { Error("No Bmc scene selected").throw };
		this.applyScene(scene.name);
		settings = scene.motionSettings(key);
		if(settings.isNil) { Error("Unknown Scene motion: %".format(key)).throw };
		avatarObject = this.avatar(settings[\avatar]);
		clip = library.at(settings[\clip]);
		if(clip.isNil) {
			clipPath = settings[\path] ?? {
				library.savedPathFor(settings[\clip])
				?? { library.defaultScdPathFor(settings[\clip]) }
			};
			clip = library.load(clipPath, settings[\clip]);
		};
		defaultAvatar = avatarObject;
		this.player.output_(avatarObject);
		this.player.clip_(clip);
		this.player.rate_(settings[\rate]);
		this.player.loop_(settings[\loop]);
		this.player.seek(settings[\in]);
		this.player.play;
		^this.player
	}

	// ----- clip composition -----
	*combineClips { |target, source, bones, result, startIndex = 0|
		var targetClip = library.at(target);
		var sourceClip = library.at(source);
		var entries, count, resultClip;
		if(targetClip.isNil) { Error("Unknown target clip: %".format(target)).throw };
		if(sourceClip.isNil) { Error("Unknown source clip: %".format(source)).throw };
		entries = targetClip.asArray;
		count = sourceClip.size.min((entries.size - startIndex).max(0));
		count.do { |index|
			entries[startIndex + index] = this.combine(
				entries[startIndex + index], sourceClip.at(index), bones
			);
		};
		resultClip = BmcAnimationClip(entries, (
			targetClip: target, sourceClip: source, bones: Bmc.normalizeBones(bones)
		));
		library.add(result, resultClip);
		^resultClip
	}

	// ----- live wires -----
	*wire { |source, bones, target = \default, sourceAvatar, priority = 0|
		var targetObject = this.avatar(target);
		var object;
		if(targetObject.isNil) { targetObject = this.addAvatar(target) };
		object = BmcWire(source, sourceAvatar, targetObject.avatarID, bones, priority);
		targetObject.addWire(object);
		wires.add(object);
		^object
	}

	*addFrameSource { |name, source, target = \default, sourceAvatar, mode, bones|
		var targetObject = this.avatar(target);
		var object;
		if(targetObject.isNil) { targetObject = this.addAvatar(target) };
		mode = mode ?? { if(bones.isNil) { \overwrite } { \compose } };
		object = BmcFrameSource(name, source, sourceAvatar, mode, bones);
		targetObject.addWire(object);
		wires.add(object);
		^object
	}

	*unwire { |wire|
		wires.remove(wire);
		avatars.values.asSet.do { |object| object.removeWire(wire) };
		^wire
	}
	*removeFrameSource { |sourceCache| ^this.unwire(sourceCache) }
	*frameSources { ^wires.copy }

	*listWires { wires.do(_.postln); ^wires.copy }
	*clearWires {
		avatars.values.asSet.do(_.clearWires);
		wires.clear;
		^this
	}

	// ----- transformative position modifiers -----
	*addPositionModifier { |name, target = \default, position = #[0.0, 0.0, 0.0], mode = \replace|
		var key = name.asSymbol;
		var targetObject = this.avatar(target);
		var object;
		if(targetObject.isNil) { Error("Unknown Bmc avatar: %".format(target)).throw };
		this.removeModifier(key);
		object = BmcPositionModifier(key, position, mode);
		targetObject.addModifier(object);
		modifiers[key] = object;
		^object
	}

	*modifier { |name| ^modifiers[name.asSymbol] }
	*modifierNames { ^modifiers.keys.asArray.sort }
	*removeModifier { |name|
		var key = name.asSymbol;
		var object = modifiers.removeAt(key);
		if(object.notNil) {
			avatars.values.asSet.do { |avatar| avatar.removeModifier(object) };
		};
		^object
	}
	*clearModifiers {
		avatars.values.asSet.do(_.clearModifiers);
		modifiers.clear;
		^this
	}

	*combine { |target, source, bones|
		var targetIsEntry, sourceIsEntry, targetMessage, sourceMessage, result;
		targetIsEntry = this.isTimedFrameEntry(target);
		sourceIsEntry = this.isTimedFrameEntry(source);
		targetMessage = if(targetIsEntry) { target[1] } { target };
		sourceMessage = if(sourceIsEntry) { source[1] } { source };

		this.validateMessage(targetMessage, "target");
		this.validateMessage(sourceMessage, "source");
		bones = this.normalizeBones(bones);
		result = targetMessage.copy;

		bones.do { |bone|
			var targetStart = this.boneStart(bone, targetMessage);
			var sourceStart = this.boneStart(bone, sourceMessage);
			7.do { |offset|
				result[targetStart + offset] = sourceMessage[sourceStart + offset];
			};
		};

		// A scene entry retains the target's recording time. A raw target
		// produces a raw OSC message, irrespective of the source representation.
		^if(targetIsEntry) { [target[0], result] } { result }
	}

	// Replace selected bones over a sequence of frames. Source frame zero is
	// applied to target[startIndex], source frame one to target[startIndex + 1],
	// and so on. The returned sequence and its replaced frames are copies.
	*rseq { |target, source, bones, startIndex = 0|
		var result;
		if(target.isSequenceableCollection.not) {
			Error("Bmc.rseq: target must be an array of frames").throw;
		};
		if(source.isSequenceableCollection.not) {
			Error("Bmc.rseq: source must be an array of frames").throw;
		};
		if(startIndex.isKindOf(Integer).not or: { startIndex < 0 }) {
			Error("Bmc.rseq: startIndex must be a non-negative integer").throw;
		};
		if((startIndex + source.size) > target.size) {
			Error(
				"Bmc.rseq: source has % frames, but only % target frames are "
				"available from startIndex %"
				.format(source.size, target.size - startIndex, startIndex)
			).throw;
		};

		bones = this.normalizeBones(bones);
		result = target.copy;
		source.do { |sourceFrame, sourceIndex|
			var targetIndex = startIndex + sourceIndex;
			result[targetIndex] = this.combine(
				target[targetIndex], sourceFrame, bones
			);
		};
		^result
	}

	*bone { |frame, boneName|
		var message = if(this.isTimedFrameEntry(frame)) { frame[1] } { frame };
		var start;
		this.validateMessage(message, "frame");
		start = this.boneStart(boneName, message);
		^message.copyRange(start, start + 6)
	}

	*boneStart { |boneName, message|
		var normalized = boneName.asSymbol;
		var index = boneNames.indexOfEqual(normalized);
		if(index.isNil) {
			Error("Bmc: unknown bone %, expected one of %"
				.format(boneName, boneNames)).throw;
		};
		^(if(message.isNil) { 6 } { this.messageHeaderSize(message) }) + (index * 7)
	}

	*messageHeaderSize { |message|
		^if(this.messageIsRouted(message)) { 7 } { 6 }
	}

	*messageIsRouted { |message| ^[2, 4].includes(message[1].asInteger) }
	*messageAvatarIndex { |message| ^if(this.messageIsRouted(message)) { 3 } { 2 } }
	*messageSourceIndex { |message| ^if(this.messageIsRouted(message)) { 4 } { 3 } }
	*messageFrameIDIndex { |message| ^if(this.messageIsRouted(message)) { 5 } { 4 } }
	*messageTimestampIndex { |message| ^if(this.messageIsRouted(message)) { 6 } { 5 } }

	*normalizeBones { |bones|
		if(bones.isNil) { Error("Bmc: bones cannot be nil").throw };
		bones = BmcBoneSets.resolve(bones);
		if(bones.isKindOf(Symbol) or: { bones.isKindOf(String) }) {
			bones = [bones];
		};
		if(bones.isSequenceableCollection.not) {
			Error("Bmc: bones must be a bone name or an array of names").throw;
		};
		// Arrays may mix exact canonical bone names and named body regions.
		bones = bones.collect { |bone| BmcBoneSets.resolve(bone) }.flat.collect(_.asSymbol);
		bones.do { |bone| this.boneStart(bone) };
		^bones
	}

	*isTimedFrameEntry { |object|
		^object.isSequenceableCollection
		and: { object.size == 2 }
		and: { object[1].isSequenceableCollection }
		and: { object[1].notEmpty }
		and: { object[1][0].asString == "/bunraku/vmc/frame" }
	}

	*validateMessage { |message, role = "frame"|
		if(message.isSequenceableCollection.not) {
			Error("Bmc: % is not a Bunraku message array".format(role)).throw;
		};
		if(message[0].asString != "/bunraku/vmc/frame") {
			Error("Bmc: % has OSC address %, expected /bunraku/vmc/frame"
				.format(role, message[0])).throw;
		};
		if([1, 2, 3, 4].includes(message[1].asInteger).not) {
			Error("Bmc: % uses unsupported protocol version %"
				.format(role, message[1])).throw;
		};
		if(message[1].asInteger == 1 and: { message.size != 153 }) {
			Error("Bmc: % version-1 message has % elements; expected 153"
				.format(role, message.size)).throw;
		};
		if(message[1].asInteger == 2) {
			if(message.size != 154) {
				Error("Bmc: % version-2 message has % elements; expected 154"
					.format(role, message.size)).throw;
			};
			if((message[2].asInteger < 1) or: { message[2].asInteger > 65535 }) {
				Error("Bmc: % has invalid routed target port %"
					.format(role, message[2])).throw;
			};
		};
		if(message[1].asInteger == 3) {
			this.validateExtendedMessage(message, role, 153);
		};
		if(message[1].asInteger == 4) {
			if((message[2].asInteger < 1) or: { message[2].asInteger > 65535 }) {
				Error("Bmc: % has invalid routed target port %"
					.format(role, message[2])).throw;
			};
			this.validateExtendedMessage(message, role, 154);
		};
	}

	*validateExtendedMessage { |message, role, start|
		var index = start, extraCount, blendCount;
		if(message.size < (start + 2)) {
			Error("Bmc: % extended frame is truncated".format(role)).throw;
		};
		extraCount = message[index].asInteger;
		if(extraCount < 0) { Error("Bmc: % has a negative extra-bone count".format(role)).throw };
		index = index + 1 + (extraCount * 8);
		if(index >= message.size) {
			Error("Bmc: % extended bone data is truncated".format(role)).throw;
		};
		blendCount = message[index].asInteger;
		if(blendCount < 0) { Error("Bmc: % has a negative blend count".format(role)).throw };
		index = index + 1 + (blendCount * 2);
		if(index != message.size) {
			Error("Bmc: % extended payload has % elements; counts require %"
				.format(role, message.size, index)).throw;
		};
	}

	// utilities
	*trace { OSCFunc.trace(true, true); }
	*untrace { OSCFunc.trace(false, false); }
}
