# ScriptBrowser

After recompiling the SuperCollider class library, open:

```supercollider
Bmc.scriptBrowser;
```

The browser starts at `Bmc.scriptDirectory` (`Bmc.dataFolder +/+ "Scripts"`). The left list shows the current folder’s subfolders and `.scd` files, with folders first and a trailing `/`. The editable current path appears above the lists. Press Return to make the entered directory the temporary browser root, or click **Root:** to select a folder. Invalid paths show an error panel and restore the previous path. These changes apply only to this browser window. Selecting a folder lists its subfolders and `.scd` files on the right. Selecting a file displays its full source below; selection does not run it. **RUN** plays the selected timestamped range. **Refresh** rescans folders and files. The code view supports editing, snippet selection, evaluation, and saving (see below).

Each snippet must be independently valid SuperCollider code. RUN schedules snippets from their numeric header timestamps. Execution preserves `thisProcess.nowExecutingPath` for relative file loads. Compilation/runtime errors are reported in the Post window and browser status. Stopping playback or closing the browser cancels pending snippets. Routines or synths already started by a snippet may still be running. Use the script's own cleanup or SC's standard stop command.

Navigation buttons beside **Current folder contents**:

- **Return** enters a folder selected in either list. On a script it does nothing.
- **>** enters the folder selected in the left list.
- **^** goes up one level and reselects the folder you came from, stopping at the browser root.
- **TOP** returns to the most recently chosen browser root (initially `Scripts`, or the folder supplied when opening).
- **RUN** plays the selected time range; during playback it becomes **STOP**.

Files directly in the current folder appear in the left list; no `.` row is needed. Select a child folder to browse its contents on the right, then press **Return** or **>** to enter it. `VariousScripts` and any other categories are discovered automatically.

An optional folder can be supplied:

```supercollider
Bmc.scriptBrowser("/path/to/scripts");
```

The standard layout is:

```text
BuMoChiAssets/Scripts/
├── AnimationScripts/
├── Scores/
├── SoundScripts/
└── VariousScripts/
```

`Bmc.animationScriptDirectory`, `Bmc.scoreDirectory`, and `Bmc.soundScriptDirectory` now point inside `Scripts`. Other subfolders and files directly in `Scripts` are supported. For other existing asset libraries, move the three old top-level folders into `Scripts` before using them. Folder creation does not automatically move or merge existing files; resolve any same-name destination conflicts first.

## Snippet editing and single-frame preview

The code area is editable. A 150-pixel list beside it shows snippet headers.
A line starting with `//:` begins a snippet, including `//:` by itself. Leading
spaces do not count. Text before the first marker is available as **Preamble**;
a file with no markers is **Whole file**. Selecting a header scrolls to and
highlights that snippet without executing it. The list updates as you edit.

- **Shift-Enter in the snippet list:** evaluate the selected snippet once.
- **Shift-Enter in the text editor:** evaluate the snippet at the cursor.
  Ordinary Enter inserts a newline in the editor and does not evaluate snippets.
- **Save:** write the full edited file. `Save *` indicates unsaved changes.
  Save before navigating away or closing; external disk changes are detected.
- **RUN:** evaluate the selected timestamped range in sequence.

Both Shift-Enter and RUN examine each returned value. An Array whose first
item is the symbol `'/bunraku/vmc/frame'` or string `"/bunraku/vmc/frame"` is
validated as a Bunraku frame and sent once, unchanged, to the local encoder/decoder
bridge at `Bmc.decoderPort`. Other results are neither sent nor posted. Snippets
can therefore perform sound generation or other local actions alongside frames.
Malformed matching frame messages report an error (and stop timed playback).

Automatic sending uses an address allowlist, currently containing only
`/bunraku/vmc/frame`. It preserves any destination encoded in the array; the
active-scene port menu does not override it. Local evaluation and automatic
sending do not require an active-scene target in that menu. Future commands and
per-command destinations can be added separately.

Return an OSC array, rather than a `BmcFrame` object, to request automatic sending:

```supercollider
//: Preview frame 120
BmcFrame.fromOSC(~clip.frameAt(120)).asOSCMessage;
```

To encode an explicit target, use `.withTargetPort(39540).asOSCMessage`.
Returning a `BmcFrame` object by itself does not send it. Explicit posting or
sending inside snippet code still takes effect independently of the browser.

## Time range selection

The horizontal range slider above the code replaces the **Script text** label.
Its two number boxes show the beginning and ending times in seconds, from left
to right. Drag the range handles or edit the numbers to select a span; both ends
snap to the nearest snippet timestamp and the corresponding code is highlighted.
For ranges longer than 16,384 characters, the editor highlights only the beginning
(up to the first snippet or 16,384 characters). The status line identifies this
preview; the slider and number boxes retain the complete selected time range.
This avoids long pauses caused by Qt walking through a large text selection.
The ending time is the timestamp of the last included snippet. Snippets sharing
a boundary timestamp are all included.

Times come from numeric headers such as `//:--[1.25]` or `//:[1.25]`.
Files without timestamps, or with timestamps out of order, disable the controls.
A file with only one distinct timestamp has fixed endpoints. Range selection alone does not execute code. Press **RUN** to play the selected
range, including both endpoints. The first snippet runs immediately; successive
snippets run at the offsets given by their timestamps. Equal timestamps execute
in file order without an added delay. Preamble code outside the range is not run.
Every snippet inside the range must have a numeric timestamp.

Playback snapshots the edited source and range when RUN is pressed. Later edits
or range changes apply to the next run. **STOP**, Cmd-period, changing files,
refreshing the browser, or closing its window cancels pending evaluations.
Compilation or execution errors also stop playback. RUN applies the same automatic OSC-array dispatch as Shift-Enter to every result.

Scheduling uses elapsed seconds and avoids accumulating evaluation time into
successive delays. It runs on AppClock, so expensive snippet code or GUI activity
can delay execution; this is not a sample-accurate scheduler.

A five-pixel vertical progress track sits immediately to the left of the snippet
list. Its yellow marker moves from top (first timestamp) to bottom (last timestamp)
across the full file duration, even when playing only a selected range. It updates
on snippet selection, cursor navigation, range navigation, and each played snippet.
Playback updates only the marker, without scrolling the editor. Stopping leaves
the marker at the last played snippet. Untimestamped snippets have no marker;
a file with one distinct timestamp places its marker at the top.

## Combined CodingWindow

```supercollider
Bmc.codingWindow;
// Or: CodingWindow("/path/to/scripts");
```

CodingWindow combines the Asset Editor's pipeline, project, scene and target
controls with the entire ScriptBrowser and a three-line live-code editor below. The upper pipeline and scene controls
share one compact row.
Godot Project, Scene and Root node share one read-only details line. The window
opens larger, capped to the available screen size. The standalone windows remain
available.

Select a scene target in the upper panel to route subsequent automatically sent
frames to that target's VMC port. The bridge input remains `Bmc.decoderPort`;
the selected target is encoded into a copy of each outgoing frame, overriding
any previous route without modifying the returned array. The browser's port menu
shows the selected target. Frames require a selected target with a valid port;
ordinary local code can still execute without one.

Enter inserts a newline in the live-code editor. Shift-Enter evaluates all its contents using the same
conditional OSC dispatch as snippet playback. Live text is not saved into the
browsed file. Closing the combined window retains the browser's unsaved-file
protection and stops its playback and panel update routines.
