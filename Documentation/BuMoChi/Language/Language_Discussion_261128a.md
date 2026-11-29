> [!question] In file Language.md I have sketched a language dedicated to handling Godot animations - following the work so far. There are some features that are aleady implemented such as loading projects and scenes, listing avatars and playing clips, for which I suggest the implementation of classes and methods to facilitate live coding. Furthermore there are features which I do not know how to implement or how far they are possible. Initially, please give me your feedback about the feasiibility as well as your opinion about the design of the classes and methods. We will proceed with implementation after discussing this first.

---

I read [Language.md](</Users/iani/Obsidian/Iani/Projects/260715_ICLC27/AppsAndCode/BuMoChi/Documentation/BuMoChi/Language/Language.md>) and compared it with the current implementation. **The proposal is feasible.** The clip-control portion can build substantially on existing code; most stage-control features need a small runtime command receiver inside Godot.

I recommend starting with an expressive **SuperCollider API**, without a separate parser. That gives us a live-coding language immediately, while leaving its shorthand syntax open to refinement. I haven’t changed any files.

**Classes and their responsibilities**

Your Project → Scene → Avatar organization is natural. I would add an explicit distinction between **Clip**, the reusable animation data, and **Player**, one running instance of that data.

| Concept | Recommended responsibility |
|---|---|
| Project | Discover projects, select one, list its scenes. |
| Scene | Open/close a Godot scene, expose its avatars and stage controls. |
| Avatar | Identify a scene target, control its placement/visibility, start playback on it. |
| Clip | Identify and load animation data, describe a time segment. |
| Player | Control one performance of a clip: stop, pause, resume, speed, looping and bone selection. |

Most of the last two already exist through `BmcClip`, `BmcClipPlayer`, and related classes. We should extend or wrap those rather than build a parallel playback system.

I would retain the `Bmc` prefix for actual classes. Names such as `Project`, `Scene`, and `Clip` are attractive but very broad in SuperCollider’s shared class namespace. There is also an existing `BmcScene`, which describes a saved BuMoChi arrangement—not simply a running Godot scene. Those concepts should remain distinguishable.

A general `Godot` class is unnecessary. However, a shared session object or existing `Bmc` facade should hold the current project, running scene, target registry, and connection state. The GUI and live code must use that same state.

> [!question] I agree with all of the above, let's proceed accordingly. Could you explain what you mean by "However, a shared session object or existing `Bmc` facade should hold the current project, running scene, target registry, and connection state. The GUI and live code must use that same state.".  Is that aleardy implemented, or should we now create a shared session object? What is its class?

---



**Constructors, loading, and selection**

I would avoid making `Project(\name)` both obtain an object and launch external processes. Give operations explicit meanings:

- Constructing or looking up an object returns a reference.
- Selecting changes the current context.
- Loading prepares resources.
- Opening a scene starts its Godot runtime.
- Closing stops it.

Scene discovery and launching are asynchronous. The language needs a readiness mechanism, so “open scene, then play animation” does not depend on an arbitrary delay.

`Scene.list` can default to the current project, and `Avatar.list` to the current scene, but explicit project/scene arguments should remain possible. Lists should return usable collections; posting them should be optional.

**Playback syntax**

Both avatar-oriented and clip-oriented entry points are useful, provided they call the same implementation. I prefer an avatar object over extending every Symbol with `.play`:

```supercollider
// Proposed API, not implemented:
~a = Bmc.avatar(\dancerA);

~p = ~a.play(
    \ishidomaru1,
    start: 1.25,
    end: 3.5,
    speed: 1,
    loop: false,
    bones: [\Hips, \Head]
);

~p.stop;
```

Named arguments are especially helpful here: a long sequence of positional numbers is difficult to read during performance.

Your `\avatarName.play(...)` shorthand is possible through a Symbol extension, but a symbol does not intrinsically identify an avatar rather than a clip or another resource. I would establish the object API first, then decide whether that convenience is worthwhile.

The proposed `loop = 0` needs clarification. I suggest:

- `loop: false` — play once.
- `loop: true` — repeat indefinitely.
- A separate `repeats:` option later if finite repetition is needed.

**A playback instance is important.** The same clip may run twice on one avatar, or on several avatars. Consequently:

- `player.stop` stops precisely one instance.
- `avatar.stop(clipName)` could stop all instances of that clip on that avatar.
- `avatar.stop` could stop all playback on that avatar.

The current player registry already supports named players, but its default player name can cause successive calls to replace one another. The new API must deliberately assign playback identities.

**Time segments and overlapping clips**

The agreed `ishidomaru1_1.25_3.5` notation fits well as a segment identifier. Keep its filename and endpoints separate internally.

There is one existing inconsistency to resolve: ScriptBrowser uses header timestamps directly, whereas `BmcClip.readScd` normalizes the first timestamp to zero. A segment must identify the same frames in both interfaces. I recommend retaining the original timestamp origin and using one shared endpoint-resolution method, including our nearest-timestamp snapping rule.

Also, distinguish **animation-data clips** from **executable snippet sequences**. Both can be scheduled, but arbitrary snippets may start sounds or other processes. Reverse playback, seeking, or stopping their scheduler cannot automatically reverse or undo those actions.

Bone selection is already substantially supported. I would call the parameter `bones`, with these meanings:

- Omitted or `\all`: control all bones.
- A list: control exactly those bones.
- Empty list: control none.

When clips overlap on one avatar, define precedence explicitly. The existing compositor gives newer playback sources priority over older ones on overlapping bones. That is a reasonable first rule; blending can be a later, explicit feature.

**Avatar movement and visibility**

`Avatar.goto(...)` is feasible, but I recommend grouping the coordinates:

```supercollider
// Proposed:
~a.goto(position: [x, y, z], rotation: [qx, qy, qz, qw]);
```

We need to specify coordinate space, units, quaternion order, and whether `goto` jumps immediately or interpolates over a duration.

More importantly, **stage placement and animated root motion should be separate**. The existing position modifier changes the hips position. For placing a whole performer on stage, I recommend a parent `Node3D` transform in Godot, with the animated avatar beneath it. Otherwise subsequent animation frames may overwrite a one-time pose adjustment. Godot supports both local and global transforms. [Node3D documentation](https://docs.godotengine.org/en/stable/classes/class_node3d.html)

Hiding and showing an avatar is straightforward through Godot visibility. We do need code inside the running Godot project to receive and apply the command. A small GDScript component or reusable addon is sufficient; a compiled plugin is unnecessary for this. Hiding should leave playback running unless explicitly requested otherwise. [Node3D visibility](https://docs.godotengine.org/en/stable/classes/class_node3d.html)

The bundled VMC receiver currently handles bone and facial-blend packets, not general scene commands. I recommend a separate scene-control OSC endpoint for visibility, placement, cameras, and objects, while retaining the existing VMC route for animation frames.

> [!noete] I agree with all of the above - with a reservation. I would like the api for the coder to be as simple and easy to remember as possible, so symbol play, Avatar/avatar, Clip/clip are still attractive.  I propose to proceed as you propose, and defer the option of creating these more straightorward classes and method names later. Bottom line: Proceed as you suggested - for now. 



**The additional features**

| Feature                           | Feasibility and suggested approach                                                                                                                                                                                                                                                                                                                                                     |
| --------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Camera movement                   | Straightforward: control a named `Camera3D` or its parent rig. Begin with position, rotation, look-at, and field of view; add timed transitions afterward. [Camera3D](https://docs.godotengine.org/en/stable/classes/class_camera3d.html)                                                                                                                                              |
| Floor dimensions, color, position | Straightforward for a designated floor node. Define whether resizing changes only its appearance or also its collision shape. Use a separate material instance when changing one object’s color.                                                                                                                                                                                       |
| Stage objects                     | Practical: register reusable object scenes, instantiate them by name, and return an instance handle for subsequent movement/removal. Godot directly supports scene instantiation. [PackedScene](https://docs.godotengine.org/en/stable/classes/class_packedscene.html)                                                                                                                 |
| Stage background                  | Straightforward for a solid color or sky/environment. Image and video backgrounds need separate representations. [Environment](https://docs.godotengine.org/en/stable/classes/class_environment.html)                                                                                                                                                                                  |
| Transparent figure overlay        | Feasible, but “overlay” needs definition: a translucent avatar in the 3D scene, a ghost of an earlier pose, or a figure always drawn over the image are different implementations. Transparency can introduce sorting artifacts and rendering costs. [GeometryInstance3D](https://docs.godotengine.org/en/stable/classes/class_geometryinstance3d.html)                                |
| Video playback                    | Feasible, including video on a surface inside the 3D environment. Godot’s built-in format is Ogg Theora; other formats require extensions. Accurate seeking, variable speed, reverse playback, and synchronization need a separate investigation before promising clip-like controls. [Playing videos](https://docs.godotengine.org/en/stable/tutorials/animation/playing_videos.html) |

For the first implementation, I would prioritize project/scene selection, avatar lookup, segment playback, named players, stopping, speed, looping, and bone selection. Then add the Godot command receiver with avatar placement/visibility and camera control.

The main decisions to settle first are **playback identity, overlap precedence, timestamp origin, stage coordinates, and scene readiness**. Once those are clear, the short live-coding syntax can remain simple without concealing ambiguous behavior.

> [!question] could you clarify each of the above, mention classes and give examples so that I understand. 

---
