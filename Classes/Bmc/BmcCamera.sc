// Immediate virtual-camera controls for the selected running Godot scene.
BmcCamera {
	var <path, project, scene;
	*list {
		var session = Bmc.session, report;
		if(session.inspection.isNil) { Error("Load or start a scene before listing cameras").throw };
		report = session.inspection[\scenes].detect { |item| item[\path] == session.scene };
		^if(report.isNil) { #[] } { (report[\cameras] ?? { #[] }).collect { |item| item[\nodePath].asString } }
	}
	*current { ^super.new.init("@current") }
	*named { |name|
		var paths = this.list, matches;
		name = name.asString;
		matches = paths.select { |candidate| candidate == name };
		if(matches.isEmpty) { matches = paths.select { |candidate| candidate.split($/).last == name } };
		if(matches.size != 1) { Error("Camera missing or ambiguous: %; use its node path from BmcCamera.list".format(name)).throw };
		^super.new.init(matches.first)
	}
	init { |value|
		if(Bmc.session.scene.isNil) { Error("Start a scene before choosing a camera").throw };
		path = value; project = Bmc.session.project; scene = Bmc.session.scene;
		^this
	}
	checkVector { |value, size|
		if(value.isKindOf(SequenceableCollection).not or: { value.size != size } or: {
			value.every { |n| n.isNumber and: { n.abs < inf } }.not
		}) { Error("Expected % finite coordinates".format(size)).throw };
	}
	send { |command, args = #[]|
		if(project != Bmc.session.project or: { scene != Bmc.session.scene }) {
			Error("Camera belongs to a different scene; choose it again").throw
		};
		Bmc.session.requireReady;
		NetAddr("127.0.0.1", Bmc.session.controlPort).sendMsg("/bmc/camera/" ++ command, path, *args);
		^this
	}
	activate { ^this.send("activate") }
	goto { |position, rotation|
		this.checkVector(position, 3);
		if(rotation.isNil) { ^this.send("position", position.collect(_.asFloat)) };
		this.checkVector(rotation, 4);
		if(rotation.squared.sum <= 0) { Error("Rotation quaternion must not be zero").throw };
		^this.send("transform", (position ++ rotation).collect(_.asFloat))
	}
	lookAt { |position|
		this.checkVector(position, 3);
		^this.send("look_at", position.collect(_.asFloat))
	}
	fov { |degrees|
		if(degrees.isNumber.not or: { degrees > 0 and: { degrees < 180 } }.not) {
			Error("Camera FOV must be between 0 and 180 degrees, exclusive").throw
		};
		^this.send("fov", [degrees.asFloat])
	}
	frame { |avatar, margin = 1.15, view = \front|
		var name = if(avatar.isKindOf(BmcAvatar)) { avatar.avatarID } { avatar }, target;
		if(name.isNil) { Error("Supply an avatar to frame").throw };
		target = Bmc.session.targets[name.asSymbol];
		if(target.isNil) { Error("Avatar is not in the selected scene").throw };
		if(margin.isNumber.not or: { margin < 1 } or: { margin >= inf }) { Error("Framing margin must be finite and at least 1").throw };
		if([\front, \back, \left, \right].includes(view.asSymbol).not) { Error("View must be front, back, left or right").throw };
		^this.send("frame", [target[\nodePath].asString, margin.asFloat, view.asString])
	}

	reset { ^this.send("reset") }
}

BmcAvatarPositionQuery {
	classvar serial = 0;
	*request { |name, action|
		var session = Bmc.session, target = session.targets[name.asSymbol];
		var id, responder, pending = true, revision = session.revision, done;
		if(action.isKindOf(Function).not) { Error("position requires a callback: { |position, error| ... }").throw };
		session.requireReady;
		if(target.isNil) { Error("Avatar is not in the selected scene").throw };
		serial = serial + 1; id = "position_%_%".format(thisProcess.pid, serial);
		done = { |position, error|
			if(pending) {
				pending = false; responder.free;
				{
					if(session.revision != revision) { action.value(nil, "Scene changed during position query") } {
						action.value(position, error)
					};
				}.defer;
			};
		};
		responder = OSCFunc({ |msg|
			if(msg[1].asString == id and: { msg.size >= 3 }) {
				if(msg[2].asString.notEmpty) { done.value(nil, msg[2].asString) } {
					if(msg.size == 6) { done.value(msg.copyRange(3, 5), nil) };
				};
			};
		}, '/bmc/avatar/position/reply', NetAddr("127.0.0.1", session.controlPort));
		AppClock.sched(3, { done.value(nil, "Avatar position query timed out"); nil });
		NetAddr("127.0.0.1", session.controlPort).sendMsg('/bmc/avatar/position', target[\nodePath], id);
		^id
	}
}


+Bmc {
	// Inspection is asynchronous, but printed in project/scene order.
	*listScenes { |action|
		BmcGodotInspector.ensureService({ |serviceError|
			if(serviceError.notNil) { serviceError.warn; action.value(nil, serviceError) } {
				Routine {
					var reports = List.new;
					this.projects.do { |project|
						var done = false, data, error;
						project.asString.postln;
						try {
							this.inspectProjectData(project, { |result, failure|
								data = result; error = failure; done = true;
							});
						} { |exception| error = exception.errorString; done = true };
						while { done.not } { 0.1.wait };
						if(error.notNil) { ("  Inspection failed: " ++ error).postln } {
							(data[\scenes] ?? { #[] }).do { |item|
								var avatars = (item[\avatarCandidates] ?? { #[] }).collect { |avatar| avatar[\name].asString };
								("  % — %".format(item[\path], if(avatars.isEmpty) { "(no avatars)" } { avatars.join(", ") })).postln;
							};
						};
						reports.add((project: project, inspection: data, error: error));
					};
					action.value(reports.asArray, nil);
				}.play(AppClock);
			};
		});
		^this
	}
	*startScene { |projectName, sceneName, action|
		var project = BmcProject(projectName), paths = project.scenes.sort, scene;
		if(paths.isEmpty) { Error("No scenes found in project: " ++ projectName).throw };
		scene = BmcGodotScene(sceneName ?? { paths.first }, project.name);
		// open ensures the full pipeline, then loads and launches the scene.
		scene.open({ |value, error|
			if(error.notNil) { error.warn } { ("Scene ready: % / %".format(project.name, scene.path)).postln };
			action.value(value, error);
		});
		^scene
	}
}

+BmcAvatar {
	// Optional model-specific front, expressed in the avatar node's local axes.
	forward_ { |direction|
		if(direction.isKindOf(SequenceableCollection).not or: { direction.size != 3 } or: {
			direction.every { |n| n.isNumber and: { n.abs < inf } }.not
		} or: { direction.squared.sum <= 0 }) { Error("Forward direction needs three finite, nonzero coordinates").throw };
		Bmc.session.command(avatarID, '/bmc/avatar/forward', direction.collect(_.asFloat));
		^this
	}
	position { |action| ^BmcAvatarPositionQuery.request(avatarID, action) }
}
