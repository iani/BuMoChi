// Shared language/GUI selection. Runtime launch remains asynchronous.
BmcSession {
	classvar instance;
	var <project, <scene, <inspection, <targets, <selectedTarget, ready = false;
	var <controlPort = 57132, <lastError, <revision = 0;
	var serial = 0, runtimePID, aliases;
	*default { ^instance ?? { instance = super.new.init } }
	init { targets = IdentityDictionary.new; aliases = Dictionary.new; ^this }
	ready { ^ready and: { runtimePID.notNil } and: { runtimePID.pidRunning } and: { Bmc.godotServiceReady } }
	targetName { |nodePath, fallback|
		^aliases["%|%|%".format(project, scene, nodePath)] ?? { fallback.asSymbol }
	}
	renameTarget { |nodePath, name|
		var data = inspection;
		if(targets.includesKey(name.asSymbol) and: { targets[name.asSymbol][\nodePath] != nodePath }) {
			Error("Target name already in use").throw
		};
		aliases["%|%|%".format(project, scene, nodePath)] = name.asSymbol;
		inspection = nil;
		this.adopt(project, scene, data);
		this.selectTarget(name);
	}

	beginLoad { revision = revision + 1; ^revision }

	selectProject { |name|
		if(name.isNil) { Error("No Godot project supplied. Run BmcProject.list, then BmcProject.load with one of those names.").throw };
		name = name.asSymbol;
		if(Bmc.projects.includes(name).not) { Error("Unknown Godot project: %".format(name)).throw };
		if(project != name) {
			Bmc.players.values.do(_.stop);
			revision = revision + 1; project = name; scene = nil; inspection = nil;
			targets.clear; selectedTarget = nil; ready = false; runtimePID = nil;
			this.changed(\project);
		};
		^this
	}

	adopt { |projectName, scenePath, data|
		var report, previous = selectedTarget;
		if(project == projectName.asSymbol and: { scene == scenePath } and: { inspection === data }) { ^this };
		this.selectProject(projectName);
		if(scene != scenePath) { Bmc.players.values.do(_.stop); revision = revision + 1; ready = false; runtimePID = nil };
		scene = scenePath.asString; inspection = data;
		report = data[\scenes].detect { |item| item[\path] == scene };
		if(report.isNil) { Error("Scene missing from Godot inspection: %".format(scene)).throw };
		targets.clear;
		report[\avatarCandidates].do { |item|
			var key = this.targetName(item[\nodePath], item[\name]), avatar;
			if(targets.includesKey(key)) { Error("Duplicate avatar name: %; give targets distinct names in Godot".format(key)).throw };
			targets[key] = item.copy;
			avatar = Bmc.avatar(key) ?? { Bmc.addAvatar(key) };
			if(item[\vmcPort].asInteger > 0) { avatar.vmcPort_(item[\vmcPort]) } { avatar.vmcPort_(nil) };
		};
		selectedTarget = if(targets.includesKey(previous)) { previous } { targets.keys.asArray.sort.first };
		this.changed(\selection);
		^this
	}

	selectTarget { |name|
		if(targets.includesKey(name.asSymbol).not) { Error("Unknown scene avatar: %".format(name)).throw };
		selectedTarget = name.asSymbol; this.changed(\target); ^Bmc.avatar(selectedTarget)
	}
	avatar { |name|
		name = (name ?? { selectedTarget });
		if(name.isNil or: { targets.includesKey(name.asSymbol).not }) { Error("Select/load a scene containing this avatar first").throw };
		^Bmc.avatar(name)
	}
	status {
		^(project: project, scene: scene, ready: this.ready,
			pipelineRunning: Bmc.pipelineRunning, pipelineError: Bmc.pipelineError, godotServiceReady: Bmc.godotServiceReady,
			decoderPort: Bmc.decoderPort, controlPort: controlPort, godotPID: runtimePID, selectedTarget: selectedTarget,
			avatars: targets.keys.asArray.sort.collect { |key| (name: key, port: targets[key][\vmcPort], nodePath: targets[key][\nodePath]) },
			players: Bmc.players.values.select(_.isPlaying).collect(_.name).asArray,
			error: lastError)
	}
	markRuntime { |projectName, scenePath, data, error|
		if(project == projectName.asSymbol and: { scene == scenePath }) {
			lastError = error;
			runtimePID = if(data.notNil) { data[\pid] } { nil };
			ready = error.isNil and: { data.notNil } and: { data[\running] == true }
				and: { data[\controlReady] == true } and: { data[\listening] == true };
			this.changed(\runtime);
		};
	}
	check { |action|
		var requestedProject = project, requestedScene = scene;
		if(project.isNil or: { scene.isNil }) { Error("No Godot scene selected").throw };
		Bmc.godotSceneStatus(project, scene, this.ports, { |data, error|
			this.markRuntime(requestedProject, requestedScene, data, error); action.value(this.status, error)
		});
		^this
	}
	ports { ^targets.values.collect { |item| item[\vmcPort].asInteger }.select { |port| port > 0 }.asSet.asArray.sort }
	requireReady {
		if(this.ready.not) { Error("Godot scene is not ready; open it and wait for its callback, or call Bmc.session.check").throw };
	}
	command { |avatarName, address, arguments|
		var target = targets[avatarName.asSymbol];
		this.requireReady;
		if(target.isNil) { Error("Avatar is not in the selected scene").throw };
		NetAddr("127.0.0.1", controlPort).sendMsg(address, target[\nodePath], *arguments);
		^this
	}
	play { |clipName, avatarName, start, end, speed = 1, loop = false, bones = \all, playerName|
		var avatar = this.avatar(avatarName), clip, range, key;
		this.requireReady;
		if(avatar.vmcPort.isNil) { Error("Avatar has no VMC port").throw };
		range = BmcClip.resolveSegment(clipName, start, end);
		clip = range[0];
		key = playerName;
		if(key.isNil) {
			while { serial = serial + 1; key = ("live_" ++ serial).asSymbol; Bmc.players.includesKey(key) } { };
		};
		Bmc.startCompositor;
		^Bmc.play(clip.name, loop, speed, range[1], range[2], key, avatar.avatarID,
			if(bones.isNil or: { bones == \all }) { \overwrite } { bones })
	}
	stop { |avatarName, clipName|
		var avatar = this.avatar(avatarName);
		if(clipName.notNil) { clipName = BmcClip.resolveSegment(clipName)[0].name };
		Bmc.players.values.do { |player|
			if(player.avatar === avatar and: { clipName.isNil or: { player.clip.name == clipName.asSymbol } }) { player.stop };
		};
		^this
	}
}

BmcProject {
	var <name;
	*new { |name| ^super.new.init(name) }
	init { |value|
		if(value.isNil) { Error("No Godot project supplied. Run BmcProject.list, then BmcProject.load with one of those names.").throw };
		name = value.asSymbol; Bmc.projectInfo(name); ^this
	}
	*list { ^Bmc.projects }
	*load { |name| var project = this.new(name); BmcSession.default.selectProject(name); ^project }
	scenes { ^Bmc.projectScenes(name) }
	inspect { |action| ^Bmc.inspectProjectData(name, action) }
	loadScene { |path, action| ^BmcGodotScene.load(path, action, name) }
}

BmcGodotScene {
	var <project, <path;
	*new { |path, project| ^super.new.init(path, project) }
	init { |argPath, argProject|
		project = argProject ?? { BmcSession.default.project };
		if(project.isNil) { Error("Select a project first with BmcProject.load").throw };
		project = project.asSymbol;
		path = argPath.asString;
		if(path.beginsWith("res://").not) {
			var matches = Bmc.projectScenes(project).select { |candidate|
				PathName(candidate).fileNameWithoutExtension == path
			};
			if(matches.size != 1) { Error("Scene name is missing or ambiguous; use its res:// path").throw };
			path = matches.first;
		};
		^this
	}
	*list { |project|
		project = project ?? { BmcSession.default.project };
		if(project.isNil) {
			Error("No Godot project selected. Run section 6 of Language_FirstSteps.scd (BmcProject.list, then BmcProject.load) before listing scenes.").throw
		};
		^Bmc.projectScenes(project)
	}
	*load { |path, action, project| ^this.new(path, project).load(action) }
	load { |action|
		var session = BmcSession.default, generation;
		session.selectProject(project); generation = session.beginLoad;
		Bmc.inspectProjectData(project, { |data, error|
			if(error.isNil) {
				try {
					if(session.revision != generation) { Error("Scene load superseded by a newer selection").throw };
					session.adopt(project, path, data)
				} { |exception| error = exception.errorString };
			};
			action.value(this, error);
		});
		^this
	}
	open { |action|
		var revision = BmcSession.default.revision;
		Bmc.ensurePipeline({ |error|
			if(error.notNil) { action.value(this, error) } {
				if(BmcSession.default.revision != revision) {
					action.value(this, "Scene start superseded by a newer selection");
				} { this.openWithPipeline(action) };
			};
		});
		^this
	}
	openWithPipeline { |action|
		this.load({ |scene, error|
			if(error.notNil) { action.value(this, error) } {
				Bmc.playGodotScene(project, path, BmcSession.default.ports, { |data, launchError|
					BmcSession.default.markRuntime(project, path, data, launchError);
					action.value(this, launchError ?? { if(BmcSession.default.ready.not) { "Scene started but its control/VMC listeners are not ready" } { nil } })
				});
			};
		});
		^this
	}
	avatars { ^BmcAvatar.list }
	close { |action|
		if(BmcSession.default.project != project or: { BmcSession.default.scene != path }) {
			Error("This scene is no longer selected; refusing to close a different scene").throw
		};
		Bmc.players.values.do(_.stop);
		Bmc.stopGodotScene(project, path, { |data, error|
			BmcSession.default.markRuntime(project, path, data, error); action.value(this, error)
		});
		^this
	}
}
