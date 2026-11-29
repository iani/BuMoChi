# Camera control

I suggest **`BmcCamera`**, following the existing `BmcAvatar.named(...)` pattern. This would control the virtual camera in Godot; XR-Animator’s capture camera remains separate.

The latest discussion proposes position, rotation, look-at, and field of view first, followed by timed movement. That is feasible. Our Godot control receiver currently handles avatar placement and visibility; we would extend it with camera commands.

**Everything below is proposed syntax, not implemented yet.**

```supercollider
// Discover cameras in the selected scene.
BmcCamera.list;

// Get the currently active camera.
~cam = BmcCamera.current;

// Or choose a particular camera.
~cam = BmcCamera.named(\Camera3D);

// Switch the rendered view to this camera.
~cam.activate;
```

I recommend this small initial API:

| Method | Meaning |
|---|---|
| `activate` | Make this camera the active view |
| `goto(position, rotation)` | Set its world position and optionally its rotation |
| `lookAt(position)` | Aim at a world position |
| `fov(degrees)` | Set the perspective field of view |
| `reset` | Restore its transform and lens settings from scene startup |

For example, place the camera in front of the stage and aim towards an avatar’s upper body:

```supercollider
~cam = BmcCamera.current;

~cam.goto([0, 1.6, 5]);
~cam.lookAt([0, 1.2, 0])
~cam.fov(50);
```

Here `[x, y, z]` uses **world coordinates**, with Y upwards. I suggest treating one scene unit as one metre, provided our assets follow that scale. Godot cameras look along their local negative Z axis; `lookAt` handles the orientation for us. [Godot Node3D documentation](https://docs.godotengine.org/en/4.5/classes/class_node3d.html)

For precise orientation, retain the quaternion convention already used by avatars:

```supercollider
// Quaternion order: [qx, qy, qz, qw].
// Omitting rotation should preserve the current orientation.
~cam.goto(
    position: [0, 1.6, 5],
    rotation: [0, 0, 0, 1]
);
```

A smaller field of view gives a tighter perspective view without moving the camera:

```supercollider
~cam.fov(30);  // Tighter framing
~cam.fov(75);  // Wider framing
```

This maps directly to Godot’s perspective camera settings. I would define the API’s FOV as **vertical degrees**, so its meaning stays consistent. [Godot Camera3D documentation](https://docs.godotengine.org/en/4.5/classes/class_camera3d.html)

For a second stage, add **duration in seconds** without changing the basic vocabulary:

```supercollider
// Move over four seconds, keeping a fixed stage point in view.
~cam.goto(
    position: [3, 2, 5],
    duration: 4,
    lookAt: [0, 1.2, 0]
);

// Change the lens over two seconds.
~cam.fov(35, duration: 2);

// Stop camera movement at its current position.
~cam.stop;
```

Godot should perform these transitions locally after receiving one command. A new movement command should replace the previous movement from the camera’s current position; it should not queue behind it. Lens transitions could run independently.

Later, we could distinguish a single aiming action from continuous tracking:

```supercollider
~a = BmcAvatar.named(\ChanAvatar);

// Aim at the avatar's current head position once.
~cam.lookAt(~a, bone: \Head);

// Continuously track its head while keeping the camera stationary.
~cam.track(~a, bone: \Head);
~cam.untrack;
```

Tracking an animated bone requires resolving the avatar’s skeleton and bone transforms, so I would defer it until basic camera control works.

My recommendation is to begin with **discovery, activation, `goto`, `lookAt`, `fov`, and `reset`**, using immediate changes. That gives us a compact API to try in the live-code field before adding transitions and tracking.

