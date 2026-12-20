# Verification on Arch Linux

## Reproduce

Use an installed BTA 8.0.1 Prism distribution with the BTA Fabric loader patch. Tests use JDK 17, Linux x86-64, an X11 or XWayland display, unprivileged user and network namespaces, and OpenAL's null driver. Run from the repository root.

```sh
python3 build.py
python3 build.py probe
python3 run.py --rd 4 --order BA --verify > build/compare.log
python3 report.py --exact build/compare.log
python3 run.py --rd 4 --order B --overworld --cross > build/reopen.log
taskset -c 0,2,4,6 python3 run.py --rd 8 --order ABBAABBAAB > build/bench.log
python3 report.py build/bench.log
```

A loads BTA Fabric and the test driver. B adds the performance mod. The driver runs in a new marked directory, checks the working directory against the game directory and requests normal shutdown. The cross test copies only its own disposable save into a new JVM with the opposite build. No existing player data is imported.

The probe is a separate JAR. It hides the GLFW window, records CPU times before swap and drives the game from the window owner thread. Optional `--recorder PATH` adds the independently built 0.2.0 timing recorder. Verification exports transformed classes locally. Never distribute the build directory.

## Runtime contract

The build checks the game, loader and Mixin hashes. The client SHA-256 is `389f042bfd5c02f2bb282303a679a2371e6d6d8c80c6d7afec0a9f48c749b982`. Prism merges the client with Beta. The runtime guard checks 45 original class resources. It verifies inputs before other transformers run. Unrecognised mod IDs or versions leave all patches disabled. For patch isolation use JVM properties such as `-Dbtaopt.disable.AirMixin=true`.

The mod has 29 client mixins on 26 targets. It contains no test driver, game classes or textures. There is no new network protocol, settings screen, save format, worker pool, tick-rate change or graphics downgrade.

## Exact checks

The deterministic fixture uses seed 12345, flat terrain, RD 4, a fixed time, no test-world mob spawns and a final camera and fog settling pass derived from the existing Java visual oracle. The production mod leaves these settings alone. The test places and removes 25 glass and glowstone blocks across section seams, turns, crosses a negative chunk boundary, returns and resets the renderer.

The audit compares every optimised first-person dirty selection to a full scan, including duplicate distant candidates, near order and distance ties. It checks indexed VBO fits against the original linear search, validates skipped eviction and neighbourhood work, and samples dirty and culling membership every 37 frames. The following outputs matched stock in separate processes.

- All 1,625 atlas keys with sprite coordinates, dimensions and layer pixels, before and after restitch.
- All 6,250,000 entries of the overworld biome table, 562 successful sound path checks, negative lookups, arrival, removal and file replacement.
- 200,000 seeded terrain-buffer reads and writes, including invalid coordinates. Height, dirty state, average height and packed light bytes for 80 synthetic chunks with null, sparse and pre-lit sections.
- The region file after repeated growth and shrinkage, excluding timestamps. Region-cache identity across negative coordinates and flush. Version 2 and 3 biome remapping and a no-result portal scan.
- Ordered vertex bytes in 81 uploaded terrain meshes, nine central chunks of settled block and light data, and the complete 854 × 480 frame. GPU readback also matched for repeated and changed lightmaps, animated colour, masks and mip levels.
- 32 seeded passes of Java's random-tick method, including a negative chunk crossing and return. The digest covers 4,912 block callbacks, fastutil traversal, the LCG, cave counter and sampled random values.
- Ordered entity queries over 147 test items and 20 radius/centre combinations. Selected recipe and result ID, count and metadata for 2,216 grids including mirrored, named, altered and two-by-two variants.

Unit checks cover ordered tick-set growth and reuse, FIFO membership and pruning, pixel byte order, nested ZIP lifetimes, changed and deleted archives, nested compression, failed writes and 100,000 gap-index operations.

## Performance workload

The host was a Ryzen 7 5700U with integrated Radeon graphics, Mesa 26.3.1, Arch OpenJDK 17.0.21.1, 512 MiB initial and 2 GiB maximum heap, AC power and the performance profile. The hidden 854 × 480 XWayland client used default assets, a fixed camera at x and z 8.5, pitch 20°, yaw 0°, VSync off, no FPS cap and RD 8. No content mods were loaded. Normal time and spawning were enabled. No additional recorder or verification mode was enabled.

Title time uses JVM uptime at the main menu. Terrain time starts after world setup and ends at the first of 180 consecutive clean samples. The target is 361 loaded chunks and all 4,624 renderer slots processed, with no dirty section, generation request, prepared chunk, pending decoration or lighting work at the sampled end. This measures the entire fixed footprint. It cannot time physical display or moving holes. The fixture does not separately sample the worker's in-flight local variable.

Streaming p99 uses nearest rank after the first 120 frames through the first clean sample. Settled FPS covers the next 179 intervals. Allocation is the change in JVM main-thread allocated bytes over the world segment, including observer work. Process time includes startup, gameplay, saving and exit. These measurements cannot establish total memory, GPU completion, sound latency or crash durability. Wall-clock tick counts vary, so they do not give fixed-work simulation throughput.

## Initial standalone baseline

The [ten measurements](rd8.csv) used commit `56040fa` with mod SHA-256 `4a88a78757c811d01dd39341041e5cf6a60f02144439a4dc2e962c225e62766b` and driver SHA-256 `e9141c35234fe1885ee63e0d36f8433978d11d3988c432374f52a9fe3c9c4b0d`. All runs completed. Each row shows separate group medians, the median change within a pair and the full range across five pairs.

| Metric | Control | Mod | Paired change | Range |
|---|---:|---:|---:|---:|
| Title | 13.14 s | 6.70 s | −49.90% | −50.40% to −48.43% |
| Terrain | 10.10 s | 9.13 s | −9.59% | −21.61% to +18.68% |
| Streaming p99 | 9.26 ms | 7.40 ms | −20.07% | −29.25% to +21.55% |
| Settled FPS | 840 | 918 | +8.16% | +0.37% to +123.85% |
| Main thread allocation | 349 MB | 307 MB | −10.41% | −35.59% to +0.23% |
| Whole process | 25.53 s | 17.40 s | −30.61% | −34.68% to −19.58% |

Pair three got slower during streaming. Pair four had a low control FPS of 448. Both remain in the data. The short settled window is especially sensitive to pauses. The startup gain was consistent. These results cover this machine and workload only.

A separate four-process overworld test with the 0.2.0 recorder crossed a fresh save in both directions. All four loaded 121 chunks, drained and exited with complete recorder buffers and equal rebuild entries and returns. A successful reopen does not establish crash safety or equivalence of complete world saves.
