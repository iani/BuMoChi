BmcDataFolder {
	classvar rootDirectory;

	*preferencePath {
		^Platform.userAppSupportDir +/+ "bumochi_data_folder.scd"
	}

	*defaultRoot {
		^Platform.userAppSupportDir +/+ "BuMoChiAssets"
	}

	*root {
		var data;
		if(rootDirectory.notNil and: { File.type(rootDirectory) == \directory }) {
			^rootDirectory
		};
		try {
			rootDirectory = this.defaultRoot.standardizePath;
			if(File.exists(this.preferencePath)) {
				data = File.readAllString(this.preferencePath).interpret;
				if(data.isKindOf(Dictionary) and: { data[\dataFolder].isString }) {
					rootDirectory = data[\dataFolder].standardizePath;
					// Do not recreate a saved path on a disconnected volume.
					if(File.type(rootDirectory) != \directory) {
						Error("Saved Bmc data folder is unavailable: %".format(rootDirectory)).throw
					}
				} {
					Error("Invalid Bmc data-folder preference: %".format(this.preferencePath)).throw
				}
			};
			this.ensureDirectories;
		} { |error|
			"Bmc: %. Using local asset folder: % (saved preference unchanged)."
				.format(error.errorString, this.defaultRoot).warn;
			rootDirectory = this.defaultRoot.standardizePath;
			try { this.ensureDirectories } { |fallbackError|
				rootDirectory = nil;
				fallbackError.throw
			};
		};
		^rootDirectory
	}

	*root_ { |path|
		if(path.isNil) { Error("Bmc data folder cannot be nil").throw };
		rootDirectory = path.asString.standardizePath;
		this.ensureDirectories;
		this.writePreference;
		^rootDirectory
	}

	*animationClips { ^this.root +/+ "AnimationClips" }
	*scripts { ^this.root +/+ "Scripts" }
	*animationScripts { ^this.scripts +/+ "AnimationScripts" }
	*videos { ^this.root +/+ "Videos" }
	*scores { ^this.scripts +/+ "Scores" }
	*godotProjects { ^this.root +/+ "GodotProjects" }
	*soundFiles { ^this.root +/+ "SoundFiles" }
	*soundScripts { ^this.scripts +/+ "SoundScripts" }

	// Compatibility shortcuts for the former asset names.
	*clips { ^this.animationClips }
	*sequences { ^this.scores }
	*projects { ^this.godotProjects }

	*ensureDirectory { |path|
		if(File.exists(path).not and: { File.mkdir(path).not }) {
			Error("Could not create Bmc data directory: %".format(path)).throw
		};
		if(File.type(path) != \directory) {
			Error("Bmc data path is not a directory: %".format(path)).throw
		};
		^path
	}

	*ensureDirectories {
		this.ensureDirectory(rootDirectory);
		this.ensureDirectory(rootDirectory +/+ "AnimationClips");
		this.ensureDirectory(rootDirectory +/+ "Scripts");
		this.ensureDirectory(rootDirectory +/+ "Scripts/AnimationScripts");
		this.ensureDirectory(rootDirectory +/+ "Videos");
		this.ensureDirectory(rootDirectory +/+ "Scripts/Scores");
		this.ensureDirectory(rootDirectory +/+ "GodotProjects");
		this.ensureDirectory(rootDirectory +/+ "SoundFiles");
		this.ensureDirectory(rootDirectory +/+ "Scripts/SoundScripts");
		^rootDirectory
	}

	*writePreference {
		var file = File(this.preferencePath, "w");
		if(file.isOpen.not) {
			Error("Could not write Bmc data-folder preference: %"
				.format(this.preferencePath)).throw
		};
		protect {
			file.putString((dataFolder: rootDirectory).asCompileString);
			file.putString("\n");
		} {
			file.close
		};
		^this.preferencePath
	}
}
