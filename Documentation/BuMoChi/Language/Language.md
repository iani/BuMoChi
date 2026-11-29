# Language

Should we have a class Godot? Probably not.


# Project

##  list known projects
Project.list; //

## Load a project

Load Project \projectName 

Project(\projectName);
or
Project.load(\projectName)

# Scene 

## List known scenes
Scene.list;

## Load a scene

Load scene named \sceneName:

Scene(\sceneName);
or
Scene.load(\sceneName);

# Avatar

## ; List known avatars
Avatar.list

## Move an avatar

Move entire figure of \avatarName to position x, y, z and rotation  qx, qy, qz, qw.
Avatar.goto(\avatarName, x, y, z, qx, qy, qz, qw)

## Play a clip on an avatar.

Note: Playing a clip is also possible via class Clip.  Playing a clip directly in a named avatar is a useful shortcut:

\avatarName.play(\clipName, startTime = 0, endTime, speed = 1, loop = 0, [array of controlled ponts]);)

endTime defaults to the full duration of the clip. 

 [array of controlled ponts] is optional. If none given, then all points are controlled.
 Example: 
 ['Hips', 'Head'] // control hips and head only. 

# Hiding and showing avatars:

Question to ChatGPT: Is it possible to hide or show an avatar by osc command? Do we need to create or load a plugin, and define a command, in Godot for this?

# Clip 

## List known clips
Clip.list; //

## Play a clip
Clip.play(\clipName, \avatarName, startTime, endTime, speed = 1, loop = 0, [array of controlled ponts]);

 [array of controlled ponts] is optional. If none given, then all points are controlled.
 Example: 
 ['Hips', 'Head'] // control hips and head only. 

## Stop playing a clip
Clip.stop(\clipName, \avatarName)

or

\avatarName.stop(\clipName); 

\clipName is optional.  If none given, then all clips playing on this avatar stop.

# Further Features to Implement

These features I do not know how to implement. I am requesting from ChatGPT to give me an analysis of what is feasible and practical, and how. 

## Camera

Move the camera 

## Floor

Change floor dimensions, color, position 



## Stage objects 

Add an inamimate object from an already loaded library of object at a given position 

## Stage background


## Transparent figure overlay

## Video playback

Play a video inside the godot rendered environment. 

