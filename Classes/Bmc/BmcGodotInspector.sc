BmcGodotInspector {
	classvar godotExecutable, requestSerial = 0;
	classvar <>serviceSpoolDirectory;
	classvar serviceWaiters;
	classvar activeProject, activeScene, activePID, activePorts = #[];

	*defaultExecutable {
		if(thisProcess.platform.name == \osx) {
			^"/Applications/Godot.app/Contents/MacOS/Godot"
		};
		^"godot"
	}

	*godotPreferencePath { ^Platform.userAppSupportDir +/+ "bumochi_godot_path.txt" }
	*godotExecutable {
		if(godotExecutable.isNil and: { File.exists(this.godotPreferencePath) }) {
			godotExecutable = File.readAllString(this.godotPreferencePath).stripWhiteSpace
		};
		^godotExecutable ?? { this.defaultExecutable }
	}
	*godotExecutable_ { |path|
		var file;
		godotExecutable = path.asString.standardizePath;
		file = File(this.godotPreferencePath, "w");
		if(file.isOpen.not) { Error("Cannot save Godot executable preference").throw };
		protect { file.write(godotExecutable) } { file.close };
		^godotExecutable
	}

	*applicationDirectory {
		var classDirectory = PathName(this.filenameSymbol.asString).pathOnly;
		^(classDirectory +/+ "../../PipelineApplications").standardizePath
	}

	*scriptPath { ^this.applicationDirectory +/+ "bmc_godot_inspector.gd" }
	*serviceStartPath { ^this.applicationDirectory +/+ "start_bumochi_godot_service.sh" }
	*serviceDirectory {
		if(serviceSpoolDirectory.notNil) { ^serviceSpoolDirectory };
		^if(thisProcess.platform.name == \windows) {
			Platform.userAppSupportDir +/+ "bumochi-godot-service"
		} { "/tmp/bumochi-godot-service" }
	}
	*serviceReady {
		var path = this.serviceDirectory +/+ "service.ready", pid;
		if(File.exists(path).not) { ^false };
		pid = (File.readAllString(path) ?? { "" }).split($\n).first.asInteger;
		^pid > 0 and: { pid.pidRunning }
	}

	// One asynchronous startup per language process; all callers share readiness.
	*ensureService { |action|
		if(this.serviceReady) { action.value(nil); ^this };
		if(serviceWaiters.notNil) { serviceWaiters.add(action); ^this };
		serviceWaiters = List[action];
		Routine {
			var error, pid, waited = 0, callbacks;
			try {
				File.delete(this.serviceDirectory +/+ "service.stop");
				pid = [if(thisProcess.platform.name == \windows) { "python" } { "python3" },
					this.applicationDirectory +/+ "bmc_godot_service.py",
					"--spool-dir", this.serviceDirectory].unixCmd;
				while { this.serviceReady.not and: { waited < 10 } and: { pid.pidRunning } } {
					0.1.wait; waited = waited + 0.1;
				};
				if(this.serviceReady.not) { error = "Could not start BuMoChi Godot service (Python 3 is required)." };
			} { |exception| error = exception.errorString };
			callbacks = serviceWaiters; serviceWaiters = nil;
			callbacks.do { |callback|
				try { callback.value(error) } { |exception| exception.reportError };
			};
		}.play(AppClock);
		^this
	}

	*nextRequestID {
		requestSerial = requestSerial + 1;
		^"inspect_%_%".format(
			Date.localtime.rawSeconds.asInteger,
			requestSerial
		)
	}

	*inspect { |projectName, action|
		^this.submit(projectName, action, false)
	}

	*inspectData { |projectName, action|
		^this.submit(projectName, action, true)
	}

	*launchScene { |projectName, scenePath, ports, action|
		^this.submitRequest(\launch, projectName, scenePath.asString,
			ports ?? { #[] }, { |data, error, outputPath|
				this.trackRuntime(projectName, scenePath, ports, data, error);
				action.value(data, error, outputPath)
			}, true)
	}

	*runtimeStatus { |projectName, scenePath, ports, action|
		^this.submitRequest(\status, projectName, scenePath.asString,
			ports ?? { #[] }, { |data, error, outputPath|
				this.trackRuntime(projectName, scenePath, ports, data, error);
				action.value(data, error, outputPath)
			}, true)
	}

	*stopScene { |projectName, scenePath, action|
		^this.submitRequest(\stop, projectName, scenePath.asString, #[], { |data, error, outputPath|
			if(error.isNil) { activePorts = #[]; activePID = nil };
			BmcSession.default.markRuntime(projectName, scenePath, data, error);
			action.value(data, error, outputPath)
		}, true)
	}

	// Targets of the one runtime scene managed by the Godot service, rather
	// than the merely selected/saved BmcScene or an arbitrary default port.
	*trackRuntime { |projectName, scenePath, ports, data, error|
		BmcSession.default.markRuntime(projectName, scenePath, data, error);
		if(error.isNil and: { data.notNil }) {
			if(data[\running] == true) {
				activeProject = projectName; activeScene = scenePath;
				activePID = data[\pid];
				activePorts = (ports ?? { #[] }).collect(_.asInteger)
					.select { |port| port > 0 and: { port <= 65535 } }.asSet.asArray.sort
			} {
				if(projectName == activeProject and: { scenePath == activeScene }) {
					activePorts = #[]; activePID = nil
				}
			}
		};
	}

	*activeTargetPorts {
		if(activePID.isNil or: { activePID.pidRunning.not } or: { this.serviceReady.not }) { ^#[] };
		^activePorts.copy
	}

	*submit { |projectName, action, returnData = false|
		^this.submitRequest(\inspect, projectName, this.scriptPath, #[],
			action, returnData)
	}

	*submitRequest { |requestAction, projectName, argument, ports, action, returnData = false|
		var projectPath = BmcGodotProjectLibrary.projectPath(projectName);
		var executable = this.godotExecutable;
		var requestID = this.nextRequestID;
		var outputPath = this.serviceDirectory +/+ (requestID ++ ".json");
		var statusPath = this.serviceDirectory +/+ (requestID ++ ".status");
		var requestPath = this.serviceDirectory +/+ (requestID ++ ".request");
		var file;
		if(this.serviceReady.not) {
			Error("BuMoChi Godot service is not running. Start: %"
				.format(this.serviceStartPath)).throw
		};
		if(executable.contains($/) and: { File.exists(executable).not }) {
			Error("Godot executable not found: %".format(executable)).throw
		};
		file = File(requestPath, "w");
		if(file.isOpen.not) { Error("Could not create Godot service request").throw };
		file.write("%\n%\n%\n%\n%\n%\n".format(
			requestAction, executable, projectPath, argument, outputPath,
			ports.collect(_.asInteger).join(",")));
		file.close;
		this.awaitStatus(projectName, outputPath, statusPath, action, 65, returnData);
		^requestID
	}

	*awaitStatus { |projectName, outputPath, statusPath, action, timeout = 65, returnData = false|
		Routine {
			var waited = 0.0;
			var status, lines, error;
			while { File.exists(statusPath).not and: { waited < timeout } } {
				0.1.wait;
				waited = waited + 0.1;
			};
			if(File.exists(statusPath)) {
				status = File.readAllString(statusPath);
				lines = status.split($\n);
				if(lines.first != "ok") { error = lines.drop(1).join("\n") };
				File.delete(statusPath);
			} {
				error = "Godot service timed out while inspecting %".format(projectName)
			};
			this.deliver(projectName, outputPath, action, error, returnData)
		}.play(AppClock)
	}

	*deliver { |projectName, outputPath, action, error, returnData = false|
		var json, result, dataPath = outputPath ++ ".scd";
		if(File.exists(outputPath)) { json = File.readAllString(outputPath) };
		if(json.isNil and: { error.isNil }) {
			error = "Godot inspection produced no output for %".format(projectName)
		};
		// Successful replies are deliberately quiet. Runtime status is polled
		// continuously by the Asset Editor and must not flood the post window.
		if(error.notNil) { error.warn };
		if(returnData and: { error.isNil }) {
			if(File.exists(dataPath)) {
				result = File.readAllString(dataPath).interpret
			} {
				error = "Godot service produced no SuperCollider data for %".format(projectName)
			}
		} {
			result = json
		};
		action.value(result, error, outputPath)
	}
}
