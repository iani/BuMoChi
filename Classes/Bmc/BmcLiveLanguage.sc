+Bmc {
	*session { ^BmcSession.default }
}

+BmcAvatar {
	*list { ^BmcSession.default.targets.keys.asArray.sort }
	*named { |name| ^BmcSession.default.avatar(name) }
	play { |clip, start, end, speed = 1, loop = false, bones = \all, playerName|
		^BmcSession.default.play(clip, avatarID, start, end, speed, loop, bones, playerName)
	}
	stop { |clip| BmcSession.default.stop(avatarID, clip); ^this }
	goto { |position = #[0, 0, 0], rotation = #[0, 0, 0, 1]|
		if(position.size != 3 or: { rotation.size != 4 }
			or: { (position ++ rotation).every { |n| n.isNumber and: { n.abs < inf } }.not }) {
			Error("goto requires finite position [x,y,z] and quaternion [x,y,z,w]").throw
		};
		if(rotation.squared.sum <= 0) { Error("Rotation quaternion must not be zero").throw };
		BmcSession.default.command(avatarID, '/bmc/avatar/transform', (position ++ rotation).collect(_.asFloat));
		^this
	}
	hide { BmcSession.default.command(avatarID, '/bmc/avatar/visible', [0]); ^this }
	show { BmcSession.default.command(avatarID, '/bmc/avatar/visible', [1]); ^this }
}

+BmcClip {
	*list {
		var names = Bmc.library.names;
		[Bmc.animationScriptDirectory, Bmc.scriptDirectory].do { |folder|
			if(File.type(folder) == \directory) {
				names = names ++ PathName(folder).files.select { |file| file.extension == "scd" }
					.collect { |file| file.fileNameWithoutExtension.asSymbol };
			};
		};
		^names.asSet.asArray.sort
	}
	*load { |nameOrPath|
		var name = nameOrPath.asString, clip, candidates;
		if(File.type(name.standardizePath) == \regular) { ^Bmc.loadClip(name.standardizePath) };
		clip = Bmc.library.at(name.asSymbol);
		if(clip.notNil) { ^clip };
		candidates = [Bmc.animationScriptDirectory, Bmc.scriptDirectory]
			.collect { |directory| directory +/+ (name ++ ".scd") }
			.select { |path| File.type(path) == \regular };
		if(candidates.size != 1) { Error("Clip missing or ambiguous: %; use a full path".format(name)).throw };
		^Bmc.loadClip(candidates.first, name.asSymbol)
	}
	*play { |clip, avatar, start, end, speed = 1, loop = false, bones = \all, playerName|
		^BmcSession.default.play(clip, avatar, start, end, speed, loop, bones, playerName)
	}
	*stop { |clip, avatar| ^BmcSession.default.stop(avatar, clip) }
	*resolveSegment { |identifier, start, end|
		var name = identifier.asString, parts, clip, origin, lo, hi;
		// An exact known filename wins over interpreting its suffix as a range.
		if(this.list.includes(name.asSymbol).not and: { File.type(name.standardizePath) != \regular }) {
			parts = name.split($_);
			if(parts.size >= 3 and: {
				parts.copyRange(parts.size - 2, parts.size - 1).every { |part|
					part.findRegexp("^[0-9]+(\\.[0-9]+)?$").notEmpty
				}
			}) {
				start = start ?? { parts[parts.size - 2].asFloat };
				end = end ?? { parts.last.asFloat };
				name = parts.copyRange(0, parts.size - 3).join("_");
			};
		};
		clip = this.load(name);
		if(clip.isEmpty) { Error("Cannot play an empty clip").throw };
		origin = clip.metadata[\originalStartTime] ?? { 0 };
		start = start ?? { clip.timeAt(0) + origin };
		end = end ?? { clip.timeAt(clip.size - 1) + origin };
		if(start.isNumber.not or: { end.isNumber.not } or: { start.abs >= inf } or: { end.abs >= inf }
			or: { start > end }) { Error("Clip endpoints must be finite, with start <= end").throw };
		lo = clip.nearestFrame(start - origin); hi = clip.nearestFrame(end - origin);
		while { lo > 0 and: { clip.timeAt(lo - 1) == clip.timeAt(lo) } } { lo = lo - 1 };
		while { hi < (clip.size - 1) and: { clip.timeAt(hi + 1) == clip.timeAt(hi) } } { hi = hi + 1 };
		^[clip, lo, hi]
	}
	nearestFrame { |time|
		var low = 0, high = this.size - 1, middle;
		while { low < high } {
			middle = ((low + high) / 2).floor.asInteger;
			if(this.timeAt(middle) < time) { low = middle + 1 } { high = middle };
		};
		if(low > 0 and: { (time - this.timeAt(low - 1)).abs <= (this.timeAt(low) - time).abs }) { ^low - 1 };
		^low
	}
}
