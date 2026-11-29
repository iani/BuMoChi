/*
Camera controls — run these snippets individually after recompiling the class library.
Bmc.startScene starts the FULL pipeline (encoder, decoder and Godot service),
waits for it, then loads and starts the scene. Wait for "Scene ready" before
running camera commands. No GUI is required.
*/

//: List projects, with one line per scene and its avatars (asynchronous).
Bmc.listScenes;

//: Start a project's first scene (alphabetical scene-path order).
// Replace this project name with one printed above.
Bmc.startScene(\VMC_2_Avatars);

//: Alternatively specify the scene by basename or full res:// path.
Bmc.startScene(\VMC_2_Avatars, \demo);
// Bmc.startScene(\VMC_2_Avatars, "res://demo.tscn");

//: Discover the selected scene's camera node paths.
BmcCamera.list.postln;

//: Control whichever camera is currently active in the scene's main viewport.
// This is a dynamic handle: it follows subsequent active-camera changes.
~cam = BmcCamera.current;

//: Move in WORLD coordinates [x, y, z], preserving orientation.
// Y points up. Positions use scene units (normally metres with our assets).
~cam.goto([0, 1.6, 5]);

//: Aim at a fixed WORLD point, with world Y as up.
~cam.lookAt([0, 1.2, 0]);

//: Set vertical perspective field of view, in degrees.
~cam.fov(50);

//: Tighten the view without moving the camera.
~cam.fov(30);

//: Explicit position and quaternion [qx, qy, qz, qw].
~cam.goto(position: [0, 1.6, 5], rotation: [0, 0, 0, 1]);

//: Restore the active camera's transform and lens settings from scene startup.
~cam.reset;

//: Choose a specific camera using a path printed by BmcCamera.list.
// A unique node name also works. This does NOT activate it automatically.
~cameraPaths = BmcCamera.list;
~namedCamera = BmcCamera.named(~cameraPaths.first);
~namedCamera.activate;
~namedCamera.goto([3, 2, 5]);
~namedCamera.lookAt([0, 1.2, 0]);
~namedCamera.reset;

//: Optional: initialize the camera only after asynchronous scene startup succeeds.
Bmc.startScene(\VMC_2_Avatars, \demo, { |scene, error|
    if(error.isNil) {
        ~cam = BmcCamera.current;
        ~cam.goto([0, 1.6, 5]);
        ~cam.lookAt([0, 1.2, 0]);
        ~cam.fov(50);
    };
});

//: Inspect readiness without opening the GUI.
Bmc.session.status.postln;

/*
All camera changes in this first version are immediate. Timed transitions,
tracking avatars/bones and camera creation are not implemented yet.
Cameras must already exist in the scene. Use BmcCamera.named for a fixed target;
BmcCamera.current follows the active main-viewport camera. Reacquire handles
when changing projects/scenes. Scene scripts that animate the same camera can
still override these commands; use a camera without competing animation.
Commands affect the running scene only; they do not save changes to .tscn files.
*/

//: Frame an entire avatar from the front (one-time adjustment).
// Run after "Scene ready". Choose a name from BmcAvatar.list.
BmcAvatar.list.postln;
~a = BmcAvatar.named(\ChanAvatar);
~cam = BmcCamera.current;
~cam.frame(~a);

//: Leave more space around the avatar. 1.15 means 15 percent extra margin.
~cam.frame(~a, margin: 1.3);

//: Other viewpoints, relative to the avatar's facing direction.
~cam.frame(~a, view: \back);

//: Left side.
~cam.frame(~a, view: \left);

//: Right side.
~cam.frame(~a, view: \right);

//: Frame the other avatar, using its name directly.
~cam.frame(\IshidomaruAvatar);

//: Query the avatar NODE's world position asynchronously.
// This is not the hips position or body centre. Framing computes body bounds
// in Godot and needs no position round trip through SuperCollider.
~a.position({ |position, error|
    if(error.isNil) { position.postln } { error.warn };
});

//: Optional facing correction for a model whose front is interpreted backwards.
// Overrides persist for this running scene. Coordinates are local to the avatar
// node (not the mesh). Set the appropriate direction for your imported model.
~a.forward_([0, 0, -1]);
~cam.frame(~a);

//: Explicitly use local +Z as this avatar's front instead.
~a.forward_([0, 0, 1]);
~cam.frame(~a);

/*
Framing is a one-time fit, not tracking: the camera stays still afterward.
By default, facing is inferred from the model skeleton / hips orientation
using local +Z as model front, or from the avatar node when no skeleton exists.
The camera remains upright. An explicit forward_ overrides that inference.

Framing fits visible mesh bounds and uses a snapshot of skinned meshes when
available. This can briefly stall rendering on complex models; blend-shape
changes are not included in the skeleton snapshot, so allow a little margin.
The fit does not avoid walls or other avatars occluding the view.
Perspective and orthogonal cameras are supported; off-axis frustum cameras
must first be changed to perspective with fov(...). reset restores the camera.

Restart the scene after recompiling to load the updated Godot receiver.
*/
