# Client performance and exact terrain checks

This build targets BTA 8.0.1 on Java 17 with BTA Fabric 0.18.4-bta.11. It works with the ordinary server. The [installed build](current.md) remains the comparison point. See [options](options.md) for the experimental switches.

## Startup sound buffers

The previous mod and stock each allocated 332 growing byte arrays of at least 512 KiB in the whole-file Ogg decoder. Those copies totalled 1,566 MiB in each recording. The two final large buffers contained only 18,079,744 bytes of audio. The mod had already reduced large ZIP directory allocations from 1,478 to 34 MiB. These are cumulative allocations from JFR outside-TLAB events in separate flat-world launches. They do not measure simultaneous memory use.

The decoder now joins detached packets once per page and joins the pages once per preload. A null page differs from an empty one. The file limit is checked after the original append points, even if the page is null. The pinned packet decoder returns a copy or null from its trim helper, including null on an exact fit. Its zeroed work array can be reused on the same thread up to 256 KiB. A class pin and an instruction check protect the primitive array allocation. The result arrays belong to the sound engine.

The verifier hashes the long resident effects and their formats. Four more effects are streamed page by page and compared with their corresponding resident bytes. Their buffer identities, OpenAL handles, volume and pitch are also checked. Another source runs through the real stream worker. All launches use the OpenAL null output.

## Experiments

**Build and upload.** A supported opaque section counts the cells with at least one exposed side. The adaptive policy keeps fewer than 256 candidates local. Larger jobs split near half the estimated work on a complete Y plane. A rejected worker handoff uses the same snapshot locally. The owner still joins, checks the live data and publishes at the original call. With paced GPU uploads a zero-wait fence test can select CPU expansion while the last GPU expansion is outstanding. The quick-load key, priority order, attempts, failed requests, deadlines and removals stay in BTA. No work moves to a later frame.

**Visibility.** Padded spatial parents share a negative frustum answer across contained terrain and entity boxes. The inputs are the six floats BTA passes to JOML after the live camera and renderer callbacks. A projection rebuild invalidates the parents. Exposing the mutable planes disables reuse. Audit mode also tests each rejected leaf. This hierarchy makes no occlusion decision through blocks. A traversal based on opaque connections alone cannot establish that an old or missing mesh is currently hiding a neighbour.

The particle path waits until all render callbacks have finished. It checks the actual linked vertex source before BTA deletes the shader handle. For the pinned billboard shader, identity model and supported perspective matrix, all four corners must have negative clip W with a margin. The bound covers both inverse-view axes. Uncertain inputs keep their instance. Compaction is stable, leaves at least one instance for the original draw setup and does not touch lit particles. The fixture includes a large billboard crossing the camera and eight views with full framebuffer and callback hashes.

**Simulation and light.** A parked local provider can combine the membership test and successful resident lookup under the map monitor. It updates the same last-query key and chunk. Random draws, biome and block updates, light merges, the twelve-box search and the 64-update timing checkpoints stay in Java. This is separate from the earlier disjoint-box experiment.

**Base terrain.** The optional worker uses a hidden, unshared GLFW context created and destroyed on the window owner. The version and visibility hints are the ones BTA has already set. It requires Linux, GL 4.3, shader int64 and little-endian buffers. The existing single base worker borrows this context only for a private dispatch. No render context, world object, registry or loaded chunk goes into the shader.

Java supplies the final double density lattice after both river stages. Each GPU invocation reproduces the Y, X and Z interpolation additions in order, jumps the 48-bit floor generator to the corresponding Java iteration and selects a block. A bounded-random rejection invalidates that entire dispatch. A separate CPU solve runs during GPU execution. All section storage, counts and IDs must match before publication. Audit also compares each interpolated double by raw bits and each floor roll, then compares the CPU result against the pinned terrain method. Unsupported, busy and failed jobs use CPU data. A disagreement disables the GPU path for that context. Surfaces, caves, decoration, lighting, saving and session ownership remain in Java.

This is a checked experiment with duplicate CPU work. The timing includes context setup, input transfer, GPU work, readback, comparison and the ordinary owner join. The shader does not generate climate, Perlin noise, rivers or features. The separate [mesh expansion](gpu-upload.md) path has no dependency on terrain compute.

## Measurement boundaries

The optional pipeline trace starts before world creation. A renderer's age starts at its first dirty mark and survives unsuccessful rebuilds. Reset ends the previous lifetime. Successful builds are tracked through their individual nonempty vertex entries to the first direct multi-draw containing each entry. An entry replaced before its first draw is counted separately, as is an entry still undrawn at the end. This measures CPU submission. It cannot establish monitor presentation, how many pixels a draw covers, or when every nearby surface was visible.

The byte counts come from the successfully staged vertex ranges, with separate maxima for an entry and a frame. They exclude VBO capacity, temporary heap storage and driver copies. Request and prepared-map ages are lower bounds from consecutive pre-swap observations of the same object. A job that exists only between swaps can be missed. Zero observed age does not imply zero wait. The report excludes these traces from ordinary timing comparisons.

The separate section-connectivity test reads a disposable rectangular save. It treats only the four pinned stone types as barriers. Each 16³ section records the pairs of faces joined through open cells. An exterior traversal follows those links across the grid. An independent voxel flood crosses at matching positions only. On the 361-column replay the graph admitted 5,607 of 5,776 sections, covering all 4,076 reached by the voxel flood. This is an intentionally loose upper bound on exterior connectivity in that model. It would be unsafe to hide live geometry based on this result. The graph runs only in the offline test.

## Focused trials

The first sound-only build `205bc62a` removed the growing whole-file arrays. In three alternating RD4 pairs against the installed build, title time fell 7.53% paired. The short flat stream p99 increased 16.50% in the median pair and increased in all three pairs. The median paired change in drain time was +5.66%. A second JFR profile still sampled packet allocation and packet concatenation inside the page reader. The final build addresses both sites.

The adaptive split trial used three JVMs and five warmed pairs per JVM. Each window rebuilt 192 sections and uploaded 53,351,424 bytes. Within-JVM median time changes were −0.03%, +3.11% and −2.06%. A paced upload diagnostic submitted 241 GPU jobs and used CPU expansion 41 times while a fence was busy. The light and simulation probe screen against the installed build reduced the warm lighting workload by 0.41% paired across three pairs, ranging from −9.42% to +10.51%. The first passes were 16.65% slower paired. That screen also included the initial sound and adaptive changes.

Two fresh RD8 pairs toggled the visibility experiment alone. Drain time changed by −1.10% paired and p99 by +2.40%, with both signs represented for each metric. FPS over the short quiet interval increased in both pairs. The screen cannot establish a sustained gain. All of these rendering and scheduling experiments remain opt-in.

## Verification

The final review rechecked 485 ordered comparison records across 22 stock and mod pairs. The count includes repeated tests in different configurations. The build also passed 23 Python tests and the Java suite with fixed and adaptive splits.

The production SHA-256 is `d11ff67018000c1d32ca16edcb6728e766a366d3699debd3f63bef50b3f8b943`. A second clean build reproduced it. The JAR contains 195 mod classes, three resources and no game code or assets. The 159 input pins include the Beta audio decoder. The [client and loader](current.md) hashes are unchanged. The offline Prism smoke used a disposable profile. It activated the three expected hooks, loaded 121 chunks and stopped after 1,408 frames with the last 180 clear.

The main matrix used driver `aa47b23cd090c33bc00b264933a9a6d90ba0e9ae44f31e0eb1c3270e4ceba445`. The LegacyUI clock correction, the isolated short-world retry and the timing runs used `89cbec5e2592f611e6c4660c61456242cfb7daa371e330f979d8ac51a6462cc9`. The final driver for controlled saves and the moving replay was `414fcb3bbaf2007d23a11f7da4bac27178a93bf0940b88edb4871c79a9213645`. Keep the driver out of player profiles.

| Disposable comparison | Matched records |
|---|---:|
| Default with pack changes, camera turns and movement | 71 |
| Default identity hashing and pack changes | 49 |
| HalpLibe, Mod Menu and LegacyUI at matched fade phases | 42 |
| Mesh upload fallback under a GL 4.1 limit | 63 |
| GPU mesh expansion, indirect submission, uniforms, cursor and light bounds | 71 |
| Adaptive split, paced upload, visibility and resident probes | 71 |
| Ordinary 256 and 128 high worlds | 7 each |
| Compute terrain, six seeds across the two heights | 7 each |
| Compute unavailable and injected bad output | 7 each |
| Compute terrain repeated with matched world time, item randomness and post-close region verification | 8 each |

The six compute cases used 12345, −1 and the minimum signed Java long at 256 high, and −39153, 1 and the maximum signed Java long at 128 high. Each included 64 generated chunks, shared-generator and eviction tests, 30 additional signed and boundary positions, 90 samples of the lattice before, between and after river modifiers, ordered decoration writes and final state. The Mesa 4.1 limit created no compute context. Flipping one bit in a private GPU result led to one rejection, no further dispatches and the same final world digests.

There were two failed initial checks during concurrent correctness runs. One short-world pair timed out after repeated returns to busy. The 156 GPU jobs it completed matched. A separate run at the same seed and timeout reached the required drain. The LegacyUI comparison differed in the hotbar and health area only. Both clients differed from the previous scene reference in 18,700 pixels. Inspection of the pinned add-on showed that it uses elapsed wall time since slot activity. The verification driver now supplies matched times to that method only, and compares three full RGBA frames with distinct fade values. Both ordinary scene images also matched the previous reference. No pixels are excluded.

The first comparison of saved payloads found different unload ticks. The short world at −39153 also differed in the motion and yaw of one dropped item at chunk (−612, 428). Both stock and mod exhibited variation between launches. Bytecode showed that the item constructor uses four calls to Math.random independently of the world seed. The final disposable population fixture starts both edits at world time 75,000 and supplies the same four random inputs to the live item constructor on the population thread. The other five seeds needed no item draws. Production has neither control.

After shutdown the verifier checks all 25 remote region slots for bounds, overlap and complete zlib streams. It hashes the lengths and full inflated NBT payloads in coordinate order. All 150 pairs of chunk payloads matched, including entities, rotations, motion, ticks, lighting and metadata. Region file timestamps and unrelated player-area chunks are outside this check. The six repeated cases matched 2,364 compute jobs covering 118,128,640 interpolated values, floor rolls and block choices.

Three same-save close and reopen cycles retained the changing marker. The external 0.2.0 recorder checked both directions of stock and mod save interchange, separately with ordinary generation and GPU terrain requested. All eight launches reopened or created their own disposable world and drained. The initial GPU launch generated 164 checked bases and the GPU-enabled reopen needed none.

## Fresh RD8 overworld

Five pairs in BAABBAABBA order, A stock and B the current defaults. The seed was 12345. All ten processes reached 361 chunks and 180 consecutive clean frames with the generation worker parked and no waiting writes. The two middle columns are independent medians. Changes and ranges are within-pair percentages. All launches used normal identity hashing and no audits or pipeline tracing.

| Metric | Stock | Current | Paired change | Range | Improved |
|---|---:|---:|---:|---:|---:|
| JVM to title | 13.884 s | 6.001 s | −56.78% | −57.82 to −53.34% | 5/5 |
| World to sustained idle | 27.691 s | 23.324 s | −18.19% | −24.21 to −7.21% | 5/5 |
| Streaming p95 | 9.607 ms | 8.725 ms | −11.22% | −19.96 to +6.51% | 4/5 |
| Streaming p99 | 18.661 ms | 17.020 ms | −5.48% | −12.30 to +0.68% | 4/5 |
| Final 179 intervals | 558 FPS | 590 FPS | +8.52% | −7.56 to +29.22% | 4/5 |
| Main thread allocation | 3,818 MB | 1,825 MB | −52.20% | −57.85 to −42.66% | 5/5 |
| JVM peak RSS | 1,092 MiB | 1,047 MiB | −3.48% | −5.06 to −0.85% | 5/5 |
| Whole process | 44.96 s | 32.30 s | −28.90% | −32.31 to −21.70% | 5/5 |

The median first clear tick fell from 448 to 397. The median number of subsequent interruptions fell from 23 to 12. The short quiet window is sensitive to normal world updates. This series ran between 79 and 95.5 °C Tctl. It does not establish that the audio change alone improved drain time.

## Saved RD8 replay

Ten fresh JVMs ran in ABBAABBAAB order from separate copies of stock save `7e2e9253f391afa0a41d3a0dc31d137aa5e7da1cef24007489698411b3ab7531`. Each required 180 clear frames before 16,384 measured intervals and another 180 after the window. The window includes renewed work. The two clients finish the same number of frames in different amounts of simulated time. Tick rates ranged from 19.956 to 19.998 per second.

| Metric | Stock | Current | Paired change | Range | Improved |
|---|---:|---:|---:|---:|---:|
| FPS | 565.89 | 616.19 | +10.48% | +5.33 to +15.19% | 5/5 |
| Frame p50 | 1.469 ms | 1.364 ms | −7.73% | −8.47 to −2.00% | 5/5 |
| Frame p95 | 3.187 ms | 2.474 ms | −22.40% | −26.75 to −16.97% | 5/5 |
| Frame p99 | 7.977 ms | 7.711 ms | −5.30% | −20.56 to −2.89% | 5/5 |
| JVM peak RSS | 1,089 MiB | 1,032 MiB | −5.31% | −18.91 to +52.40% | 3/5 |
| Median RSS inside replay | 1,070 MiB | 1,029 MiB | −3.20% | −5.48 to +48.21% | 3/5 |

The previous large startup array copies are absent from the new JFR recording. Two modded replay processes still grew substantially later. Launches 2 and 10 were below 1,010 MiB at 15 seconds, reached about 1,550 MiB by 40 seconds and peaked at 1,572 and 1,632 MiB respectively. The other three peaked at 1,030–1,032 MiB. Both higher observations are included. Temperature during this batch was 77.375–96.25 °C. A process high-water observation cannot identify the retained objects or establish a leak.

## Terrain compute cost

Two fresh RD8 pairs in ABBA order used the same production JAR on both sides. Only B requested terrain compute. Both rendered the ordinary game throughout. The 545 and 535 matched dispatches include work outside the final resident set. Together they sent 7,162,560 bytes and read back 283,115,520 bytes. The worker spent 1.90 and 1.92 s inside the context lease, including CPU verification. This is elapsed worker time and can overlap other work.

| Metric | CPU | Checked GPU | Paired change | Range |
|---|---:|---:|---:|---:|
| Sustained drain | 22.889 s | 22.570 s | −1.20% | −9.97 to +7.57% |
| Streaming p99 | 15.045 ms | 15.471 ms | +2.82% | +2.28 to +3.37% |
| Final 179 intervals | 646 FPS | 632 FPS | −2.08% | −4.03 to −0.12% |
| Main thread allocation | 2,020 MB | 2,483 MB | +25.28% | +11.17 to +39.39% |
| JVM peak RSS | 1,039 MiB | 1,054 MiB | +1.38% | +1.37 to +1.39% |
| Whole process | 31.427 s | 31.318 s | −0.26% | −6.23 to +5.72% |

A separate BAAB diagnostic included the pipeline observer. The first terrain submission arrived in frame one in all four processes, 1.925 and 2.188 s after CPU world setup began versus 2.444 and 2.492 s with compute. Paired time increased 20.43%. Time from dirty mark to first draw at p95 increased 9.30% paired. Builds can wait for missing chunks, and an entry can remain outside the camera after a successful upload. These distributions include the initial backlog.

| Observation | CPU runs | Checked GPU runs |
|---|---:|---:|
| Successful rebuilds | 5,508 / 5,434 | 5,435 / 5,470 |
| Unsuccessful rebuild calls | 4,076 / 4,465 | 4,662 / 4,945 |
| Dirty to successful rebuild p95 | 21.018 / 20.884 s | 21.080 / 20.710 s |
| Dirty to first draw p95 | 6.132 / 6.422 s | 6.929 / 6.783 s |
| First submissions | 980 / 939 | 914 / 947 |
| Replaced before first draw | 346 / 298 | 322 / 338 |
| Still undrawn at drain | 892 / 892 | 892 / 892 |
| Maximum observed request age | 36.0 / 52.0 ms | 64.6 / 65.7 ms |
| Maximum observed prepared age | 45.8 / 84.7 ms | 44.8 / 46.2 ms |
| Total staged vertex bytes | 121,730,448 / 111,204,744 | 116,888,688 / 114,770,208 |

The largest successful entry was 656,544 bytes. All four runs peaked at 2,320,416 vertex bytes in a frame. Live simulation led to different update and upload counts over the same footprint. Neither series supports enabling checked compute for performance.

A separate replay with GC logging reproduced 1,559 MiB peak RSS and 1,541 MiB median RSS inside the window. G1 grew the committed heap from 512 to 1,127 MiB at 16.005 s, well after the title at 6.187 s. At 36.820 s a young collection took usage from 649 to 167 MiB and retained the 1,127 MiB heap. The client's shutdown collection at 58.692 s brought used heap down to 94 MiB and committed heap to 512 MiB. This shows one mechanism for late growth in the diagnostic process. No GC logging was active in the timed pairs. Heap settings were unchanged throughout.

## Direct comparison with the installed mod

Both sides used the same new driver. A was the archived production JAR from `31eabfc` with SHA-256 `bcca4495bb9dcffee40c21a15ebecc4b10c0769c5bc2294c72a8974c25dbb991`. B used this phase's defaults. The five fresh pairs ran in ABBAABBAAB order and the five saved pairs in BAABBAABBA order. The initial two pairs per workload were extended by three more after other diagnostics. The replay extension lost a process to SIGTERM before its window. The interrupted pair was discarded and restarted in the same order. The observer associated each completed run with its own samples. Tctl ranged from 67.375 to 98.75 °C.

| Metric | Installed | Current | Paired change | Range | Improved |
|---|---:|---:|---:|---:|---:|
| JVM to title | 6.640 s | 6.000 s | −9.64% | −14.71 to −3.08% | 5/5 |
| Sustained drain | 22.763 s | 22.419 s | +1.20% | −24.32 to +7.74% | 1/5 |
| Streaming p99 | 16.328 ms | 16.010 ms | −0.69% | −6.11 to +20.66% | 3/5 |
| Main thread allocation | 1,867 MB | 1,884 MB | +2.95% | −19.60 to +49.74% | 2/5 |
| Fresh peak RSS | 1,113 MiB | 1,025 MiB | −8.71% | −33.84 to +50.39% | 4/5 |
| Whole fresh process | 32.93 s | 31.51 s | −1.16% | −19.49 to +1.60% | 4/5 |
| Replay FPS | 605.04 | 596.33 | −0.55% | −1.74 to +0.89% | 2/5 |
| Replay p95 | 2.603 ms | 2.669 ms | +2.56% | +1.28 to +2.89% | 0/5 |
| Replay p99 | 7.235 ms | 7.470 ms | +0.11% | −2.68 to +3.89% | 2/5 |
| Replay peak RSS | 1,228 MiB | 1,053 MiB | −13.67% | −27.46 to −6.27% | 5/5 |
| Median RSS inside replay | 1,075 MiB | 1,048 MiB | −2.31% | −19.02 to +0.20% | 4/5 |

This phase's strongest results are earlier title readiness and lower replay peaks. The slightly higher replay p95 repeated across all five pairs. Four fresh pairs took longer to stay clear, despite the lower independent median. The median number of returns to busy rose from 9 to 14. The data do not identify a single cause of the frame-time change. The stock comparisons include earlier work, so their larger gains cannot be attributed to this phase.

The single default RD16 run reached 1,225 columns, took 154.591 s to sustain idle and ended after 29,906 frames at a sampled high-water mark of 1,111 MiB. The installed build's earlier single run took 145.61 s. These were separate load checks under different conditions. High-distance speed and other hardware remain open.

The ordinary saved replay already had its terrain on disk. Two BAAB pairs with compute requested made zero dispatches in both B processes. Paired FPS changed by −4.96% and p99 by +6.26%. These timings include context lifetime and run-to-run variation. They cannot measure active terrain computation.

Two further ABBA pairs used the final driver and moved three chunks west at interval 512 and three south at interval 8,192. Both sides verified all 361 resident coordinates at each move and at interval 16,384, then drained again. B matched 185 and 189 GPU results, sending 2,480,368 bytes and reading 98,041,856 bytes while rendering the world. FPS changed from 533.58 to 516.64, −3.17% paired [−3.83 to −2.52%]. Frame p95 changed by +6.42% and p99 by −0.39% [−5.95 to +5.17%]. Peak RSS rose 20.63% paired [+1.07 to +40.19%]. This workload uses two fixed position changes. Continuous flight remains unmeasured.

## Reproduction

Use [the setup instructions](verification.md) and an unused output prefix. Start with the ordinary matrix and save checks in [the installed build report](current.md). The current verification driver also compares the intermediate river fields, signed boundary coordinates, billboard frames and the fully serialized remote area. Only the verification modes use controlled inputs. Repeat timing separately with normal JVM identity hashes and the default 512 MiB initial and 2 GiB maximum heap.

The following Bash commands use a frozen copy of the new mod as A to isolate individual experiments. For a stock comparison omit the baseline option. For the previous mod, use the archived JAR with the original filename. The replay argument must be a complete disposable stock run produced by this driver at RD8. The comparison above used the same recorded save digest for all stationary and moving replays.

```sh
python3 build.py
python3 build.py probe
mkdir -p build/reference-phase
cp build/libs/bta-optimisations-0.1.0.jar build/reference-phase/
reference=build/reference-phase/bta-optimisations-0.1.0.jar
client=(taskset -c 0,2,4,6 python3 run.py)
"${client[@]}" --rd 4 --order BA --angles --packs --adaptive --pace-uploads --visibility --probes >build/visual.log
python3 report.py --exact build/visual.log
"${client[@]}" --rd 4 --order B --adaptive-trial >build/split.log
python3 report.py --meshes build/split.log
terrain_case() {
    local label=$1
    shift
    "${client[@]}" --rd 4 --order BA --overworld --verify --population --gpu-terrain "$@" >"build/$label.log" &&
        python3 report.py --exact "build/$label.log"
}
terrain_case extended
terrain_case short --short-world --seed -39153
terrain_case minimum --seed -9223372036854775808
terrain_case maximum --short-world --seed 9223372036854775807
terrain_case negative --seed -1
terrain_case positive --short-world --seed 1
terrain_case unsupported --gl41
terrain_case corrupt --terrain-fault
measure() {
    local label=$1
    shift
    python3 observe.py "build/$label-samples.csv" "${client[@]}" --rd 8 --overworld "$@" >"build/$label.log" &&
        python3 report.py --samples "build/$label-samples.csv" "build/$label.log"
}
measure fresh --order BAABBAABBA
python3 report.py --phases build/fresh.log
saved=$(grep '^/' build/fresh.log | sed -n '2p')
python3 readbench.py --connectivity "$saved"
measure replay --order ABBAABBAAB --steady "$saved" --steady-frames 16384
measure compute --order ABBA --baseline "$reference" --gpu-terrain
measure compute-replay --order BAAB --baseline "$reference" --gpu-terrain --steady "$saved" --steady-frames 16384
measure moving --order ABBA --baseline "$reference" --gpu-terrain --steady "$saved" --steady-frames 16384 --moving-replay
"${client[@]}" --rd 8 --order BAAB --overworld --baseline "$reference" --gpu-terrain --pipeline-trace >build/ages.log
python3 report.py --pipeline build/ages.log
```

The Linux observer samples only direct Java children running in the project's disposable game directories. It reads VmRSS, VmHWM and optional k10temp every half second. A final increase after the last sample can be missed. Replay medians use the JVM title uptime and whole-second replay marker, excluding three seconds at each end. Main allocation is a thread counter for the measured world session, excluding worker and startup allocations. The GPU, CPU count, AC power, resolution, null sound device and OS were the same as in the previous report. No tests here establish physical audio latency, universal GPU support, arbitrary third-party content, multiplayer timing or power-loss durability.
