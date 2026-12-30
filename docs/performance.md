# Benchmarks

## Test setup

- **Hardware** — Ryzen 7 5700U, integrated Radeon graphics, 14 GB RAM
- **Software** — Arch Linux, Mesa 26.3.1, BTA 8.0.1
- **Video** — 1920 × 1080, 12 chunks, uncapped FPS
- **JVM** — 2 GB heap
- **Method** — Same seed in a fresh world each run. Median of three runs per build, alternating builds unless noted.

The tables up to 23 December 2026 predate the [exact rendering changes](#24-december-2026), which lower FPS in some scenes.

## Stock BTA vs BTA Optimisations

| Metric | Stock BTA | Mod (Vulkan) |
|---|---:|---:|
| New world, time to full view | 44.4 s | 5.3 s |
| Teleport to new terrain, time to full view | 52.7 s | 1.8 s |
| Stationary, one full rotation | 175 FPS | 575 FPS |
| Flying into new terrain at 40 blocks/s | 144 FPS | 460 FPS |
| Missing chunk sections during flight | 32% | 0.4% |

Full view means every chunk section in render distance has been drawn. The new-world timer starts when the loading screen closes. The stock teleport time comes from a single earlier run. Stock FPS varied between runs, dropping to 122 FPS in one stationary test.

**OpenGL** retained the chunk loading improvements. In a separate comparison, stationary FPS went from 188 to 191 and flight FPS from 160 to 151, with the full view rendered.

<details>
<summary>HalpLibe, Legacy UI and Mod Menu</summary>

These runs used an earlier build, before the 22 December 2026 frame pacing changes, with 152% gamma, colour correction and heat haze enabled.

| Metric | Stock BTA + mods | BTA Optimisations + mods |
|---|---:|---:|
| New world, time to full view | 45.5 s | 3.6 s |
| Teleport, time to full view | 52.7 s | 1.7 s |
| Stationary | 186 FPS | 573 FPS |
| Flying | 163 FPS | 516 FPS |

The stock teleport time is the same single run used above.

</details>

## Frame pacing at 24 chunks

These tests compare successive development builds of BTA Optimisations. Each pair was measured separately with GameMode and `amd_performance_level=auto`. Compare results within each pair.

### 22 December 2026

The frame pacing changes increased average FPS during initial loading from 22 to 113. Filling the view took 3.9 seconds longer.

| Metric | Before | After |
|---|---:|---:|
| New world, average FPS | 22 | 113 |
| New world, 1% low FPS | 3.5 | 14 |
| New world, time in frames over 16.7 ms | 81% | 27% |
| New world, time to full view | 11.0 s | 14.9 s |
| Stationary FPS | 275 | 282 |
| Flight FPS | 205 | 235 |
| Flight time in frames over 16.7 ms | 10% | 5% |
| Missing chunk sections during flight | 0.1% | 0.1% |

The baseline 1% low and time over 16.7 ms during initial loading each use two runs.

### 23 December 2026

Each cell shows before → after. The first set of changes improved stationary and flight lows. After a teleport, the 1% low dropped from 21 to 15 FPS, while total time in frames over 16.7 ms fell from 2.0 to 1.4 seconds.

| Scenario | Average FPS | 1% low FPS | 5% low FPS | Time to full view |
|---|---:|---:|---:|---:|
| Stationary | 478 → 466 | 116 → 224 | 163 → 273 | — |
| Flying | 326 → 350 | 62 → 117 | 88 → 172 | — |
| New world | 112 → 115 | 13.6 → 9.1 | 30 → 29 | 11.3 → 9.8 s |
| Teleport | 144 → 138 | 21 → 15 | 40 → 31 | 10.6 → 5.8 s |

A second comparison later that day used a newer baseline. All columns show before → after.

| Scenario | Average FPS | 1% low FPS | Longest frame | Time to full view |
|---|---:|---:|---:|---:|
| Stationary | 414 → 546 | 159 → 268 | — | — |
| Flying | 372 → 412 | 135 → 161 | 15.3 → 9.7 ms | — |
| New world | 190 → 198 | 72 → 77 | — | 8.4 → 7.5 s |
| Teleport | 205 → 201 | 58 → 71 | 29.8 → 18.7 ms | 8.4 → 5.7 s |

### 24 December 2026

**Exact rendering** — Caves behind single-pixel gaps and BTA's own colour passes are now drawn by default. Flying at maximum gamma dropped from 314 to 248 FPS. The faster versions remain available as [settings](options.md#developer-options).

| Setting | Flight FPS |
|---|---:|
| Default | 248 |
| `colours=fast` | 266 |
| `caves=fast` | 282 |

**Camera motion under load** — The camera now keeps moving when a tick finishes late. These are two 15-second flights per build, with other programs keeping about 12 of 16 threads busy.

| Metric | Before | After |
|---|---:|---:|
| Average FPS | 52, 55 | 56, 57 |
| Longest camera stall | 108, 108 ms | 33, 50 ms |
| Largest camera jump | 150, 111 ms | 8, 7 ms |

In one of the baseline flights, the view had not finished loading. On an idle machine the two builds performed alike.

**Readable code** — After the whole mod was rewritten to be easier to read, it is as fast as before and loads faster. Each number is the mean of five runs, at 24 chunks, 1080p and maximum gamma. The baseline is the build just before, with the same second command buffer and furnaces.

| Metric | Before | After |
|---|---:|---:|
| Stationary FPS | 413 | 409 |
| Flight FPS | 332 | 330 |
| Flight, lowest 1% | 129 | 124 |
| While a new world loads | 180 | 190 |
| While a new world loads, lowest 1% | 35 | 64 |
| Time to full view | 9.4 s | 8.1 s |

Runs of the same build differ by up to 5%, so only the loading times are a real difference.

**Second command buffer** — The game thread no longer waits for the commands of the world before it goes on with the colour passes and the interface. Without it, the same version ran at 370 instead of 414 FPS stationary, and at 283 instead of 330 FPS in flight.

**Furnaces** — Furnaces and blast furnaces no longer go through every recipe of the game in each tick. These are the fastest of 600 ticks. All of them ended with the same contents as in stock BTA.

| Machines | Stock | After |
|---|---:|---:|
| 60 furnaces | 0.26 ms | 0.04 ms |
| 60 blast furnaces | 0.49 ms | 0.09 ms |

## Windows Vulkan, 29 December 2026

On an RTX 2080 Super, the visibility shader was updating draw lists in system memory. Keeping those small buffers in video memory reduced the GPU time for terrain from 1.073 to 0.118 ms per frame in a separate 12-chunk profile. Visibility tests stayed on. The game also clears a column's visibility data in one operation when the grid moves.

These runs compare `4d0dddd` with both changes on an i9-10900K, NVIDIA driver 610.74 and Java 17.0.15. Each used a fresh world, seed 12345, a 2 GB heap, uncapped 1920 × 1080 Vulkan on a private Windows desktop and the default quality settings. The baseline and renderer-only runs were interleaved. The combined build ran afterwards. FPS and 1% lows are medians of three runs per build. The last column counts all frames longer than 16.67 ms across those runs.

| Chunks | Phase | FPS before → after | 1% low before → after | Long frames before → after |
|---:|---|---:|---:|---:|
| 12 | Turning | 853 → 3,169 | 316 → 1,321 | 0 → 1 |
| 12 | Flying | 915 → 2,801 | 307 → 882 | 0 → 0 |
| 12 | Holding forward | 955 → 3,209 | 373 → 1,062 | 0 → 0 |
| 12 | New world | 246 → 239 | 57 → 65 | 2 → 0 |
| 12 | Teleport | 692 → 951 | 158 → 199 | 1 → 0 |
| 24 | Turning | 806 → 1,648 | 224 → 832 | 8 → 0 |
| 24 | Flying | 775 → 1,431 | 243 → 441 | 3 → 3 |
| 24 | Holding forward | 789 → 1,610 | 390 → 714 | 0 → 0 |
| 24 | New world | 227 → 213 | 53 → 60 | 13 → 21 |
| 24 | Teleport | 471 → 596 | 112 → 157 | 4 → 2 |

New-world and teleport phases run until the view fills, so their durations differ. At 24 chunks the median time to full view after a teleport fell from 3.21 to 2.62 s. Initial loading including the veil took 5.47 s, up from 5.20 s. At 12 chunks those loading times were 1.87 and 1.39 s respectively. One of the three 24-chunk loads accounted for 17 of the 21 long frames. The longest frame in the combined runs was 31.7 ms.

In three more runs per distance with `-XX:+UseZGC`, the combined build had 5 long frames at 24 chunks, all during initial loading, down from 26 across all phases. At 12 chunks the count rose from 1 to 2 and the flight 1% low fell from 882 to 706 FPS. The mod leaves the choice of garbage collector to the launcher.

Run this at both 12 and 24 chunks. The baseline needed the larger LWJGL stack on this driver to start Vulkan, so both builds used it. The mod now sets a 256 KiB default when probing Vulkan unless a size was already configured.

```sh
python tools/bench.py before.jar:vk after.jar:vk --rd 12 --warm 10 --still 5 --fly 8 --glide 5 --jumps 1 --flag=-Dorg.lwjgl.system.stackSize=256
```

## Arch Linux Vulkan, 29 December 2026

The same changes were tested against `4d0dddd` on a Ryzen 7 5700U with integrated Radeon graphics (RADV Renoir). Both platforms were benchmarked before the portal memory fix. This GPU already used local mapped memory for draw lists. With Java 17, a 2 GB heap and the same 1080p settings, the median of three runs per build showed little difference in flight FPS.

| Chunks | Flight FPS | Flight 1% low | New world including veil | Teleport to full view |
|---:|---:|---:|---:|---:|
| 12 | 366 → 369 | 132 → 140 | 5.59 → 6.07 s | 3.66 → 3.88 s |
| 24 | 258 → 260 | 95 → 103 | 12.06 → 12.56 s | 14.77 → 16.69 s |

At 24 chunks the number of frames over 16.67 ms during teleports fell from 18 to 5 across three runs, while initial loading rose from 86 to 91 such frames. The initial loading 1% low fell from 61 to 34 FPS. Runs interrupted by other GPU workloads were repeated. Background CPU load varied.

### Frame pacing and chunk loading at 24 chunks

The next comparison used the installed 0.4.0 JAR (`3407287ad8cd`) and a local build from `32c674f` with the scheduling, world generation, mesh and Vulkan changes (`c55fe3ae8701`). The identifiers in parentheses are SHA-256 prefixes. Each pair ran in that order, three times, with a fresh world each time. All six runs are included.

The Ryzen 7 5700U laptop ran on AC in performance mode with RADV Renoir, OpenJDK 17.0.21.1 and a 2 GB heap. Both builds used the same game settings, including maximum gamma, ambient occlusion, fancy leaves and clouds, with no frame cap or vsync. Each started with its own empty disk caches and reused them for runs two and three. The game ran on a private display at 1920 × 1080.

| Phase | FPS | 1% low FPS | 99th percentile (ms) | Longest frame (ms) | Frames over 16.67 ms |
|---|---:|---:|---:|---:|---:|
| New world | 177.8 → 168.7 | 65.8 → 61.7 | 13.58 → 13.86 | 20.5 → 26.9 | 9 → 6 |
| Turning | 338.4 → 361.7 | 195.5 → 179.0 | 4.70 → 4.73 | 6.6 → 8.4 | 0 → 0 |
| Flying | 270.4 → 290.4 | 108.3 → 145.4 | 7.15 → 5.86 | 13.0 → 11.8 | 2 → 0 |
| Holding forward | 326.2 → 342.6 | 146.9 → 165.0 | 5.67 → 4.68 | 11.7 → 8.8 | 0 → 0 |
| Teleport | 195.4 → 186.4 | 80.4 → 86.8 | 7.89 → 9.64 | 62.1 → 15.2 | 6 → 2 |

The last column counts frames across all three runs. Other columns show medians of the three phase results. The longest frame across all runs fell from 69.5 to 29.2 ms. All three frames over 33.33 ms in 0.4.0 happened after teleporting. The new build had none.

Loading phases end when the view fills, so the faster loads shortened the total measured time from 126.92 to 105.89 seconds. That works out to 8.0 → 4.5 frames over 16.67 ms per minute on this route. Six of the eight remaining long frames came during initial loading. A frame over the threshold can miss a 60 Hz refresh, but these uncapped tests do not measure physical display drops.

| Time to draw the view | 50% | 100% | Settled |
|---|---:|---:|---:|
| New world, including the loading overlay | 7.85 → 5.99 s | 10.50 → 8.84 s | 11.67 → 9.79 s |
| Teleport | 7.83 → 5.13 s | 15.99 → 9.60 s | 15.99 → 10.44 s |

World creation itself took a median 1.09 → 1.04 s and is excluded above. The view filled sooner in every pair. During flight at 40 blocks/s the mean share of undrawn sections rose slightly from 0.06% to 0.08%. Holding forward sustained 20 ticks/s in every run, with median camera judder down from 20.5% to 17.5%.

**Optional JVM setting.** Three further runs of the new build with `-XX:+UseZGC` and warm caches had six frames over 16.67 ms. The initial-loading 1% low improved from 61.7 to 70.5 FPS and the median worst initial frame fell from 26.9 to 18.7 ms. The flight 1% low fell from 145.4 to 137.6 FPS. These runs came after the alternating comparison, so the collector and cache effects cannot be separated. The launcher settings are unchanged.

**Checks.** All 28 picture pairs passed the pixel thresholds. Both renderers reopened saves with zero unexplained differences, as did two exits during loading on a second seed. The Vulkan gameplay and menu audits detected 14 background mesh mismatches and retried those sections on the game thread. An audit of the original source also produced retries. None of the six timed runs logged a retry with the audit off.

Run this once per JAR in each pair, with a separate cache directory for each build and the same options file.

```sh
python3 tools/bench.py "$jar:vk" --rd 24 --size 1920x1080 --seed 12345 \
    --settings "$options" --warm 10 --still 5 --fly 8 --glide 5 --jumps 1 \
    --flag=-Xlog:gc:file=measure-gc.log --caches "$cache"
```

## Measuring

[Build the mod](building.md), then let the game play by itself. Each client runs once, in a new folder and a new world.

```sh
python3 tools/bench.py stock build/libs/bta-optimisations-0.4.1.jar:vk
```

Compare two versions of the mod by keeping a copy of the older JAR. A single pair says little, so repeat it a few times and alternate.

- **Linux.** The game runs on a hidden desktop if [Sway](https://swaywm.org) is installed ([private-desktop.sh](../tools/private-desktop.sh)), and otherwise in a window behind the others.
- **Windows.** Use `python` in PowerShell. [winbench.py](../tools/winbench.py) puts the game on a private desktop, which can affect frame pacing. Check the renderer and presentation mode in the log.
- **Laptops.** Let the machine cool to the same temperature before each run. Forcing the GPU to its highest clock reduced CPU throughput on the 5700U.

| Output | Meaning |
|---|---|
| `fill`, `jump` | Seconds to full view in a new world or after a teleport |
| `veil` | Time spent rendering behind the loading screen, excluded from `fill` |
| `still`, `fly` | Stationary rotation and flight phases |
| `low1`, `low5` | FPS calculated from the mean frame time of the slowest 1% or 5% of frames |
| `holes` | Mean fraction of chunk sections missing within render distance |

`--glide` prints a separate `motion` line.

| Output | Meaning |
|---|---|
| `judder` | Variation in camera movement between screen refreshes, relative to the expected distance |
| `still`, `stuck` | Share of refreshes without camera movement, and the longest such stretch |
| `slip` | Largest mismatch between camera movement and elapsed time across two frames |

<details>
<summary>Benchmark options</summary>

| Option | Purpose |
|---|---|
| `:gl`, `:vk` | Append to the JAR path to select OpenGL or Vulkan. Omit for automatic selection. |
| `--rd`, `--size` | Render distance and resolution |
| `--still`, `--fly`, `--speed`, `--jumps` | Phase durations, flight speed and teleport count |
| `--glide 15` | Fly for 15 seconds with the forward key held, so that ticks move the player. `--fly` positions the camera directly and cannot detect stalls. |
| `--hz 120` | Display refresh rate, also used for the `--glide` results |
| `--vsync` | Enable vsync. |
| `--load 12` | Keep 12 threads of a low-priority program busy during the run. Linux only. |
| `--settings FILE` | Use the game options from an existing `options.txt`. |
| `--caches DIR` | Keep mod and driver caches between runs. Otherwise every run starts without them. |
| `--warm 20` | Allow at least 20 seconds of loading for JVM warmup. |
| `--legacy` | Load HalpLibe, Legacy UI and Mod Menu. |
| `--option name=value` | Override a game option. |
| `--reopen 3` | Reopen the save three times and compare blocks, entities and block entities across 121 columns. |
| `--pairs 8` | Take eight pictures twice, with and without the shortcuts of the Vulkan renderer, and compare them. |
| `--tour` | Take pictures of the menus. |
| `--furnaces 60` | Time 60 furnaces and blast furnaces, and print checksums of what they made. They have to be the same as in stock BTA. |
| `--hurry` | Quit while terrain is still loading. |
| `--parts`, `--stacks`, `--heap-use` | Report how long each part of a frame took, stacks for frames over 8 ms and heap usage. |
| `--shared` | Allow several runs at once. Use for correctness checks, not measurements. |

</details>

## Implementation notes

- **Chunk processing** — Workers reserve a 3×3 area for decoration and light columns once neighbouring writes finish. The game thread publishes completed columns with a 2 ms frame budget.
- **Scheduling** — The scheduler samples frame cost every 75 ms. It aims for 5.5 ms and backs off when costs rise. When all workers are busy, it gives up to three of them extra headroom so a save can run alongside terrain generation and meshing. It reduces the limit during idle periods to avoid starting a teleport with too many workers.
- **Ticks** — In single player, work after player movement can span several frames. After a long stall the game repays at most one overdue tick alongside newly due ticks per frame. Tick order and the 20 Hz target stay the same.
- **Camera motion** — If a tick is late, the camera continues along its last movement for up to three ticks in unobstructed flight, or 0.22 blocks otherwise.
- **Terrain** — Workers track which columns have enough neighbours to start decoration or lighting. When the view moves, only newly exposed rows and columns need to be added. Empty and finished columns use priority queues. Edits take priority over background meshes both before and after a worker builds them. Uploads can pause between sections and resume on the next frame. Vulkan uses 8 or 16 bytes per face, down from 168. GPU occlusion tests skip hidden sections within the same frame. On GPUs with fragment subgroup voting, pixels testing the same box can share one visibility update.
- **Post-processing** — The camera's water and lava checks for screen colour use the terrain already available. A missing column can delay the tint until it arrives. Vulkan recognises BTA's original shaders and skips unused depth reads on matching full-screen passes. Custom shaders and effects that need those reads keep the original path.
- **Pipelines** — The mod remembers the Vulkan pipelines used in earlier sessions and creates them while a world opens. The first session with a new version creates them during play.
- **Startup and saves** — The title screen preloads classes and warms up meshing. Workers compress and write modified chunks in the background, including after returning to the title screen.

## Accuracy

- **World generation** — Decoration depends on chunk generation order and varies between runs in either client. Terrain, caves and biomes depend only on the seed.
- **Lava lighting** — The mod follows BTA's light queue, so lava lakes stay dark where BTA leaves them dark. On one seed, two blocks differed across 123 columns, the same as between two stock runs. On another, 55 to 81 differed, compared with 36 between stock runs. Most of those were in one 50-block lake that BTA lit and the mod did not.
- **Colours** — Colour correction and gamma follow BTA's separate passes. In still images, the terrain shader differs from BTA's by one level out of 255 in up to 2% of pixels, and by eight or more in 0.05%, mostly at block edges.

## Limits

- Frames take longer while a view fills. In the 24-chunk Arch comparison with the default collector, the longest was 29.2 ms in a new world and 18.0 ms after a teleport.
- Garbage collection paused the game for 5 to 14 ms every 2 to 11 seconds at 24 chunks.
- On servers, each tick still runs within a single frame.
- Frames still take longer when other programs keep all cores busy.
- The title screen uses half of the workers for several seconds after startup. Waiting there makes the first world load more smoothly.
