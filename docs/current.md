# Installed client verification

The [GPU client phase](client-phase.md) and [client lifecycle work](lifecycle.md) have separate source builds and timings. The installed profile and the observations below still refer to the earlier build.

Build `31eabfc` uses Java 17, Better than Adventure! 8.0.1 and BTA Fabric Loader 0.18.4-bta.11. The production archive contains 181 mod classes and three resources. There are 157 class pins and 92 configured client mixins. Optional and compatibility guards select a subset at launch. The [port map](port.md) explains the scope and [options](options.md) lists experiments that remain off.

| Input | SHA-256 |
|---|---|
| Stock client | `389f042bfd5c02f2bb282303a679a2371e6d6d8c80c6d7afec0a9f48c749b982` |
| Loader | `d498d0279a4a72fbc95b56a9c9f8be4ffc5838d516423ec11f21899abe86e4f9` |
| Production | `bcca4495bb9dcffee40c21a15ebecc4b10c0769c5bc2294c72a8974c25dbb991` |
| Test driver | `83fbd4095f9fb9d1375057d28b229e839defb9acdac815b0938fd5175a11929f` |

## Stock comparisons

A and B are new loader processes using the same game and driver. Only B has the optimisation mod. The pair runs at distance 4 in a fresh disposable world. Every comparison checks completion and the expected renderer, request and save hook state. Audit mode runs additional oracles, including calls back into BTA for individual decisions. Timings exclude those audits. The [comparison file](client-oracles.csv) gives the common SHA-256 for each matching record in order. The 297 records include repeated checks across configurations.

| Case | Matching records | Coverage |
|---|---:|---|
| Default | 69 | Ordered vertices, light propagation, collisions, ticks, paths, particles, atlas restitch, audio, inventory and full RGBA camera frames |
| Natural | 48 | Default JVM identity hashing with resource pack transitions and no camera sequence |
| Legacy | 40 | HalpLibe, Mod Menu and LegacyUI with compatibility fallbacks |
| World | 5 | 256 blocks high, seed 12345, generation, concurrency, edits to returned chunks, decoration order and final state |
| Low | 5 | The same sequence at height 128 and seed −39153 |
| Fallback | 61 | OpenGL 4.1 limit, zero GPU expansion dispatches |
| Combined | 69 | GPU expansion, indirect draws, uniform reuse, cursor and light bounds enabled together |

For ordered cross-process vertex tests, the driver selects a fixed JVM identity hash using the experimental JVM option `-XX:hashCode=2`. With default hashing, each ordered VBO still undergoes a local comparison against the game renderer. Only the unordered representation is compared across those two JVMs. Neither timing workload sets this option.

All 36 optional GPU expansions matched the CPU stream on readback. They transferred 2,099,076 bytes to produce 28,891,464 bytes in the existing Java vertex format. The same process verified 512 uniform values including 172 matrices, reused indirect commands across 3,407 draws and released four buffers. This measures the optional paths' correctness. The timing pairs below use default settings.

The recorder verified clean save interchange in both directions. Three consecutive close and reopen cycles retained the marker block. Two of the cycles enqueued 48 remote requests before close. Each close left zero prepared chunks, zero requests and a stopped generation worker. These checks exercise ordinary save and reopen semantics. They do not simulate power loss.

## Fresh overworld

The [ten runs](stream.csv) used BAABBAABBA order, seed 12345 and distance 8. Each pair has one stock process and one modded process. The paired change is the median of the five within-pair percentages. The two middle columns are independent medians. Their ratio can differ from the paired result.

| Metric | Stock | Mod | Paired change | Range | Pairs improved |
|---|---:|---:|---:|---:|---:|
| JVM start to title | 15.27 s | 7.27 s | −52.40% | −53.85 to −50.16% | 5/5 |
| World to sustained idle | 28.85 s | 30.51 s | −8.89% | −34.72 to +20.35% | 3/5 |
| Streaming frame p95 | 9.27 ms | 7.91 ms | −15.43% | −31.75 to −3.13% | 5/5 |
| Streaming frame p99 | 19.00 ms | 18.01 ms | −9.91% | −21.29 to +3.32% | 4/5 |
| FPS over the 179 clear intervals | 481 | 539 | +14.74% | +3.71 to +20.62% | 5/5 |
| Main thread allocation | 3,809 MB | 2,119 MB | −44.37% | −62.45 to −21.59% | 5/5 |
| JVM resident high-water mark | 1,089 MiB | 1,124 MiB | +4.13% | −6.53 to +39.70% | 1/5 |
| Total process time | 48.28 s | 40.84 s | −21.94% | −37.12 to −7.40% | 5/5 |

All runs finished with 361 loaded chunks, no outstanding render, light, generation, decoration or save work and 180 uninterrupted clear frames. The driver checks the worker sleep state and the save lock as well as the queues. Terrain time runs from world setup to the first of those frames. Streaming frame tails omit the first 120 frames. Allocation counts main-thread bytes over the measured world session. It excludes worker allocation and is sensitive to how long the session took. The resident high-water mark increased at the paired median.

The [clear transitions](stream-phases.csv) explain why the drain metric is less stable. In the second pair the mod first cleared at tick 433 and reached a lasting clear interval at tick 573. Stock went from tick 431 to 463. In the third pair stock cleared 82 times while the mod cleared six times. Normal updates can invalidate a mesh after its first upload. The [earlier trace](diagnostics.md) identified grass, fire, flowing fluids and other updates. All ten runs are included. The independent terrain medians went up even though three of five paired changes went down. There is no consistent improvement in time to fully settled terrain.

A separate default run at distance 16 reached all 1,225 chunks and finished at frame 28,299. Its first sustained idle frame arrived after 145.61 s. It is a load check with no paired performance claim.

## Saved overworld

The [ten replay runs](sustained.csv) used ABBAABBAAB order at distance 8. Every process started with a separate copy of the same stock save, digest `7e2e9253f391afa0a41d3a0dc31d137aa5e7da1cef24007489698411b3ab7531`. After 180 clear frames the driver recorded the next 16,384 intervals, including any work that arrived during play. Another 180 clear frames were required before shutdown. Every run met both conditions.

| Metric | Stock | Mod | Paired change | Range | Pairs improved |
|---|---:|---:|---:|---:|---:|
| FPS | 444.39 | 508.87 | +14.51% | +13.87 to +28.16% | 5/5 |
| Frame p50 | 1.74 ms | 1.56 ms | −10.52% | −16.70 to −7.56% | 5/5 |
| Frame p95 | 5.55 ms | 3.87 ms | −29.75% | −57.55 to −26.40% | 5/5 |
| Frame p99 | 10.65 ms | 8.31 ms | −21.96% | −29.10 to −13.93% | 5/5 |
| JVM resident high-water mark | 1,076 MiB | 1,394 MiB | +30.14% | +1.24 to +35.38% | 0/5 |
| Median resident size inside replay | 1,074 MiB | 1,072 MiB | +0.19% | −5.43 to +17.05% | 1/5 |

The faster renderer finishes a fixed frame count sooner. Dividing each process's ticks by its measured interval gives 19.969 to 20.006 ticks per second. This replay does not measure equal simulated durations or tick cost under a heavy entity workload.

## Memory and test conditions

[Sampling](sampling.csv) covers the twenty distance-8 JVMs. An external reader checked the Java child's Linux VmRSS and VmHWM and the host's k10temp Tctl every half second. Peak RSS includes JVM heap, native memory and mapped pages for the whole process. The maximum recorded high-water mark can miss the final fraction of a second. The frame interval counts use thresholds of 1/30 s and 50 ms.

The [replay memory samples](replay-memory.csv) show that launches 2, 3 and 6 reached their high-water marks by 7.51 s. By the eight-second sample those three had fallen to 1,005–1,022 MiB. In launch 10, resident usage remained higher during the replay. To estimate resident memory during play, align the logged replay start with the JVM title uptime and take the median sample between three seconds after replay start and three seconds before replay end. The margin accounts for whole-second log timestamps. The figures show a higher startup peak and variation in later usage. They do not establish a memory leak.

A separate flat-world pair with GC logging enabled showed G1 expanding the modded heap to 971 MiB during large allocations. At 6.90 s the client's full collection reduced used heap from 755 to 86 MiB and total heap to 512 MiB. The stock run stayed near 533 MiB at the title. This diagnostic pair is excluded from the performance series. Attribution to a particular allocation site needs further measurement.

The test host used Arch Linux, OpenJDK 17.0.21.1, a Ryzen 7 5700U, integrated Radeon graphics, Mesa 26.3.1, AC power and the performance profile. Tctl varied from 64.125 to 101.375 °C across the two series. Runs alternated order on CPUs 0, 2, 4 and 6, with 512 MiB initial and 2 GiB maximum heap. Thermal conditions changed over time. Comparisons are local observations with five pairs, without a controlled cold OS cache. No VSync or frame cap was applied in the fixture.

## Installed profile

A fresh rebuild reproduced both JAR hashes above. A separate offline Prism launch loaded the pinned client and loader, activated the dirty renderer list, generation request index and save queue, loaded 121 chunks, cleared all queues, recorded 180 quiet frames and shut down at frame 1,473. Only the verified production JAR was copied into the dedicated **BTA Optimisations** profile. The profile contains no recorder, verification driver or experimental flags. Existing source instances and player worlds are outside the test area.

## Reproduction

Use the [Arch setup](verification.md) and keep the probe out of the player instance. The processor list below selects four local physical cores on the test machine. Select an equivalent set on another host. Each run creates new disposable game folders in `build/`. A is BTA Fabric without the optimisation mod, B includes it.

```sh
python3 build.py
python3 build.py probe
check_client() {
    tag=$1
    mode=$2
    shift 2
    taskset -c 0,2,4,6 python3 run.py --rd 4 "$@" > "build/$tag.log" &&
        python3 report.py "$mode" "build/$tag.log"
}
check_client default --exact --order AB --angles --packs
check_client natural --exact --order BA --verify --packs
check_client legacy --exact --order BA --legacy --verify --ordered
check_client world --exact --order AB --overworld --verify --population
check_client low --exact --order BA --overworld --verify --population --short-world --seed -39153
check_client fallback --exact --order BA --angles --gl41
check_client combined --exact --order AB --angles --packs --indirect --uniforms --cursor --gpu-upload --light-bounds
check_client closes --closes --order B --close-trial
check_client cross --cross --order BA --cross --overworld
taskset -c 0,2,4,6 python3 run.py --rd 16 --order B --overworld >build/scale.log
taskset -c 0,2,4,6 python3 run.py --rd 8 --order BAABBAABBA --overworld >build/stream.log
python3 report.py build/stream.log
python3 report.py --phases build/stream.log
saved=$(grep '^/' build/stream.log | sed -n '2p')
taskset -c 0,2,4,6 python3 run.py --rd 8 --order ABBAABBAAB --overworld --steady "$saved" --steady-frames 16384 >build/sustained.log
python3 report.py build/sustained.log
```

The cross-save check can take `--recorder /path/to/bta-timing-0.2.0.jar` if the external recorder is available. The recorded pair used this additional mod. It is unnecessary for ordinary play. The example chooses a new stock source for the replay. Actual replay runs shared an existing disposable stock save, which is excluded from the repository. The driver hashes and copies the full save before each replay.

## Interpretation

Each process runs in a new local game directory under a separate Linux network namespace. Sound uses the OpenAL null device. The checks cover the real mixer and stream worker but cannot establish physical speaker output or latency. The test resolution is 854 × 480 on a single integrated AMD GPU with Mesa. The OpenGL version override exercises the fallback on the same driver. The tests do not establish behaviour on every driver, multiplayer host, mod or shader pack.

The [earlier component tests](client-checks.md) compare different revisions. They cover travel, inventory, entity density, light removal, block and item edits, portal searches, UI and region writes. Their percentages cannot be added to derive an overall gain. See the [performance investigation](diagnostics.md) for the initial short-window slowdown and the reasons for measuring a longer fixed window.
