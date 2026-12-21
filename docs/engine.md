# Java engine pass

The [frame renderer follow-up](frame-renderer.md) covers the subsequent traversal replacement, new measurements and resolved verification gaps.

The control is the merged client at `bcd9c58`. The server, installed Prism profiles and release artifacts are unchanged. The mod targets the pinned BTA 8.0.1 client on Java 17. There is no Rust dependency.

The RD8, RD16, RD32 and lifecycle measurements below use the final scheduler at `e695646`. After those runs, `4ef419a` changed only the dense item and boat grid in production. The later JAR was tested separately against the merged build for queries, graphics and save behavior. The entire distance matrix was not rerun after this grid-only change.

## What moves off the critical path

* **Entry and travel.** In the pinned `prepareLevel` the 17×17 loop reports progress 289 times. With no player, the threaded client admits only a forced 5×5 square unless it already has the column or is finding spawn. The patch bypasses only provable empty probes. Player restoration, dimensions, loaded hits, spawn search, lighting and the post-load tick keep their original paths. Two disk readers give the forced square priority across region boundaries. A blocking read takes a completed, byte-validated page or decodes the actual sector itself. Shutdown cancels outstanding interest and joins both readers.
* **Provider.** A coordinate-checked 64×64 table accelerates positive resident lookups. The map remains authoritative for order, misses and eviction. The final scheduler allows extra passes once the view has used a mesh worker or crossed 8,192 pending sections. Experimental insertion enables them immediately. Above 128 pending sections a call can run up to 12 ordinary selection passes within a 0.7 ms soft budget. A stalled pass stops the loop. Each pass completes any jobs that it owns. The first pass, a single long rebuild and BTA's near pass can exceed this budget.
* **Experimental insertion.** `-Dbtaopt.frameStreaming=true` admits up to six prepared columns before the frame's light update, with a 1.5 ms soft deadline, a 48-column producer limit and the original map lock and traversal. It checks the current world, validity, lighting backlog and pause state. It never calls a second world tick. The original simulation still owns deferred neighbor decoration, eviction and counters. Earlier residency can change the population and spawn sets available to a given tick. Keep this switch off when comparing exact gameplay. A blocked or invalid head stays for the tick path.
* **Generation and decoration.** Existing independent density and base terrain jobs remain in use. New overworld dirt and gravel predictions replay the private JDK random stream to its exact draw count and calculate ellipsoid coordinates in a single bounded worker. Only the original decorator queries and mutates blocks. Position and stream checks precede use. Random calls, repeated coordinates and callbacks keep their order. The worker has no world reference. A busy worker or mismatch uses ordinary placement. Other features still use BTA's live neighbors, immediate updates and global falling-block state. Moving the entire decorator to another thread would race those fields.
* **Lighting.** For a new column the height scan overlaps direct sky preparation on read-only block arrays. Private light pages join before the column escapes. Existing light bytes and ceiling worlds use the ordinary path. Relaxations can reuse the center section at vertical seams, with separate lookups across the boundary. `-Dbtaopt.packedLights=true` additionally packs older boxes into two words, retaining the twelve mutable merge candidates and BTA's LIFO, recursion and 64-update time checks. Splitting increases and decreases into separate live queues would change the per-step trace.
* **Closing.** On an eligible pause-menu exit, player and level metadata, save eligibility and FIFO admission remain on the game thread. The generation worker is stopped before the new read barrier goes live. The existing save thread then owns the whole intact closing world through the last NBT capture. No chunk is unloaded during capture. Once capture finishes, the game thread can run the original unload, skin and entity callbacks at a menu tick or on a conflicting operation. Only sealed bytes reach the compression workers. Reads, session locks, reopen, rename, delete and shutdown wait through ordered publication. A failed publication prevents conflicting operations. On Linux a detached batch collects the final metadata rename results and region paths, then forces these files and their containing directories behind publication. A missing metadata receipt or force error latches failure. The measured force covers that admitted batch. Earlier checkpoints, unrelated saved data and other save paths do not acquire this guarantee. A force is not an atomic multi-file transaction or a power-loss test. Portal transitions retain their original synchronous path. `-Dbtaopt.disable.detach=true` isolates the handoff.
* **GPU.** The two fenced rings now submit a frustum-only command buffer before graphics. All of its dispatches read only host-written immutable inputs and write disjoint ranges. One compute-to-indirect barrier covers them. Live depth tests remain inline. Lists under 16 entries use CPU assembly. Their retained commands do not depend on camera changes. A homogeneous corner-table list uses a vertex shader with no raw vertex fetches. The packet revision, ordered starts, counts and generation mode guard reuse. Upload exhaustion advances to the next fenced slot without waiting for the whole queue and preserves the reserved prefix. Presentation is queued before waiting for the next slot.
* **Repeated draws and startup.** Each slot can keep 256 small streams. A hash selects a page, then all raw bytes and the vertex layout must match. A used page cannot be overwritten in that submission. This works across GUI, font, particle and uniform streams without caching a screen or slowing down animations. The optional adjacent triangle experiment (`-Dbtaopt.immediate=true`) flushes on every relevant state change. Compiled Vulkan stages use bounded local pages keyed by lowered source, stage, compiler options, format and runtime. Bad lengths, checksums and keys miss. Native objects, live state and handles are never restored from disk.

## Source review

The architectural references were Rust Edition `664781c` and the pause transition at `0b7245b`. Its simulation ensures the spawn and restored player columns. Its streaming pool can transfer owned results to a six-column, 1.5 ms insertion loop. Its save gate can move a session and join it by path. BTA shares a region cache and runs callbacks that release client resources, so the Java barrier covers all pending publications and retires those callbacks on the owner.

| Reference | Decision |
|---|---|
| [Nvidium](https://github.com/MCRcortex/nvidium/blob/f2028b2ba9a5dc95d69e73a9eaeadcb447367d7d/src/main/java/me/cortex/nvidium/RenderPipeline.java), [Natrium](https://github.com/Bestsoft101/Natrium/blob/96c031692b99d1d66eb638413f4bdc01144b04f1/src/b100/natrium/MultiDrawRenderList.java), [SmoothBeta](https://github.com/mineLdiver/smoothbeta/blob/2b024ea6fe718044a72ba1edb8d7b9a75019817b/src/main/java/net/mine_diver/smoothbeta/client/render/RenderRegion.java) | Group visibility commands, retain exact region-relative geometry and ordered multi-draw lists. No vendor-only extension. |
| [Voxy](https://github.com/MCRcortex/voxy/blob/1db539c05e86e9d655f4ba4af1a349ef239c938f/src/main/java/me/cortex/voxy/client/core/rendering/util/UploadStream.java) | Retire upload ranges with their slot fence. No additional buffered frame or LOD. |
| [ImmediatelyFast](https://github.com/RaphiMC/ImmediatelyFast/blob/1c7a1d304fa38e7840e4697f4b578d84927cb015/common/src/main/java/net/raphimc/immediatelyfast/feature/sign_text_buffering/SignTextCache.java), [Exordium](https://github.com/tr7zw/Exordium/blob/5f51914269f317e8733694d241a016fa43bac4c3/src/main/java/dev/tr7zw/exordium/components/BufferedComponent.java) | Reuse exact streams across submissions. Preserve sign buffers, model transforms, packet order and immediate invalidation. |
| [EntityCulling](https://github.com/tr7zw/EntityCulling/blob/9d0d4c13f7df21eaab01fa694b9a5fc9b72f8f73/EntityCulling-Versionless/src/main/java/dev/tr7zw/entityculling/versionless/occlusionculling/OcclusionCullingInstance.java), [MoreCulling](https://github.com/fxmorin/MoreCulling/blob/8b7cd6079f464c05f08edd1e8b376dd8b0610bc0/common/src/main/java/ca/fxco/moreculling/mixin/TextureAtlasSprite_opacityMixin.java) | Existing conservative frustum parents, packed face direction masks and opaque neighbor checks remain. The pinned entity shader discards on alpha. A CPU wall test based on collision boxes cannot prove coverage of poses, names, held items and effects. No additional whole-entity or partial-alpha face rejection was enabled. |
| [Lithium](https://github.com/CaffeineMC/lithium/blob/ebae7d236cb78b2fbf7b5a67b010da154398bb15/common/src/main/java/net/caffeinemc/mods/lithium/common/tracking/entity/SectionedEntityMovementTracker.java) | Invalidate empty cell proofs on movement, resize and structural changes. Dense exact boat lists use a separate ordered collision grid. Unknown entities stay live. |
| [C2ME](https://github.com/RelativityMC/C2ME-fabric/blob/c11406a0927eec03b4d686453c8e331839d02968/c2me-base/src/main/java/com/ishland/c2me/base/common/scheduler/SchedulingManager.java) | Prioritize blocking spawn reads and bound speculative work. Never reorder authoritative writes by worker completion time. |
| [Starlight](https://github.com/PaperMC/Starlight/blob/cca03d62da48e876ac79196bad16864e8a96bbeb/src/main/java/ca/spottedleaf/starlight/common/light/StarLightEngine.java), [Shineko](https://github.com/DanyGames2014/Shineko/blob/f96233624e8e7c612f1a12775c99bfd4ad859186/src/main/java/net/danygames2014/shineko/thread/ShinekoLightThread.java) | Parallel initial sky, seam reads and optional packed queue. Keep owner-side batches and listener order on live changes. |
| [ModernFix](https://github.com/embeddedt/ModernFix/blob/cacfbcdfa7e9393a4c4da33be7a884d54bcb0aac/src/main/java/org/embeddedt/modernfix/common/mixin/perf/climate_column_cache/NoiseChunkMixin.java), [FerriteCore](https://github.com/malte0811/FerriteCore/blob/0cef1f2add1f1329aa6e690e8e292acd625c5c6d/Common/src/main/java/malte0811/ferritecore/impl/BlockStateCacheImpl.java) | Keep vertical climate reuse. Share identical immutable face records within the model epoch. No shared mutable block bounds. |

## Reproduction

Use a unique disk-backed `BTA_BUILD_DIR` under `~/.cache`, with the three pinned LWJGL files in its `vulkan/` subdirectory. Freeze each build with the original JAR filename in a different directory. Use `python3 build.py`, `python3 build.py vulkan` and `python3 build.py probe`. From the checkout run the following for each pair.

```sh
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 8 --render-route
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 4 --lifecycle --overworld --native-spawn
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 4 --lifecycle --overworld --travel
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 4 --lifecycle --quit-trial
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 4 --drop-trial
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 8 --overworld --steady "$saved" --long-replay
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 8 --overworld --steady "$saved" --long-replay --moving-replay --steady-frames 16384
```

The saved routes require a disposable save from the current build directory. Add `--atlas-source "$preparedDirectory"` to the native-spawn route for a prepared-cache comparison. Repeat the flat route at RD16 and RD32. Each driver invocation writes four distinct launch logs and its validated CSV under the build directory. For each other test use the same private desktop and shared lock as the script. Use one process per observation and `--order B --candidate "$jar"` on both arms so both select Vulkan. Keep `--vk-profile`, `--vk-inline`, `--jit-profile` and validation runs out of primary timings. The single GPU timestamp pair brackets each queue submission including any visibility work. These samples can overlap and do not measure physical input-to-photon latency.

## Checks and interpretation

The host was the Arch Linux Renoir machine with RADV, HotSpot 17 and Fabric Loader 0.18.4-bta.11. Each launch used a new hidden desktop inside `agent-gui` and a private Xwayland with acceleration. The shared lock enclosed desktop creation through service exit. Timings use 854×480, CPUs 0,2,4,6, no cap or VSync, the fixture's original 512 MiB initial and 2 GiB maximum heap, and no profiler. All runs used the same tiered compiler defaults. A cold process starts with empty application caches, with no attempt to evict the operating system's page cache. A warm process receives the same prepared files in each arm. Neither is a resident process.

The performance windows start after 180 quiet samples and require a second drain, worker sleep, empty queues and a complete footprint at exit. The Creative camera advances 1,024 intervals in each window. Survival uses a common, digest-checked RD8 snapshot for 4,096 stationary or 16,384 moving intervals. The live clock means two processes can perform different numbers of ticks, spawns and rebuilds. The short Creative window can also start much earlier in HotSpot compilation when terrain loads faster. Reported means give each launch equal weight. Each matrix contains two opposite-order pairs. The sample size cannot establish a stable effect across machines.

### Correctness

The final clean rebuild reproduced the standard JAR, Vulkan JAR and probe byte for byte. Both passed the Java checks and 41 Python tests. The added checks cover 20,000 packed queue entries with live merge-window mutations, removal of an old prefix, signed coordinates, fallback for unrepresentable positions, 6,553,600 direct sky cells and 100 seeded decorator streams with reseeding. The Vulkan audit checked 611 transformed calls in 62 client classes. The direct launches disabled the OpenGL library. The synchronization validation layer was unavailable.

The stock and modified overworld pair matched all eight checks including 64 generated chunks, concurrent density, reuse, rivers, boundaries, overlay writes, 25 populated chunks and 25 decompressed save payloads. Both recorded 64,206 population writes and 388 overwrites. The accelerated decorator reported more than 100 ordered placements. These fixtures do not exercise every biome or every possible interleaving.

[RGB comparison of 78 frames](engine-pixels.csv) uses the same updated probe on the merged build and the corner-table build. All 48 motion frames, all 11 Photo Mode views, the eight angles and the scene matched in RGB. One pad image differed at 11,604 pixels by one channel level. Three weather images differed at 670, 544 and 496 pixels, with no channel difference over 40. Full hashes matched 93 of 98 records. Both differing pad hashes and all three weather hashes remain failures under the exact rule. The test also exercised transparency, lighting, a negative seam, edits, teleportation, animated textures, pack reloads and actual screenshot readback. The new build finished with zero stale presentations, pending jobs and tracked device bytes.

An earlier three-render inventory test failed repeatedly. Diagnostic readbacks from two builds found the same 37,175 background channels changed by one, with identical alpha and no changes in the central panel. The updated probe retains the opening hash, checks that opening against the next three renders and still requires exact equality between the settled original and restored frames. It rejects even one changed channel in the central rectangle, alpha changes, or a larger change outside. The opening difference was zero in the control. The earlier corner-table build reproduced the change.

The [final scheduler comparison](engine-final-pixels.csv) and [ordered check records](engine-checks.csv) matched 95 of 98 full hashes and 75 of 78 RGB frames. The opening inventory had zero changed channels on both builds. The only differences were 69, 80 and 48 of 409,920 pixels in the three weather views. Of these, 8, 4 and 2 pixels had a channel difference over eight. None exceeded 40. Weather still fails exact equality. These comparisons use the merged Vulkan client as the control. They do not establish pixel identity to stock OpenGL. Both arms also passed 2,048 ordered collision checks with 16 moving boats, including moves into previously empty positions and removal followed by reinsertion.

### Vulkan diagnostics

The [diagnostic counters](engine-profiles.csv) record the separate binary and mode for each trace. On one RD8 launch with the per-list diagnostic switch, 5,288 dispatches interrupted 5,056 active passes and 2,234 rejected nothing. With the grouped path and small-list threshold, 2,818 dispatches went into 1,422 groups, with zero active pass breaks and 283 lists rejecting nothing. Mean GPU timestamp intervals per presentation were 0.947 and 1.009 ms. Acquire, submit and present calls averaged 0.051/0.077/0.018 and 0.054/0.079/0.019 ms. Entity submissions differed by nearly 3× between these two processes. This comparison establishes fewer pass interruptions. It cannot establish a GPU-time win. No ring flush occurred during either timing route. The all-effects check flushed the ring three times. Retaining small streams avoided 80.6 MB of staging over the grouped diagnostic process.

The later corner-only build's CPU command route averaged a 1.220 ms timestamp span per presentation versus 1.298 ms with grouped compute, with 15,349 versus 16,644 entity draws. There was no ring exhaustion. Keep the CPU route available by omitting `--vk-cull`. A separate `--render-profile` pair on the final scheduler covered 2,048 opaque and 2,048 translucent terrain passes per process. Mean/median/p99 CPU times in microseconds were 34.96/30.14/152.36 on the control and 34.42/20.86/142.54 on the candidate. Corresponding device times were 199.20/149.32/1,196.52 and 176.37/147.08/1,081.49. The graphics-pass interval excludes work moved to the visibility preamble. The full submission samples include it.

In separate flat JFR and compilation traces, the merged build spent 4,905 frames reaching the measured windows and the accelerated selection build spent 1,154. Initial sampled allocation weight fell from 232.29 to 121.41 MB. In the 2,048 measured intervals, weights were 75.85 and 72.78 MB with 33 and 31 deoptimizations. A 16.85 ms collection occurred only in the control. Initial sky pages were still prominent on the candidate. The measured window still sampled descriptor allocation and mob spawn work. Sampling includes background threads and is sensitive to launch length.

The optional triangle merger combined zero draws on the flat and all-effects diagnostics. The tested GUI and font calls changed state or failed the interleaved triangle criteria. Entity and particle callbacks still run. Keep this path experimental. The benefit measured here is stream reuse. More aggressive merging needs a real compatible run and independent pixel and CPU evidence.

## Results against the merged build

[Per-launch renderer CSV](engine-render.csv) includes the complete SHA-256 of each mod, probe and saved snapshot, frame windows, stalls, allocations, RSS and GPU counters. [Lifecycle CSV](engine-lifecycle.csv) includes the coverage checks. [Exploratory launches](engine-trials.csv) are separate. Timings below are arithmetic means in milliseconds unless stated otherwise.

### Final scheduler

Each timing or throughput cell shows the merged control followed by the candidate. The renderer's first interval is the first frame timestamp from the start of this fixture. The lifecycle observer below separately measures the first playable view. Drain is the first of 180 quiet frames. Both timings exclude JVM startup. These rows compare **the same two production JARs** throughout. The final scheduler is `e695646`. The probe and final item-grid follow-up are identified separately below.

| Scheduler workload | FPS | p99 ms | First interval ms | Drain s | Peak RSS MiB |
|---|---:|---:|---:|---:|---:|
| RD8 flat stationary | 899.5 → 831.1 | 3.85 → 3.81 | 354 → 420 | 7.79 → 8.05 | 969 → 988 |
| RD8 flat moving | 587.5 → 632.3 | 4.97 → 4.51 | same launch | same launch | same launch |
| RD8 saved stationary | 835.5 → 824.4 | 5.08 → 4.38 | 470 → 518 | 15.13 → 12.02 | 1,017 → 963 |
| RD8 saved moving | 618.5 → 636.4 | 7.45 → 6.91 | 482 → 478 | 15.18 → 12.37 | 1,067 → 1,067 |
| RD16 flat stationary | 926.4 → 970.9 | 3.84 → 3.73 | 405 → 441 | 39.85 → 31.38 | 1,022 → 1,039 |
| RD16 flat moving | 506.1 → 510.5 | 5.50 → 5.10 | same launch | same launch | same launch |
| RD32 flat stationary | 317.7 → 676.2 | 6.96 → 4.47 | 451 → 436 | 213.61 → 156.25 | 1,339 → 1,319 |
| RD32 flat moving | 241.5 → 250.4 | 7.77 → 6.68 | same launch | same launch | same launch |

Both final saved motion pairs improved FPS and p99. Across 32,768 measured intervals per build, frames over 33⅓ ms rose from 7 to 8. Both arms had three over 50 ms. The worst interval fell from 72.1 to 70.1 ms. Total process staging per launch fell from 689 to 405 MB and compute dispatches from 17,075 to 7,226. Both stationary pairs improved p99 and lost FPS. In the RD16 flat trials both pairs improved stationary FPS and both p99s. Moving FPS fell in the first pair and rose in the second. The control and candidate had zero intervals over 33⅓ ms in either RD16 window.

At RD32 both pairs drained 4,489 columns sooner and improved moving p99. Both also showed higher moving FPS, by 0.2% and 7.1%. The stationary mean is highly sensitive to the control. Its two launches measured 258.5 and 376.9 FPS against 650.9 in the earlier series. The two candidate launches measured 678.2 and 674.2. All runs passed the same coverage and idle criteria. The 1,024 stationary intervals included 79 and 55 ticks on the controls, versus 30 and 31 on the candidates. A 507.6 ms outlier occurred in the fourth launch *before* the stationary window. It cannot explain the window difference. Do not extrapolate the apparent twofold stationary improvement. The RD32 moving change also reversed direction between series.

### Iteration and ablations

The first comparisons used different checkpoints as the code evolved. The first renderer checkpoint `770ec546` used the large-queue scheduler for all active scenes and attempted adjacent merging. The next, `a53e40b2` at `ac73c37`, added the corner-table specialization and disabled the ineffective merging experiment. The save checkpoint `0a2ba56b` at `0e0e90d` added the Linux force barrier. The scheduler build `21edeff3` kept the single-pass scheduler on small, owner-only queues. Do not interpret rows from different checkpoints as a single simultaneous measurement of the final JAR.

| Series | FPS control → candidate | p99 control → candidate | Initial drain seconds control → candidate |
|---|---:|---:|---:|
| RD8 flat stationary, final | 899.5 → 831.1 | 3.85 → 3.81 | 7.79 → 8.05 |
| RD8 flat moving, final | 587.5 → 632.3 | 4.97 → 4.51 | same launch |
| RD8 saved stationary, save checkpoint | 874.1 → 869.7 | 5.15 → 4.35 | 15.77 → 12.06 |
| RD8 saved moving, save checkpoint | 649.4 → 660.6 | 7.36 → 6.93 | 15.10 → 12.42 |
| RD16 flat stationary, first checkpoint | 987.4 → 848.7 | 3.70 → 4.26 | 38.90 → 31.30 |
| RD16 flat moving, first checkpoint | 510.9 → 512.1 | 5.31 → 4.99 | same launch |
| RD32 flat stationary, corner-table checkpoint | 650.9 → 672.9 | 4.63 → 4.27 | 213.52 → 156.93 |
| RD32 flat moving, corner-table checkpoint | 252.7 → 243.9 | 8.21 → 7.55 | same launch |

The first RD8 flat comparison lost 17.2% stationary and 12.2% moving FPS. The next one lost 22.0% and 2.8%. The two single-pass ablations measured 652 and 669 moving FPS. The final RD8 flat comparison gained 7.6% moving FPS and improved moving p99 by 9.2%, with both pairs agreeing. Its controls were slower than in the first series. Stationary FPS fell 7.6%, first-frame intervals grew from 354 to 420 ms and average peak RSS grew 2%. There were no intervals over 33⅓ ms in either final flat window. The renderer staged 33% fewer bytes over similar presentation counts. The change is a tradeoff.

In the first RD8 saved pairs, stationary FPS rose from 815 to 828 and moving FPS from 647 to 652. Both p99s improved. At the save checkpoint the candidate lost one FPS comparison by 0.1% and won the other by 3.6%. Staged bytes per process fell 46.8%, average peak RSS rose 1.1% and the worst interval grew from 72 to 75 ms. Intervals over 33⅓ ms totaled 11 and 10, while those over 50 ms went from one to two. At RD32 the corner-table checkpoint cut 26.5% off drain but added 77 ms to the first interval. Its worst peak RSS was 1,452 MiB versus 1,360 MiB.

With experimental frame insertion, two RD32 runs on different checkpoints drained in 28.42 and 26.38 seconds and the latter adopted 3,987 of 4,489 columns between ticks. Two RD16 runs drained in 7.46 and 7.38 seconds. The later RD16 run measured 427 moving FPS with a 6.37 ms p99. These are independent observations. They neither establish a matched speedup nor certify identical simulation. A Nether round trip kept the marker with this option on.

### Storage

Both directions of stock and modified overworld save interchange reopened and fully drained. Three same-client closes and reopens passed. An injected timestamp failure blocked reopening and deletion. An exit at the first menu swap was followed by a stock JVM recovering all 81 edits. The Linux force build repeated the timestamp failure and stock-after-exit tests. The interrupted-wait and publication-order tests exercise the fence in isolation.

| 81 edits, immediate reopen | Control | Force build |
|---|---:|---:|
| Click handler | 80.5 | 21.6 |
| Click to menu swap | 138.9 | 150.3 |
| Last region timestamp | 80.4 | 96.9 |
| Last file and directory force | unmeasured | 109.6 |
| Reopen after menu | 132.3 | 120.1 |
| Click through verified reopen | 271.2 | 270.5 |

The force build returned control before writes completed. Both runs finished forcing before the title was presented. The earlier pre-force comparison measured a faster title swap (180.4 → 141.2 ms) but a slower reopen (117.5 → 139.8 ms). These measurements cover elapsed time. The final probe also counted swaps. The baseline records no file force time. Its timestamp cannot substitute for that measurement.

With the final scheduler and a probe that records menu render boundaries, the handler fell from 76.1 to 18.3 ms. The first title swap fell from 131.6 to 105.6 ms in the two pairs. The menu render itself grew from 44.2 to 75.8 ms. All four launches performed **two intervening swaps**. No terrain draw occurred after the click. Neither build returned to the title on the next swap. Both candidate runs reopened successfully, including one whose force completed after the title swap. Reopen time rose from 125.3 to 154.6 ms. Total click through 81 verified edits was 257.0 versus 260.3 ms. The title benefit did not survive immediate reentry.

### New processes and native spawn

Four fresh launches and four launches seeded from the same application cache used the corner-table checkpoint at RD4. The title interval comes from JVM uptime at the first rendered menu swap. First terrain starts at the world action and requires a live player, no covering screen, a terrain draw and nine surrounding columns. Near adds nine completed section builds at the feet and an empty light queue. Settle includes the 180 clean samples. All eight launches reported zero missing 3×3 samples, missing draws or unfinished foot-level meshes.

| Measurement | Empty cache control → candidate | Prepared cache control → candidate |
|---|---:|---:|
| Title | 5,474 → 5,418 | 5,003 → 5,025 |
| First terrain | 1,712 → 1,710 | 1,781 → 1,709 |
| Near | 2,504 → 2,739 | 2,725 → 2,773 |
| Settle | 7,699 → 6,810 | 7,718 → 6,570 |
| Stream p99 | 12.33 → 13.74 | 12.93 → 14.26 |
| Whole process, seconds | 13.61 → 12.79 | 13.17 → 12.08 |

In both empty-cache launches the candidate compiled 36 stages. Both prepared launches reused 29 and compiled seven. Both variants benefited from the earlier asset caches. Faster total settlement came with worse streaming tails. The first playable view was approximately tied in the empty-cache sample.

The final scheduler repeat used the same real menu and native spawn observers. The prepared input was copied from the second empty-cache launch to all four warm processes. Both warm candidates reused 30 shader stages and compiled six. None of these eight launches missed a coverage check.

| Final scheduler | Empty cache control → candidate | Prepared cache control → candidate |
|---|---:|---:|
| Title | 5,766 → 5,769 | 5,045 → 5,043 |
| First terrain | 1,966 → 1,581 | 1,814 → 1,609 |
| Near | 2,892 → 2,586 | 2,815 → 2,565 |
| Settle | 8,223 → 6,346 | 8,028 → 6,507 |
| Stream p99 | 12.84 → 14.63 | 12.09 → 14.52 |
| Whole process, seconds | 14.43 → 12.66 | 13.51 → 12.05 |

The two series agree on faster settlement and slower stream p99. The size of the first-terrain gain varied substantially between series. The final empty and prepared runs each had zero intervals above 33⅓ ms in the stream window.

### Class sharing experiment

For a new Java 17 process, add `--cds-train` to a single isolated `run.py --order B --rd 4 --lifecycle --quit-trial --renderer vulkan --vk-packets --vk-swap --vk-cull` launch. Then replace the training argument with `--cds-source "$trainingDirectory"`. Add `--cds-trace` only for a separate class-load count. Training and reuse must use the same build and probe. The harness verifies local ownership, permissions, path, archive digest, Java path and runtime build, dependency paths and contents, mod inputs and arguments. The VM validates individual class reuse. A missing or stale training record fails before the JVM opens the archive. The normal launcher has no dependency on these files.

The diagnostic mapped a 44 MiB dynamic archive, loaded 5,373 classes from it including 392 Fabric and 855 Minecraft classes, and recovered 81 edits. This shares eligible class data. Registry construction, mod entry points, render device creation, pack selection and the simulation still execute in each process. No resident client or unverified object graph is restored.

In a [separate archive experiment](engine-cds.csv) with the scheduler build, four new JVMs ran in ordinary, archive, archive, ordinary order. Both archive launches logged a dynamic mapping without the expensive class trace. Title times were 5,968, 5,171, 4,958 and 5,516 ms respectively. The paired means were 5,742 and 5,065 ms. Process duration fell from 10.55 to 9.84 seconds. These are changed-flag diagnostics. The 12.27-second training run and the separate class trace are excluded from those means. All six launches reopened 81 edits.

### Travel

At the corner-table checkpoint the four RD4 moves took 8.29 seconds in the control and 6.53 in the candidate. Ordered leg means in seconds were 3.09, 2.13, 1.23, 1.85 and 1.43, 1.92, 1.76, 1.42 respectively. The third leg slowed down. The stream p99 grew from 9.96 to 12.81 ms. These p99 values include streaming before and between stops, excluding the initial 120 and final 180 frames. The stop markers use an empty queue and 180 clean samples at every destination.

The final scheduler completed the same route in 6.35 seconds versus 7.53. Mean first terrain fell from 1.98 to 1.72 seconds. Near rose from 2.93 to 3.08 seconds. The full stream p99 rose from 10.65 to 14.21 ms. [Long-frame counts](engine-streaming.csv) separate the whole stream from the four legs. During just those legs, mean interval counts fell from 4,190 to 2,867, while counts over 16⅔ ms rose from 12.5 to 14.5 per process. The mean maximum interval fell from 58.1 to 47.4 ms. Both builds had complete 3×3 and foot-level coverage in the samples.

A separate ABBA series used `--single-rebuild` in both arms (`travelone`). With extra selection passes off, p99 was 11.49 → 10.36 ms. Travel time was 7.19 → 7.78 seconds. Both pairs agreed on both directions. This option trades longer travel for lower p99 on the tested hardware. The first terrain, near and full settle means in seconds were 2.00 → 1.72, 3.17 → 2.90 and 15.66 → 15.88. The two experiments share the same production binaries. Their controls ran at different speeds, so the difference between their candidates alone is not an isolated effect.

### Dense queries

The benchmark places 512 drops, moves an item every eighth query, then searches around the item's actual position and hashes the ordered results. Each pass has 65,536 queries. The first pass warms up the code. Each process contributes the median of the other three. All 16 pass hashes agreed within each series. This is a workload dominated by occupied cells. The empty-area proof cannot help a box containing a drop. The two-block grid measured 34.45 → 37.87 ms on the corner-table build and 32.98 → 35.39 ms on the scheduler build. Both pairs regressed in the latter series.

The item-only follow-up `4ef419a` uses one block per cell, 16 bits per axis and one combined candidate mask for the empty proof. A query still filters live bounds in the original list order. A full 512-entry grid uses about 3.5 KiB more primitive storage. In a fresh pair in each order, control medians were 35.66 and 33.66 ms. Candidate medians were 28.15 and 30.61 ms. The means were **34.66 → 29.38 ms**, a 15.2% improvement with matching ordered hashes. Mean process peak RSS rose from 901 to 944 MiB. That measurement includes startup and world generation. It cannot be attributed to the grid alone.

The standard and Vulkan builds both passed 300,000 signed intervals. The new [ordered checks](engine-grid-checks.csv) and [frame comparison](engine-grid-pixels.csv) used the final probe in both arms. All 2,048 ordered boat checks passed. The same three weather views remained different, affecting 156, 151 and 105 pixels. Every other captured frame and all other check hashes matched. No weather channel differed by more than 40.

With this last build a separate exit-at-menu observation took 127.4 ms from input to title swap and a further 201.1 ms to process exit. A fresh stock JVM recovered all 81 edits. This was an individual recovery check. A second launch injected the timestamp failure and verified that both reopening and deleting were blocked. A third returned through a Nether portal with its marker intact.

### Remaining work for a later Neon pass

No Neon pass was launched. Freeze the baseline and final JARs by the hashes below. The paired CSV rows use `balanced` for RD8 flat, `checkflat16` and `checkflat32` for the larger flat runs, `checkstationary` and `checkmoving` for the common saved snapshot, and `spawn`, `prepared`, `checktravel`, `checkdense` and `menu` for the latest lifecycle and query runs. Orders 1 and 4 are the merged control. The two middle orders are the candidate. The `cells` series compares the later one-block grid build directly against the merged control. The `travelone` series disables extra selection passes. The earlier checkpoint names remain in the files for comparison. The saved-world checksum identifies the input used here. Recreate one disposable snapshot per future experiment and verify its digest across arms.

| Artifact | SHA-256 |
|---|---|
| Merged Vulkan | `0c01dc037dd0d02629c513f5f2d16efef9cf84189bb9828f2f4b93060aa7f67c` |
| Scheduler Vulkan | `21edeff3b39e95172986e1f48359756c1db46760c61960cf041de81bb75ac696` |
| Scheduler standard | `df53cd34ff8504e5acaac1d03d7f89b264ce940c952ae74792cfa2b8ca4aec72` |
| Final Vulkan | `d33d4fbf86801ea2019b86f08c41a7a25791bcc1df2c0f2222e9f984280b967a` |
| Final standard | `a91fdb6d71fac26ac246cba11e5f3f492451ab868c2a56d81ad6240718f07dd6` |
| Final probe with menu boundaries | `8d73fcec05776161bb338b6eac77b71fc949da2d9031c7ba8c290e57b9abf99f` |
| Probe with collision audit used for scheduler comparisons | `5e0b469897904058b87f713c1dd67551170a74652180cc41a976d26401321c3d` |

1. Keep the moving gains and investigate stationary RD8, pre-drain stalls and travel tails separately. Pair GPU and CPU command assembly with the same visible geometry. Record queue age, wall time blocked on the oldest mesh and per-tick spawn counts. Run a sign-heavy scene with real glyph, image, transform and scissor changes. The section fixture includes a sign. The timed trials do not isolate a dense sign wall. There is no general entity or block-entity batcher.
2. Check an isolated publication queue against a per-tick trace of resident and decorated coordinates, light steps, entity spawns and RNG states. Earlier live admission remains experimental until that matches. Parallel vein geometry and initial sky cover only independent work. The owner still runs neighbor-mutating decoration, the full entry light barrier and live propagation.
3. Trace the two pre-title swaps, menu background work and unloading callbacks. Keep the loading UI, simulation, input and audio behavior intact. Test large entity and tile saves and multiple region files across a repeated open, quit and immediate reopen. Extend fault coverage to storage exhaustion and process termination before making broader durability claims.
4. Repeat the weather oracle with matched rain state and investigate every differing pixel before claiming exact parity. Check synchronization on a host with the validation layer and measure physical display latency separately. The private desktop used a null audio device. These checks establish neither speaker output nor end-to-end controller latency.
