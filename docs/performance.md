# Performance

## Results

Laptop with a Ryzen 7 5700U and its integrated graphics, 14 GB of memory, Arch Linux, Mesa 26.3.1. Both versions play the same new world at 1920x1080 with render distance 12, no frame limit and a 2 GB heap. Each figure is the median of three runs that alternate between the versions, with nothing else going on.

With the default settings:

| | Original | With the mod | |
|---|---:|---:|---:|
| New world until every chunk in view is drawn | 44.4 s | 5.3 s | 8× faster |
| Teleport to new terrain until every chunk is drawn | 52.7 s | 1.8 s | 29× faster |
| Frame rate standing, turning around once | 175 | 575 | 3.3× |
| Frame rate flying at 40 blocks per second into new terrain | 144 | 460 | 3.2× |
| Part of the view that is missing during that flight | 32 % | 0.4 % | |

The version before the changes for smoother frames, of 22 December 2026, filled a new world in 4.1 s in the same session, but at 25 frames per second instead of 85.

With Halplibe, Legacy UI, Mod Menu, gamma 152 %, some colour correction and heat haze, measured before the changes for smoother frames:

| | Original | With the mod | |
|---|---:|---:|---:|
| New world until every chunk in view is drawn | 45.5 s | 3.6 s | 13× faster |
| Teleport to new terrain until every chunk is drawn | 52.7 s | 1.7 s | 32× faster |
| Frame rate standing, turning around once | 186 | 573 | 3.1× |
| Frame rate flying at 40 blocks per second into new terrain | 163 | 516 | 3.2× |

The original was only timed once for the teleport, in an earlier session. Runs differ by about 10 %. In some other sessions the original ran at only about 135 frames per second while standing. One of the three runs in the first table was like that, with 122, and the median leaves it out.

The slowest hundredth of the frames while standing goes from 65 to 134 frames per second. These are mostly the 20 frames per second that also run a tick, so they improve less than the average.

### Render distance 24 with GameMode

A new world at render distance 24, started with GameMode and `amd_performance_level=auto`. Median of three runs each, alternating between the mod before and after the changes for smoother frames of 22 December 2026:

| | Before | After |
|---|---:|---:|
| Frame rate while the view fills | 22 | 113 |
| Slowest hundredth of those frames | 3.5 | 14 |
| Share of that time spent in frames longer than 16.7 ms | 81 % | 27 % |
| New world until every chunk in view is drawn | 11.0 s | 14.9 s |
| Frame rate standing, turning around once | 275 | 282 |
| Frame rate flying at 40 blocks per second into new terrain | 205 | 235 |
| Share of time in frames longer than 16.7 ms, flying | 10 % | 5 % |
| Part of the view that is missing during that flight | 0.1 % | 0.1 % |

The second and third figure before the changes are from two runs.

The next changes, of 23 December 2026, are about the slowest frames. Again the median of three alternating runs, each started once the case had cooled to the same temperature, with one more teleport to new terrain. The first column is the version from the second column above:

| | Before | After |
|---|---:|---:|
| Frame rate standing, turning around once | 478 | 466 |
| Slowest hundredth of those frames | 116 | 224 |
| Slowest twentieth | 163 | 273 |
| Frame rate flying at 40 blocks per second into new terrain | 326 | 350 |
| Slowest hundredth | 62 | 117 |
| Slowest twentieth | 88 | 172 |
| Frame rate while the view of a new world fills | 112 | 115 |
| Slowest hundredth | 13.6 | 9.1 |
| Slowest twentieth | 30 | 29 |
| Share of that time in frames longer than 16.7 ms | 24 % | 16 % |
| New world until every chunk in view is drawn | 11.3 s | 9.8 s |
| Frame rate after a teleport while the view fills | 144 | 138 |
| Slowest hundredth | 21 | 15 |
| Slowest twentieth | 40 | 31 |
| Time in frames longer than 16.7 ms after a teleport | 2.0 s | 1.4 s |
| Teleport until every chunk is drawn | 10.6 s | 5.8 s |

The average barely changed with these, because the graphics processor mostly sets it here. After a teleport the lows are worse although less time goes to long frames: about as many of them, mostly garbage collection and the first few frames, now fall into half the time.

Then the average again, later on 23 December 2026. Median of three alternating runs each. The first column is the version before these changes, which already has more than the second column above:

| | Before | After |
|---|---:|---:|
| Frame rate standing, turning around once | 414 | 546 |
| Slowest hundredth of those frames | 159 | 268 |
| Slowest twentieth | 202 | 314 |
| Frame rate flying at 40 blocks per second into new terrain | 372 | 412 |
| Slowest hundredth | 135 | 161 |
| Longest frame in that flight | 15.3 ms | 9.7 ms |
| Frame rate while the view of a new world fills | 190 | 198 |
| Slowest hundredth | 72 | 77 |
| New world until every chunk in view is drawn | 8.4 s | 7.5 s |
| Frame rate after a teleport while the view fills | 205 | 201 |
| Slowest hundredth | 58 | 71 |
| Longest frame after a teleport | 29.8 ms | 18.7 ms |
| Teleport until every chunk is drawn | 8.4 s | 5.7 s |

While a new world fills there is little difference: one of the three new runs took 8.8 s, had a slowest hundredth of 66, and the longest frame of all six with 26.3 ms.

**Do not set `amd_performance_level=high` on a laptop like this one.** The processor and its graphics share one power budget. With the graphics clock held at its maximum the cores run much slower, and an earlier build of the new version needed 24 s for the same view and drew 206 frames per second while standing.

**The higher frame rate needs Vulkan.** With OpenGL the chunks are as fast, but this laptop draws 191 frames per second instead of 188 while standing and 151 instead of 160 while flying, now with the complete view. Without a discrete graphics card, the graphics processor is what limits the frame rate here. With a faster one the processor will, and the factor will be a different one.

### Why the average does not double again

At render distance 24 a frame keeps the graphics processor busy for about 2 ms while standing. Solid terrain takes 1.5 ms of that, water 0.2 ms, the sky 0.1 ms and the interface 0.1 ms.

This laptop's processor and graphics share memory that copies 22.5 GB/s in a test on the processor. Twice the 480 frames per second of that time, about 960, would leave some 23 MB per frame for everything. One colour and one depth value per pixel at 1920x1080 are 16.6 MB before compression. A smaller picture does not reach it either: single runs with the profiler on drew 583 frames per second at 960x540 and 785 at 320x180.

Tried and taken out again on 23 December 2026, each compared within one run:

| Idea | Result |
|---|---|
| Test every face on the graphics card against a depth pyramid, and draw only those that show | 63,000 solid faces instead of 155,000, but terrain took 1.8 ms instead of 1.5 ms. Reading the depth and testing cost more than was saved, and the order from front to back was lost. |
| Join neighbouring faces of whole blocks with the same light | Smooth light differs almost everywhere. Few faces in such a view are whole blocks, and most of those cannot be joined. |
| One flat colour instead of the shader for faces without holes, as a lower bound | 0.12 ms less |
| Discard holes in leaves before reading the other textures | No difference |
| Ask only every eighth frame whether visible water still shows | 0.02 to 0.03 ms less, not worth it |

## How it works

**Chunks.** The original generates, decorates and lights chunks on the game thread, one after the other. Here all cores do that. Each worker holds the 3x3 columns that a decorator may write to, and runs the game's own generators on them. A column is lit once, when nothing can write near it any more. The game thread only links finished columns into the world, for at most 2 ms per frame. Terrain noise, caves and surfaces have faster versions that give the same blocks.

**Smooth frames.** While you play, the number of workers follows the time that the game thread needs per frame. With graphics on the same chip that includes waiting for them, because busy cores take their power. Above 5.5 ms some workers rest, down to one, and with short frames they come back. Loading screens use all of them. Animated textures are redrawn over the frames of a tick instead of all in one. The buffer for terrain on the graphics card gets its size from the render distance, and another thread allocates it.

**Ticks.** The original does a whole tick, 20 times per second, within one frame. In single player only the start of a tick does here, up to where you have moved. The rest is done in pieces between the frames that follow. It is the same code in the same order, one step at a time, and it is always finished before the next tick or a save. After a long frame the original does every tick that it missed in the next one. Here one begins per frame until the world has caught up. If a tick needs a column that is not finished, frames go on while it waits, and what only draws does without. After a teleport none begins before the columns around you are there. Creatures and particles that a tick has not come to yet go on moving as they did in the last one, until it does.

**Even motion.** On a busy computer a tick can end after the next one was due. The camera used to stand still until then and leap afterwards, which looks like a stutter however short the frames are. Now it goes on as the last tick moved you: while you fly for up to three ticks, and otherwise for up to 0.22 blocks, so that it cannot look into a wall. The pieces of a tick may also take up to half of a frame, so that it still ends in time when there are few frames. The original measures the time between frames in whole milliseconds, which is two or three of them at 400 frames per second. Here it is exact, and the camera is where it belongs when the frame is drawn, not when it began. With vsync it is where it belongs when the screen shows the frame. In flights of 15 seconds at render distance 24, with other programs keeping about 12 of the 16 threads busy, both versions drew about 55 frames per second. The longest time that the camera stood still went from 108 to 33 and 50 ms, and its largest leap from 111 and 150 to 7 and 8 ms. On a quiet computer there is little difference between the two.

**Pipelines.** A graphics driver takes about 4 ms for each new combination of shader and settings, even if it has it on disk. The first name tag, bow or message in view used to hold up a frame for that. The mod now remembers which combinations were needed, and has them made while a world opens. The first session with a new version still meets them in play.

**Garbage collection.** Java copies new objects that are still in use whenever it collects garbage, and the game stands still for that. Nearly all of what it copied were new columns: their blocks, light and biomes, and the objects around them. All of that is now used again once a column has left memory, been saved, and nobody can know it any more. The first ones are made on the title screen, up to 30 % of the heap.

**The first frames.** Java loads and compiles the code for a frame when it first needs it, so the first frames of a world take many times as long as the others. They are drawn while the loading screen is still up. It goes once no frame has taken longer than 16 ms for a quarter of a second, and after 1.5 s at the latest. The world already runs meanwhile.

**Meshes.** All cores build them from the live world, nearest first. A section goes to the graphics card as 8 or 16 bytes per face instead of 168. Blocks that you place or break near you are still in the next frame. On the title screen the mod builds a few columns in memory, so that Java has compiled this code before you open a world. It also reads the classes that a world uses there, or the first drop of lava or creature of a kind would hold up a tick.

**What gets drawn.** Everything in view that shows at least one pixel, as in the original. The graphics card tests the boxes of sections against the finished foreground, in the same frame, hidden ones in groups of up to eight. A search takes a whole column of sections at a time, as one bit each, because a processor that has to guess at every section guesses wrong too often. Water is tested in the same way. Faces that point away from you are skipped by the section. Faces without holes in their picture are drawn first and without testing for holes, so that they cover more of what lies behind.

**Vulkan.** It replaces the game's OpenGL calls underneath its own rendering code, so textures, models, menus and texture packs go the same way as before. A second thread records the commands. Terrain and clouds are drawn with fewer passes. Colour correction and gamma are the game's own passes, and are left out only where they would not change anything. The sky comes after the terrain that covers it. If frames take less than 3 ms, the game may run up to three frames ahead of the graphics card, so that a tick does not leave it idle. With longer frames, or with vsync, it is one.

**Saves.** Workers read saved chunks. Changed ones are compressed and written in the background, which goes on after you have left for the title screen. The format is the original one.

## Compared with the original

Two runs of the original with the same seed already differ in where trees, ores and lakes end up, because decoration depends on the order in which chunks are generated. The same is true here. Terrain, caves and biomes only depend on the seed.

- **Light at lava.** The original leaves some places at lava lakes dark until something changes there. The mod now follows the original's light queue for these lakes, so they stay dark here too. On one seed the result was as close to the original as two runs of the original are to each other: 2 blocks apart in 123 columns. On another the original's runs were 36 blocks apart and the mod 55 to 81. Most of that is one lake of 50 blocks that the original lit in all four runs and the mod does not.
- **Gaps between blocks.** A gap of a single pixel shows the cave behind it, as in the original.
- **Colours.** At every gamma, colours go through the game's own passes. The terrain shader is not the game's own but computes the same: in still pictures, at most 2 % of pixels differ from the game's shader by one step of 255, and 0.05 % by eight or more, mostly at the edges of blocks.

## Limits

- The title screen uses half of the workers for several seconds after the start. The longer you stay there, the smoother the first world loads.
- While a new view fills up, frames are longer. In three runs at render distance 24 the longest took 26 ms in a new world and 19 ms after a teleport.
- When Java collects garbage, every 2 to 11 seconds in a measured run at render distance 24, the game stands still for 5 to 14 ms.
- On a server, a tick is still done within one frame.
- If other programs keep all cores busy, frames still take longer.

## Measuring

`python3 bench.py stock build/libs/bta-optimisations-0.2.0.jar` measures both versions on an invisible desktop, with new worlds in a temporary directory. It does not touch your instances.

- Add `:gl` or `:vk` to a jar to choose the renderer.
- `--rd`, `--size`, `--still`, `--fly`, `--jumps` and `--speed` change the course. `--option name=value` changes a game option, and `--legacy` adds the three mods from above.
- `fill` and `jump` are the seconds until all sections in range are drawn. `still` and `fly` are frame rates. `low1` and `low5` are the frame rate of the slowest hundredth and twentieth, and `holes` the missing part of the view.
- `--glide 15` flies for 15 seconds with the forward key held, so that ticks move the player as in play. `--fly` places the camera by the clock and cannot see it stand still. `judder` is how unevenly the camera moves from one refresh of a screen with `--hz 120` to the next, as a part of the usual distance. `still` is the part of the refreshes in which it does not move, `stuck` the longest time that it does not, and `slip` the largest step between two frames that does not fit the time between them.
- `--vsync` turns vsync on, `--settings FILE` plays with somebody's `options.txt`, and `--caches DIR` keeps what the mod and the driver have on disk between runs. Without it every run is a first session. `--load 12` keeps 12 threads of another program busy meanwhile, with a tenth of the priority.
- `--reopen 3` also quits to the title and opens the world again three times. It follows 121 columns through the save, and fails if a block, entity or block entity is not the same in the reopened world. `--hurry` quits from terrain that is still being prepared. The line `since then` counts what the reopened world has changed by itself, for example gravel that was falling when it closed. The original game does that too.
- `--warm 20` is the least number of seconds that loading takes, so that Java has compiled as much for a version that loads faster. `--parts` prints what the game thread did in the slowest frames, and `--stacks` also where it was during frames above 8 ms. `--heap-use` prints what fills the heap. `veil` is the time that the first frames were drawn behind the loading screen, and `fill` begins after it.
- A laptop that has been busy for long may lower its own power limit, and then everything takes twice as long. Let it cool down to the same temperature before each run.
- Runs wait for each other. `--shared` allows several at once, which is only good for checks and not for figures.
