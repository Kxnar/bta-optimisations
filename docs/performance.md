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

**Do not set `amd_performance_level=high` on a laptop like this one.** The processor and its graphics share one power budget. With the graphics clock held at its maximum the cores run much slower, and an earlier build of the new version needed 24 s for the same view and drew 206 frames per second while standing.

**The higher frame rate needs Vulkan.** With OpenGL the chunks are as fast, but this laptop draws 191 frames per second instead of 188 while standing and 151 instead of 160 while flying, now with the complete view. Without a discrete graphics card, the graphics processor is what limits the frame rate here. With a faster one the processor will, and the factor will be a different one.

## How it works

**Chunks.** The original generates, decorates and lights chunks on the game thread, one after the other. Here all cores do that. Each worker holds the 3x3 columns that a decorator may write to, and runs the game's own generators on them. A column is lit once, when nothing can write near it any more. The game thread only links finished columns into the world, for at most 2 ms per frame. Terrain noise, caves and surfaces have faster versions that give the same blocks.

**Smooth frames.** While you play, the number of workers follows the time that the game thread needs per frame. With graphics on the same chip that includes waiting for them, because busy cores take their power. Above 7 ms some workers rest, down to one, and with short frames they come back. Loading screens use all of them. Animated textures are redrawn over the frames of a tick instead of all in one. When terrain needs a larger buffer on the graphics card, another thread allocates it ahead of time.

**Meshes.** All cores build them from the live world, nearest first. A section goes to the graphics card as 8 or 16 bytes per face instead of 168. Blocks that you place or break near you are still in the next frame. On the title screen the mod builds a few columns in memory, so that Java has compiled this code before you open a world.

**What gets drawn.** A search from the camera through open space leaves out sections behind solid ground. The graphics card then tests the boxes of those that remain against the finished foreground. Faces that point away from you are skipped by the section.

**Vulkan.** It replaces the game's OpenGL calls underneath its own rendering code, so textures, models, menus and texture packs go the same way as before. A second thread records the commands. Terrain, clouds, colour correction and gamma are drawn with fewer passes and the same result. The sky comes after the terrain that covers it. If frames take less than 3 ms, the game may run up to three frames ahead of the graphics card, so that a tick does not leave it idle. With longer frames, or with vsync, it is one.

**Saves.** Workers read saved chunks. Changed ones are compressed and written in the background, which goes on after you have left for the title screen. The format is the original one.

## What differs from the original

- Decoration depends on the order in which chunks are generated. That already differs between two runs of the original with the same seed, and it does here. Terrain, caves and biomes only depend on the seed.
- The original sometimes leaves places near lava dark until something changes there. Here they are lit from the start.
- Between two blocks there can be a gap of a single pixel. The original may show a cave behind it, and this shows the sky.
- With a gamma other than 100 % colours can be off by one or two of 255 steps.

## Limits

- The title screen uses half of the workers for several seconds after the start. The longer you stay there, the smoother the first world loads.
- While a new view fills up, frames are longer. Most of the long ones also run a tick. In the first second or two of a world single frames take up to about 0.4 s, while Java compiles the code it needs.
- With a gamma other than 100 %, menus, rain, auroras and rainbows need one more pass over the image. That costs a tenth to a fifth of the frame rate.
- Bloom, FXAA, a render scale other than 100 % and strong heat haze go through the game's own shaders, at their usual cost.
- With Vulkan, up to 128 MB of memory hold the data of the frames on their way.

## Measuring

`python3 bench.py stock build/libs/bta-optimisations-0.1.0.jar` measures both versions on an invisible desktop, with new worlds in a temporary directory. It does not touch your instances.

- Add `:gl` or `:vk` to a jar to choose the renderer.
- `--rd`, `--size`, `--still`, `--fly`, `--jumps` and `--speed` change the course. `--option name=value` changes a game option, and `--legacy` adds the three mods from above.
- `fill` and `jump` are the seconds until all sections in range are drawn. `still` and `fly` are frame rates. `low1` is the frame rate of the slowest hundredth, and `holes` the missing part of the view.
- `--reopen 3` also quits to the title and opens the world again three times. It follows 121 columns through the save, and fails if a block, entity or block entity is not the same in the reopened world. `--hurry` quits from terrain that is still being prepared. The line `since then` counts what the reopened world has changed by itself, for example gravel that was falling when it closed. The original game does that too.
- Runs wait for each other. `--shared` allows several at once, which is only good for checks and not for figures.
