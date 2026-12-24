# Settings

The mod works without any settings. It never changes your graphics, distance, tick rate or save options.

## Settings file

The first start writes `config/btaoptimisations.properties`. Restart the game after a change.

| Setting | Values | Effect |
|---|---|---|
| `renderer` | `auto`, `vulkan`, `opengl` | `auto` uses Vulkan if the graphics driver and the other mods allow it, and OpenGL otherwise. |
| `world` | `auto`, `on`, `off` | Loads, generates, decorates and lights chunks on all cores. `auto` turns it off if another mod changes world generation or chunk storage. |
| `meshes` | `auto`, `on`, `off` | Builds chunk meshes on all cores. `auto` turns it off if another mod changes terrain rendering. Vulkan needs it. |

Any line `name=value` in that file does the same as the Java argument `-Dbtaopt.name=value`. The Java argument wins.

## What the log says

The game log has one line that tells you what is active:

```
[BTA Optimisations] Renderer: Vulkan. Chunks on all cores: on. Meshes on all cores: on. Examined 3 other mods
```

If something is off, that line or the one before it says why and names the mod responsible.

If the game dies twice before Vulkan shows a picture, the third start uses OpenGL. Delete `config/btaoptimisations.vulkan-starting` to try Vulkan again.

## Finding the cause of a problem

Turn things off one at a time, in this order: `renderer=opengl`, `meshes=off`, `world=off`. If the problem remains, take the mod out.

These are smaller switches for development. All of them are off by default.

| Java argument | Effect |
|---|---|
| `-Dbtaopt.disable.NAME=true` | Leave out one patch, for example `FontInitMixin`. Patches that need each other go together. |
| `-Dbtaopt.caves=fast` | Leave out sections behind solid ground before the graphics card tests them. A gap of a single pixel between blocks can then show the sky instead of a cave. In flight at render distance 24, 282 frames per second instead of 248. |
| `-Dbtaopt.disable.occlusion=true` | With `caves=fast`, draw sections behind walls. |
| `-Dbtaopt.disable.probes=true` | Do not ask the GPU which sections are hidden. |
| `-Dbtaopt.disable.ground=true`, `-Dbtaopt.disable.neutralPost=true` | Use BTA's own terrain shader or its general post shaders in Vulkan. |
| `-Dbtaopt.colours=fast` | Apply colour correction and gamma in fewer passes. Colours can then be off by one or two of 255 steps. In the same flight with the highest gamma, 266 instead of 248. |
| `-Dbtaopt.disable.curve=true` | With `colours=fast`, apply gamma in BTA's separate pass at the end instead of in every shader. |
| `-Dbtaopt.greedy=true` | Join neighbouring faces with the same light. Fewer faces, but some pixels at the edges of blocks differ from the original. |
| `-Dbtaopt.disable.frameFlight=true` | Submit and present Vulkan frames on the game thread. In single player that is so anyway, unless `slices` is disabled. |
| `-Dbtaopt.disable.slices=true` | Do each tick within one frame, as the original does. |
| `-Dbtaopt.slices.done=0.85` | How far into the time of a tick its work should be done. |
| `-Dbtaopt.disable.recorder=true` | Record all Vulkan commands on the game thread. |
| `-Dbtaopt.disable.shaderCache=true` | Compile Vulkan shaders at every start. |
| `-Dbtaopt.disable.recipes=true` | Do not remember which Vulkan pipelines were needed. |
| `-Dbtaopt.disable.sharedLight=true` | Give every section its own page of light. |
| `-Dbtaopt.disable.detach=true` | Wait for all chunks to be written when you quit to the title. |
| `-Dbtaopt.workers=N` | Largest number of worker threads. |
| `-Dbtaopt.frameMicros=5500` | Time that the game thread works per frame, or waits for integrated graphics, above which fewer workers run. A higher value loads faster and less smoothly. |
| `-Dbtaopt.leastWorkers=N` | Workers that always run. The default is 1. A higher value loads faster and less smoothly. |
| `-Dbtaopt.nice=N` | How far the workers stand back behind the game thread on Linux, from 0 to 19. The default is 10. |
| `-Dbtaopt.rehearsal=0` | Do not warm up on the title screen. |
| `-Dbtaopt.disable.classes=true` | Do not read the classes that a world uses while the title screen is up. |
| `-Dbtaopt.disable.stock=true` | Let Java collect the block and light arrays of old columns instead of using them again. |
| `-Dbtaopt.veilMillis=1500` | Longest time that the loading screen stays up while the first frames of a world are drawn. 0 shows them. |
| `-Dbtaopt.columnBytes=66000` | Memory for terrain on the graphics card to start with, per column in view. |
| `-Dbtaopt.disable.apart=true` | On AMD graphics that share the main memory, do not allocate large buffers in a way that keeps them from holding up the driver. |
| `-Dbtaopt.meshMicros=1500`, `-Dbtaopt.editMicros=4000`, `-Dbtaopt.publishMicros=2000` | Time per frame for showing new meshes, for edits near you, and for adding new columns. |
| `-Dbtaopt.trace=true` | Print the state of the chunk pipeline every second, and the patches that are not applied. |
| `-Dbtaopt.audit=true` | Check nearly everything against BTA's own code while playing. Very slow. |
| `-Dbtaopt.vkProfile=true` | Measure GPU and submission times. |
