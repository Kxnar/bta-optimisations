# Verification on Arch Linux

See the [current client report](current.md) for the installed build. The [integrated checks](client-checks.md), [subsequent checks and benchmarks](second-wave.md) and [atlas, terrain and region tests](third-wave.md) cover newer revisions. The original stock comparisons and build counts below refer to the first installed profile.

## Reproduce

Use an installed BTA 8.0.1 Prism distribution with the BTA Fabric loader patch. Tests use JDK 17, Linux x86-64, an X11 or XWayland display, unprivileged user and network namespaces, and OpenAL's null driver. Run from the repository root.

```sh
python3 build.py
python3 build.py probe
python3 run.py --rd 4 --order BA --verify > build/compare.log
python3 report.py --exact build/compare.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order AB --overworld --verify > build/generation.log
python3 report.py --exact build/generation.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order B --overworld --density > build/density.log
python3 report.py --density build/density.log
python3 run.py --rd 4 --order BA --overworld --cross > build/reopen.log
python3 report.py --cross build/reopen.log
taskset -c 0,2,4,6 python3 run.py --rd 8 --overworld --order BAABBAABBA > build/bench.log
python3 report.py build/bench.log
python3 report.py --phases build/bench.log
saved=$(grep '^/' build/bench.log | sed -n '2p')
taskset -c 0,2,4,6 python3 run.py --rd 8 --overworld --steady "$saved" --order ABBAAB > build/steady.log
python3 report.py build/steady.log
```

A loads BTA Fabric and the test driver. B adds the performance mod. The driver runs in a new marked directory, checks the working directory against the game directory and requests normal shutdown. The cross test copies only its own disposable save into a new JVM with the opposite build. No existing player data is imported.

The CPU list in the commands selects four logical processors on the test machine. Use the same affinity for both sides of a comparison. The probe is a separate JAR. It hides the GLFW window, records CPU times before swap and drives the game from the window owner thread. Optional `--recorder PATH` adds the independently built 0.2.0 timing recorder. Verification exports transformed classes locally. Never distribute the build directory.

## Initial runtime contract

The build checks the game, loader and Mixin hashes. The client SHA-256 is `389f042bfd5c02f2bb282303a679a2371e6d6d8c80c6d7afec0a9f48c749b982`. Prism merges the client with Beta. The runtime guard checks 66 original class resources. It verifies inputs before other transformers run. Unrecognised mod IDs or versions leave all patches disabled. For patch isolation use JVM properties such as `-Dbtaopt.disable.AirMixin=true`.

The mod has 39 client mixins on 34 targets. Flat and overworld verification together exported all 34 transformed classes. The 64 production JAR entries contain no test driver, game classes or textures. The mod preserves the network protocol, settings, save format and tick rate.

The default overworld density generator can borrow a single daemon thread to compute one of its two limit noise fields on CPUs exposing at least four logical processors. It has no waiting queue. A busy worker, a custom constructor or a smaller CPU retains serial generation. The caller waits for completion before combining the stock arrays. The worker retires after five seconds idle. Use `-Dbtaopt.disable.DensityMixin=true` to force the original serial calls.

The production JAR from `8bf2a8c` has SHA-256 `a9bad52c9cea312ba8b858d9259b0fe205b34d350e99c7d7f639d08160d68c01`. The driver at that commit has SHA-256 `bcc8493a2ac3a4cdfe4212d781b32ec3ca0fb1f54436712ff0a32ee3cfbe7f8f`. A disposable copy of the new Prism profile with that driver launched through Prism offline, loaded Fabric 0.18.4-bta.11, exercised the new dirty list, generation queue and save FIFO, drained 121 chunks and exited after 1,519 frames. The installed profile contains only the production mod as an enabled add-on.

## Exact checks

The deterministic fixture uses seed 12345, flat terrain, RD 4, a fixed time, no test-world mob spawns and a final camera and fog settling pass derived from the existing Java visual oracle. The production mod leaves these settings alone. The test places and removes 25 glass and glowstone blocks across section seams, turns, crosses a negative chunk boundary, returns and resets the renderer.

The audit checks direct centre cells and model identities against live lookups and compares every optimised first-person dirty selection to a full scan, including duplicate distant candidates, near order and distance ties. It checks indexed VBO fits against the original linear search, validates skipped eviction and neighbourhood work, and samples dirty and culling membership every 37 frames. The following outputs matched stock in separate processes.

- All 1,625 atlas keys with sprite coordinates, dimensions and layer pixels, before and after restitch.
- All 6,250,000 entries of the overworld biome table, 562 successful sound path checks, negative lookups, arrival, removal and file replacement.
- 200,000 seeded terrain-buffer reads and writes, including invalid coordinates. Height, dirty state, average height and packed light bytes for 80 synthetic chunks with null, sparse and pre-lit sections.
- The region file after repeated growth, shrinkage and four reopen cycles over 80 slots, excluding timestamps. The test reads payloads back, inspects 1,024 location flags each cycle and compares size deltas. Region-cache identity across negative coordinates and flush. Version 2 and 3 biome remapping and a no-result portal scan.
- Ordered vertex bytes in 81 uploaded terrain meshes, nine central chunks of settled block and light data, and the complete 854 × 480 frame. GPU readback also matched for repeated and changed lightmaps, animated colour, masks and mip levels, including an overlapping 8 × 8 upload between two 16 × 16 updates.
- 32 seeded passes of Java's random-tick method, including a negative chunk crossing and return. The digest covers 4,912 block callbacks, fastutil traversal, the LCG, cave counter and sampled random values.
- Ordered entity queries over 147 test items and 20 radius/centre combinations. Selected recipe and result ID, count and metadata for 2,216 grids including mirrored, named, altered and two-by-two variants.
- Twelve guidebook states covering 355 crafting pages. Checked page and section indices, ordered variant membership, slot positions and output flags. The grouping test also mutates keys and reverses a list containing duplicates.
- 4,096 weather columns at negative and positive coordinates, including absent block storage, liquids, flagged IDs and vertical boundaries. Eight lighting batches checked live identities, layer and six bounds per queued record. The mod reused 2,870 completed records. Particle removal, creation during callbacks, layer order and expiry matched over 12,294 events.

In a separate normal overworld, a private generator produced 64 unpublished chunks for seed 12345 at the origin and distant mixed-sign coordinates. Both builds gave SHA-256 `94b8e04d1fce780f4d70be3f704dc8a774cde3711e1d427dd3c708c45351eafd` for the coordinates, raw double bits of climate and density, every height, section storage flags, block IDs, lights and biome bytes. The audit recomputed each accelerated climate and density result on the serial path. This covers base generation before decoration. It cannot establish equivalence of all seeds, structures, population orders or live multiplayer.

Four more overworld JVMs with the timing recorder loaded fresh worlds and reopened the saves in both directions. Their counts of successful rebuilds in run order were 1,664, 1,415, 1,699 and 1,452. Each recorded all returns without overlap, drained to 121 chunks and exited cleanly. Different frame and rebuild counts are expected for unsynchronised streaming. These checks do not guarantee crash recovery.

The worker tests compare raw double bits on four concurrent callers across 256 inputs with four seeds. A separate test holds the worker while a second caller finishes serially. Python tests check the allowlist for copied Prism files, reject linked resources and existing instances, and exercise malformed recordings, missing captures and mixed benchmark builds. Java checks cover 50,000 sector index operations, 500 particle compaction rounds, ordered tick-set growth and reuse, FIFO membership and pruning, pixel byte order, nested ZIP lifetimes, changed and deleted archives, nested compression, failed writes and 100,000 gap-index operations.

## Performance workload

The host was a Ryzen 7 5700U with integrated Radeon graphics, Mesa 26.3.1, Arch OpenJDK 17.0.21.1, 512 MiB initial and 2 GiB maximum heap, AC power and the performance profile. The hidden 854 × 480 XWayland client used default assets, a fixed camera at x and z 8.5, pitch 20°, yaw 0°, VSync off, no FPS cap and RD 8. No content mods were loaded. Normal time and spawning were enabled. No additional recorder or verification mode was enabled. These runs shared a live laptop desktop. Thermal zone 0 reached 98 °C in spot checks. Clock speed and other app activity were uncontrolled.

Title time uses JVM uptime at the main menu. Terrain time starts after world setup and ends at the first of 180 consecutive clean samples. The target is 361 loaded chunks and all 4,624 renderer slots processed, with no dirty section, generation request, prepared chunk, pending decoration or lighting work at the sampled end. This measures the entire fixed footprint. It cannot time physical display or moving holes. The current driver requires the generation thread’s sleeping flag on every clean sample so work inside the generator cannot count as drained. The phase report counts every transition back to an empty set of queues, records the game tick counters at the first and last such transitions, and counts frames through the start of the final uninterrupted interval. The median frame time and count over 50 ms use the same streaming window as p99.

Streaming p99 uses nearest rank after the first 120 frames through the first clean sample. Settled FPS covers the next 179 intervals. Allocation is the change in JVM main-thread allocated bytes over the world segment, including observer work. Process time includes startup, gameplay, saving and exit. These measurements cannot establish total memory, GPU completion, sound latency or crash durability. Wall-clock tick counts vary, so they do not give fixed-work simulation throughput.

## Fresh overworld results

The [ten fresh-process measurements](overworld.csv) use the production build and test driver from `8bf2a8c`. All five pairs finished on the requested footprint, in order BA, AB, BA, AB, BA. The two middle columns are group medians. Paired changes use each mod result divided by the adjacent control, then take the median and full range of those changes.

| Metric | Control | Mod | Paired change | Range |
|---|---:|---:|---:|---:|
| Title | 15.41 s | 7.36 s | −50.74% | −61.32% to −47.44% |
| Terrain | 28.66 s | 26.05 s | −12.58% | −19.92% to +64.40% |
| Streaming p99 | 19.87 ms | 19.44 ms | −2.67% | −17.97% to +1.80% |
| Short-window FPS | 514 | 474 | −11.63% | −24.84% to +12.51% |
| Main thread allocation | 4,422 MB | 3,384 MB | −22.78% | −26.77% to +28.98% |
| Whole process | 47.77 s | 36.20 s | −26.49% | −30.71% to +22.98% |

Startup improved in all five pairs. Short-window FPS fell in four pairs. In pair two the mod took 42.92 s to settle compared with 26.11 s for the control. The [phase counters](overworld-phases.csv) show that the mod first cleared at tick 516 and entered its final clear period at tick 820 after 127 transitions. The control first cleared at 479 and stayed clear from 488. Nothing was trimmed from the elapsed time. This comparison includes live simulation, mesh updates, lighting and JIT activity. It cannot identify which of those caused a particular stall.

## Identical-save results

The follow-up uses the same production JAR. The extended driver from `518cb3b` has SHA-256 `d785f7b28421a34fd2b48bf08b33b52161108937fd2d1c48819ad1c3ba2df922`. Each process copies the first fresh control's disposable overworld, with an identical digest over every filename and file hash. The camera returns to the same position and orientation. After the initial 180 clear samples the driver measures 4,096 consecutive frame intervals, including live updates and any newly dirty frames. It waits for a further 180 clear samples before shutdown. The sample is fixed in frames, so faster traversal naturally includes fewer wall-clock simulation ticks. Neither build inhibits ticks.

All [six runs](steady.csv) finished. Over the longer window the direction of the FPS result reversed in all three pairs relative to the short-window median. The lowest control was 387 FPS and contributed the largest difference. Both workloads are retained. The evidence supports a benefit on the longer replay and a regression immediately after the initial drain in most fresh worlds. It does not support a single general FPS claim.

| Metric | Control | Mod | Paired change | Range |
|---|---:|---:|---:|---:|
| 4,096-frame FPS | 474 | 588 | +10.62% | +8.81% to +51.65% |
| Frame median | 1.496 ms | 1.417 ms | −4.15% | −20.29% to −1.40% |
| Frame p99 | 11.049 ms | 7.446 ms | −29.58% | −36.24% to −14.70% |

## Density calculation

The [serial and parallel trials](density.csv) used the same 64 input chunks in a single JVM after terrain settled. Each measurement generates 256 density arrays. After one warm-up pair, the order was AB, BA, AB, BA, AB. Every batch including warm-up produced the same raw-bit digest. The median paired time change was −39.39% with a range of −42.75% to −39.16%. This isolates the noise work. It does not measure frame delivery or end-to-end world creation.

## Initial standalone baseline

The earlier flat-world driver checked queue sizes without the generation thread sleeping flag. The [ten measurements](rd8.csv) used commit `56040fa` with mod SHA-256 `4a88a78757c811d01dd39341041e5cf6a60f02144439a4dc2e962c225e62766b` and driver SHA-256 `e9141c35234fe1885ee63e0d36f8433978d11d3988c432374f52a9fe3c9c4b0d`. All runs completed. Each row shows separate group medians, the median change within a pair and the full range across five pairs.

| Metric | Control | Mod | Paired change | Range |
|---|---:|---:|---:|---:|
| Title | 13.14 s | 6.70 s | −49.90% | −50.40% to −48.43% |
| Terrain | 10.10 s | 9.13 s | −9.59% | −21.61% to +18.68% |
| Streaming p99 | 9.26 ms | 7.40 ms | −20.07% | −29.25% to +21.55% |
| Settled FPS | 840 | 918 | +8.16% | +0.37% to +123.85% |
| Main thread allocation | 349 MB | 307 MB | −10.41% | −35.59% to +0.23% |
| Whole process | 25.53 s | 17.40 s | −30.61% | −34.68% to −19.58% |

Pair three got slower during streaming. Pair four had a low control FPS of 448. Both remain in the data. The short settled window is especially sensitive to pauses. The startup gain was consistent. These results cover this machine and workload only.

## Better With Backpacks

Checked on Linux with BTA 8.0.1, Fabric Loader 0.18.4-bta.11, HalpLibe 6.2.0+8.0.1 and Better With Backpacks 1.2.0-8.0, the only release for BTA 8.0. The mod JAR has SHA-256 `e01157234b01b12c92d13f5ec8f10abd437a947f9d1438980063ad1a00881512`, the same as release 0.1.0.

`play.py` plays the same script in several clients with a simulated keyboard and mouse. After each step it compares the inventory, the open container and the full item data with the first client. It uses disposable worlds on a hidden desktop. `Backpacks.jar`, `HalpLibe.jar` and `server` below are the downloaded mods and an unpacked BTA Fabric server.

```sh
MOD=build/libs/bta-optimisations-0.1.0.jar
python3 play.py stock $MOD:gl $MOD:vk --mod Backpacks.jar --mod HalpLibe.jar
python3 play.py stock $MOD:gl $MOD:vk --mod Backpacks.jar --mod HalpLibe.jar --scripts "" --server server
```

| Script | What it does | OpenGL | Vulkan |
|---|---|---:|---:|
| `use` | Craft all four sizes, hold, open, move items in every way, upgrade, throw, save and reopen, quit with one open | 42 of 42 | 42 of 42 |
| `travel` | Fill a diamond backpack, leave it on the ground and in a chest while the chunks unload, die, change dimension, reopen | 11 of 11 | 11 of 11 |
| `look` | Pictures of each size in hand, on the ground, in the guidebook, in third person and after reloading textures | 3 of 3 | 3 of 3 |
| `server` | Join a server, open, move an item, join again | 9 of 9 | 9 of 9 |

`use` also passed with Legacy UI 2.1.0 and Mod Menu 5.0.2 installed. Legacy UI's own crafting screen was off, because the script uses the normal grid. After `use`, stock opened the saves of both renderers and they opened the stock save, with the same items.

In still pictures, Vulkan differs from stock by at most 7 pixels and OpenGL by none. Pictures with a moving arm, a fading item name or a thrown item differ by up to about 8,200 pixels. Two stock runs of `look` also differ, by up to 3,150 pixels. These were compared by eye.

With `--flag=-Dbtaopt.audit=true`, mesh workers log a few failed checks and build those sections again. This happens as often without Better With Backpacks: a worker's check can race with a block edit.

The two bugs in Better With Backpacks happen in stock too. Its upgrade recipes are plain shaped recipes that do not copy the contents. Its server code reads the slot at `getContainerSize()`, which does not exist, so BTA drops the connection. Nothing was lost after joining again, but the move was not kept.

Not checked: Windows, other versions, resource packs that change backpacks, Legacy UI's crafting screen, and moving items in a backpack on a server, which the bug above prevents.
