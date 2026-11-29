/*
BuMoChi live-coding language, first part — 2026-11-29

Recompile the SuperCollider class library first. Evaluate ONE //: section at
a time in the IDE (select its code and evaluate), or in ScriptBrowser using
Shift-Enter. This is an interactive walkthrough, NOT a file to run from start
to finish: later sections intentionally stop, hide, replace, or close things.
No BuMoChi GUI is required. Post-window output below is explicitly requested.

Connection map (default ports, inspect section 1 for your settings):
  XR-Animator --VMC:39537--> encoder --OSC:57130--> SuperCollider
  SuperCollider --OSC:39538--> decoder --VMC:avatar.vmcPort--> Godot
  SuperCollider --OSC:57132--> Godot avatar placement/visibility receiver

pipelineRunning tracks a pipeline started by this language process; a service
started externally may still be available when this is false. godotServiceReady
checks the service process. session.check asks for a fresh scene/listener report.
A returned play object is a player, not an OSC array; it will not be sent twice
when evaluated from ScriptBrowser or CodingWindow.

Existing classes remain available. New entry points:
  Bmc.session         shared project/scene/target state and connection report
  BmcProject          project discovery and selection
  BmcGodotScene       inspection, opening, readiness and closing
  BmcAvatar.named     a target in the selected scene
  BmcClip             clip discovery/loading, segment playback and stopping
  BmcClipPlayer       the individual player returned by every play call

The new Godot runtime is used when opening scenes through the service. Restart
an already-running pipeline ONCE after installing this update (section 3).
Godot scenes opened independently of the service do not have this receiver.
*/

//: 1 — Where are my assets and executables? (read-only)
(
(dataFolder: Bmc.dataFolder,
 projects: Bmc.godotProjectDirectory,
 recordedClips: Bmc.animationClipDirectory,
 scriptClips: Bmc.animationScriptDirectory,
 godot: Bmc.godotExecutable,
 xrAnimatorVmcOutput: Bmc.defaultXrAnimatorOutputPort,
 superColliderInput: Bmc.defaultInputPort,
 decoderInput: Bmc.decoderPort).postln;
Bmc.session.status.postln;
)

//: 2 — Start the existing pipeline, then wait for service readiness
// Bmc.startPipeline also starts the SC input listener. Godot is not launched yet.
(
Bmc.startPipeline;
{
    var deadline = Main.elapsedTime + 20;
    while { Bmc.godotServiceReady.not and: { Main.elapsedTime < deadline } } { 0.2.wait };
    if(Bmc.godotServiceReady) { "Godot service ready. Continue with project selection.".postln } {
        (Bmc.pipelineError ?? { "Service did not become ready: inspect pipeline logs." }).warn
    };
    Bmc.session.status.postln;
}.fork(AppClock);
)

//: 3 — OPTIONAL: reset occupied pipeline ports and reload the updated service
// This stops current pipeline helpers/Godot scenes. Wait for completion.
(
Bmc.restartPipeline({ |exitCode|
    (restartExitCode: exitCode, error: Bmc.pipelineError).postln;
    "Wait for Bmc.godotServiceReady to become true before opening a scene.".postln;
});
)

//: 4 — Inspect pipeline and SC input status at any time
(
Bmc.session.status.postln;     // returns data; printing is explicit
Bmc.status;                  // existing detailed dispatcher/compositor report; posts itself
Bmc.pipelineReady({ |healthy| (pipelineHealthy: healthy).postln });
Bmc.animationDataInputActive.postln; // true when recent motion frames have arrived
)

//: 5 — Open XR-Animator using the existing launcher
// In XR-Animator, choose your camera and enable VMC output using your existing
// BuMoChi setup. Opening the app alone does not select/enable its camera.
Bmc.openXRAnimator;

//: 6 — List projects; select one (does NOT launch Godot)
(
~projects = BmcProject.list;
~projects.postln;
if(~projects.isEmpty) { Error("No projects in Bmc.godotProjectDirectory").throw };
~projectName = ~projects.first; // EDIT this, e.g. \VMC_2_Avatars, for your stage
~project = BmcProject.load(~projectName);
~project.scenes.postln;
Bmc.session.status.postln;
)

// Starting the pipeline does not select a project or open a scene.
// ready:false and avatars:[] are expected until sections 6–8 are completed.

//: 7 — List/select/inspect a scene; asynchronous, does NOT launch it
// The callback receives the scene reference and nil on success, or error text.
(
~scenePaths = BmcGodotScene.list;
~scenePaths.postln;
if(~scenePaths.isEmpty) { Error("Selected project has no discoverable scenes").throw };
~scenePath = ~scenePaths.first; // EDIT if needed: "res://demo.tscn"
~scene = BmcGodotScene.load(~scenePath, { |scene, error|
    if(error.notNil) { error.warn } {
        "Inspection complete; scene targets: ".postln;
        Bmc.session.status[\avatars].postln; // names, VMC ports, Godot node paths
        BmcAvatar.list.postln;
    };
});
)

//: 8 — Open the scene and wait for its control/VMC listeners
// It is safe to put initial playback in the success branch. Do not guess a delay.
(
~scene.open({ |scene, error|
    if(error.notNil) { error.warn } {
        "Scene ready for animation and stage commands.".postln;
        Bmc.session.status.postln;
        ~avatarNames = BmcAvatar.list;
        if(~avatarNames.notEmpty) {
            ~a = BmcAvatar.named(~avatarNames.first);
            Bmc.session.selectTarget(~avatarNames.first);
            (avatar: ~a.avatarID, vmcPort: ~a.vmcPort).postln;
        };
    };
});
)

//: 9 — Request fresh runtime status (detects a scene closed outside SC)
Bmc.session.check({ |status, error| if(error.notNil) { error.warn } { status.postln } });

//: 10 — Discover/load a recorded clip
// Frame clips are timestamped OSC-array data. General executable snippets such
// as synth creation are still handled by ScriptBrowser, not this clip loader.
(
~clips = BmcClip.list;
~clips.postln;
if(~clips.isEmpty) { Error("No clips available: record one or copy it into the asset folders").throw };
~clipName = ~clips.first; // EDIT to a recorded clip you want to use
~clip = BmcClip.load(~clipName); // alternatively BmcClip.load("/absolute/path/clip.scd")
~origin = ~clip.metadata[\originalStartTime] ?? { 0 };
(name: ~clip.name, frames: ~clip.size,
 firstTime: ~clip.timeAt(0) + ~origin,
 lastTime: ~clip.timeAt(~clip.size - 1) + ~origin).postln;
)

//: 11 — Play the full clip once on the selected avatar
// A fresh player is returned; starting another one does not stop this one.
~p = ~a.play(~clipName);

//: 12 — Inspect, pause, resume, change speed, and stop that ONE player
(isPlaying: ~p.isPlaying, frame: ~p.currentIndex, speed: ~p.rate, loop: ~p.looping).postln;

//: Pause/freeze keeps the player's pose contribution
~p.pause;

//: Resume
~p.resume;

//: Change rate (takes effect at subsequent scheduling steps)
~p.rate_(0.5);
// Setting rate to zero while playing pauses; set a nonzero rate before resume.

//: Stop relinquishes this player's bones to other playback/live sources
~p.stop;

//: 13 — Play a time segment, with speed and looping
// Times use the file's original header timestamps, exactly like ScriptBrowser.
// Defaults cover the whole file. Endpoints snap to nearest frames, ties earlier.
// Both endpoints are included; out-of-range endpoints clamp to the clip.
(
~from = ~origin + ~clip.timeAt(0);
~to = (~from + 2).min(~origin + ~clip.timeAt(~clip.size - 1));
~p = ~a.play(~clipName, start: ~from, end: ~to, speed: 0.75, loop: true);
)

//: 14 — The equivalent clip-oriented call
// Using the SAME playerName replaces that player: useful for live revisions.
~p = BmcClip.play(~clipName, ~a.avatarID, start: ~from, end: ~to,
    speed: 1, loop: false, playerName: \phraseA);

//: 15 — Encoded segment identifier (filename_start_end)
// A literal example is 'ishidomaru1_1.25_3.5'. No new file is created.
// An existing exact filename takes precedence over interpreting a suffix.
(
~segment = "%_%_%".format(~clipName, ~from, ~to);
~p = ~a.play(~segment, loop: true, playerName: \phraseA);
)

//: 16 — Reverse playback; speed zero previews one frame rather than looping
~p = ~a.play(~clipName, start: ~from, end: ~to, speed: -1, playerName: \phraseA);

//: Preview at the selected start
~p = ~a.play(~clipName, start: ~from, end: ~to, speed: 0, playerName: \phraseA);

//: 17 — Multiple animations on one avatar, selecting bones
// Newer playback sources take precedence where bone selections overlap.
// Omitting bones or using \all controls all bones; [] controls none.
(
~base = ~a.play(~clipName, loop: true, playerName: \body);
~detail = ~a.play(~clipName, start: ~from, end: ~to,
    speed: 0.5, loop: true, bones: [\Hips, \Head], playerName: \detail);
)

//;
~detail = ~a.play(~clipName, start: ~from, end: ~to,
    speed: 0.5, loop: true, bones: [\Hips, \Head], playerName: \detail);

//: Stop only the overlay; the base continues
~detail.stop;

~base.stop;

//: 18 — Two avatars (select a scene containing at least two targets first)
(
~avatarNames = BmcAvatar.list;
if(~avatarNames.size < 2) { Error("This example needs a two-avatar scene").throw };
~a = BmcAvatar.named(~avatarNames[0]);
~b = BmcAvatar.named(~avatarNames[1]);
~p1 = ~a.play(~clipName, loop: true, playerName: \leftDancer);
~p2 = ~b.play(~clipName, speed: 0.7, loop: true, playerName: \rightDancer);
)

//: 19 — Position/orient the whole avatar on stage
// Immediate placement in Godot WORLD coordinates, distances in scene units
// (use metres in metre-scaled scenes). +Y is up. Rotation is [x,y,z,w].
// A placement parent holds this transform independently of animated bones.
~a.goto(position: [-1, 0, 0], rotation: [0, 0, 0, 1]);

//: Place second avatar; identity quaternion does not rotate it
~b.goto(position: [1, 0, 0], rotation: [0, 0, 0, 1]);

//: 20 — Hide/show without stopping the avatar's animation
~a.hide;

//: Show again
~a.show;

//: 21 — Route live XR-Animator input after input frames have arrived
// The source is discovered from incoming packets. If no source is known yet,
// Bmc.cameraTarget_ reports that rather than silently selecting a random source.
(
Bmc.cameraSource.postln;
Bmc.cameraTarget_(~a.avatarID);
Bmc.animationDataInputActive.postln;
)

//: Disable live-camera animation; clip playback is independent
Bmc.stopCameraAnimation;

//: Resume routing camera animation to this avatar
Bmc.cameraTarget_(~a.avatarID);

//: 22 — Stop all players of this clip on this avatar (not other avatars)
~a.stop(~clipName);

//: Equivalent clip-oriented stop
BmcClip.stop(~clipName, ~a.avatarID);

//: Stop every clip on this avatar
~a.stop;

//: 23 — Stop all SC clip players (equivalent playback cleanup to Cmd-period)
Bmc.cmdPeriod;

//: 24 — Close Godot, leaving the pipeline available for another scene
~scene.close({ |scene, error| if(error.notNil) { error.warn } { Bmc.session.status.postln } });

//: 25 — Stop pipeline helpers and release their ports
Bmc.stopPipeline({ |exitCode| (stopExitCode: exitCode, error: Bmc.pipelineError).postln });

//: 26 — Read-only final state; no GUI required
Bmc.session.status.postln;

//: ----- ps from IZ

Bmc.lists;
Bmc.gui;
Bmc.startPipeline;