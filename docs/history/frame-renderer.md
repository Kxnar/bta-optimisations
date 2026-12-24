# Java frame renderer

This page records the first frame renderer. See [replacement passes and world ownership](engine-replacement.md) for the subsequent work and comparisons.

This follows the [engine pass](engine.md) on the same pinned BTA 8.0.1 client, Java 17 HotSpot and Fabric 0.18.4-bta.11. It uses BTA's game loop and LWJGL Vulkan. There is no OpenGL context, interop device, Rust library or second simulation.

## Results at a glance

The retained-layout renderer at `e325bd6` improved moving FPS and p99 in both orders on the short and sustained RD8 routes, the dense sign wall and the RD16 and RD32 routes. In the eight-turn run it averaged 1,435 FPS at 3.18 ms p99 against 1,263 FPS at 3.38 ms. The first turn in that longer run was slower in FPS. The renderer also fixed a mixed-font draw that lost 270 pixels. The [comparison tables](#comparison-design-and-results) include intermediate and rejected builds, with each revision identified.

Fresh travel remains uneven. The four moves took 5.4% longer on average across two independent series, even with slightly better movement p99. Entry and rare delays are measured [separately](#entry-travel-and-rare-stalls). The Java client still trails the [live Rust reference](#live-rust-reference). Early presentation and simulation-visible frame insertion remain experimental. Neither is required for the default rendering gains.

## Renderer ownership

* At the first resolution read after BTA's camera, input and skip-render branch, `FrameScene` transfers control to `GameFrame` and cancels the remaining stock traversal. Direct world calls also enter the renderer. A nested preview can use the original traversal. Projection, fog, viewport, sky, terrain, actors, block entities, particles, outlines, transparency, precipitation, clouds, hand, overlays, HUD, screen and post run in order. The player controller, live effects, sound, screenshot listener and tick loop stay in BTA. The frame code samples mutable inputs again at their original pass boundaries. The stock model, sky, weather, hand, screen and effect callbacks still supply content.
* `VisibilityRows` maintains active and visible masks for consecutive runs of 16 renderer slots. A reset or rebuild refreshes the exact enclosing bounds, including wrapped slots. Only entirely rejected parents can skip the child tests. A previously visible slot keeps its original one-in-sixteen recheck. Individual state changes still notify the renderer in index order. Identical camera subtraction and planes let subsequent frames revisit just the pending slots. Unsupported views and dimensions of a slot use ordinary culling.
* `RegionPlan` retains ordered visible solid and water lists, with invalidation on entry and visibility changes. Empty lists still count in BTA's debug display. Both transparency passes and the exact region-relative transforms survive. `Materials` resolves field offsets when a program links. It consumes live matrices, lights, color, time and viewport on each upload. `PostVariant` recognizes the pinned fragments by SHA-256 and folds selected neutral parameters. It checks raw parameter bits every draw. The original shader handles non-neutral settings and different sources.
* The compute command buffer runs before graphics in the same submission. Frustum work on independent ranges does not split an active graphics pass. The small-list cutoff is 16. On supported devices a stable prefix count compacts at most 1,024 commands in source order for `vkCmdDrawIndexedIndirectCount`. Larger lists and unsupported devices retain fixed-count commands. Immutable command bytes are reused only after validating list coordinates, counts, packet revision and, for computed lists, the view. The two existing slot fences govern reuse. No extra presentation queue was introduced.
* The regular HUD owns its ordered component traversal, with a live fallback for debug, atlas and alternative HUDs. The information component still computes text and colors every frame. `HudText` compares the actual characters, per-line ARGB, position, dimensions, selected font, font initialization generation and alignment. It retains one exact glyph mesh, replacing its contents immediately on a miss. Unknown fonts and complex formatting including obfuscation use the ordinary renderer. Signs retain BTA's buffered text. Animation, cursor, chat and particle callbacks remain live. The [source review](engine.md#source-review) covers the other mod techniques and the earlier adjacent-draw experiment. The dense fixture shows why blindly merging different per-object transforms or reordering sign backgrounds and labels is unsafe.
* The optional early-present path hands a completed uncapped game image to Vulkan just after the screenshot listener. It requires a direct swapchain target, no open screen, no VSync and no frame cap. The next update still polls events, keyboard and mouse and handles resize. If a tick draws another screen it still presents. The normal path continues to be available for comparison.

This changes scene traversal and pass scheduling. It still executes individual live model draws. BTA's public HUD components, entity renderers, block renderers, shader effects and screen methods have not been replaced wholesale. The design uses the Rust renderer's retained visibility and ordered-pass approach where compatible with BTA's mutable callbacks. A stale entity list, an opaque depth guess for an alpha-tested actor, a delayed HUD update, or a reordered water pass would violate that contract.

## Residency, lighting and closing

The generator used to call the provider's ordinary membership method on queued coordinates. That could write the two-field last-query cache from the background thread. It now prunes the actual ordered queue under its own membership monitor, using a coordinate set maintained at the insertion, removal and clear sites. A repeated scan is unnecessary when no resident or request was added. Removals cannot introduce a new match. The worker no longer acquires the loaded-map monitor through this path. An alternate provider keeps the original predicate. The world's hot reads use owner-only positive coordinate matches. An undecorated different key still runs the normal decoration attempt. The authoritative map still owns publication, save order, eviction and misses.

On an interior column cross the four height probes address the same chunk. A successful loaded query establishes the last-key side effect before the direct reads. The four sky-gap updates run in their original order. The world boundary, chunk edge, a missing resident or an unsupported engine takes the original path. The four exact section accessors in a block write can borrow a thread-local cursor. World positions passed into gameplay callbacks remain independently owned.

The normal tick still owns simulation-visible chunk insertion, live decoration writes, light propagation and eviction. The frame loop prepares and publishes geometry between ticks. The isolated `btaopt.frameStreaming` experiment can make columns live earlier, which can change the spawn set and decorator neighbors. It is excluded from all timing results here. Parallel density, base generation, validated ore geometry, initial sky and immutable mesh work are described in the [engine report](engine.md#what-moves-off-the-critical-path). Full arbitrary decoration and propagation are still constrained by live callbacks.

The pause-menu path delays a progress redraw until it has lasted 20 ms. Slow or contended saves can still show progress. The existing capture, publication and force barriers remain in effect. The owner writes metadata, determines chunk eligibility and admits the FIFO. The save thread retains the intact world through capture. The game thread runs unload callbacks after capture. A request to read, reopen, rename, delete or exit crosses the publication fence. The timing of a visible menu alone says nothing about durable completion.

## Correctness and validation

The [ordered checks](frame-checks.csv) compare the merged Vulkan build and `bf3fe7b` with early presentation. Both and the stock traversal switch on that same JAR matched 105 of 105 digests. The [RGB comparison](frame-pixels.csv) between the merged build and `1fdbbe0` covered 85 of 85 images, 34,843,200 pixels and zero changed RGB pixels. It includes 48 actual moving frames, eight camera angles, the scene, six seam and light pads, eleven Photo Mode views, four weather views and seven HUD transitions. Pack replacement, resize, screenshots and billboard callback checks also ran. The HUD test draws a real line of signs. It checks that new FPS text, a different font, edited sign text and an active sign editor all change the image, while a repeat and a restored view exactly match the first. The fixture supplies the same values to each client. The displayed FPS counter is a fixture input.

The Vulkan builds at `1fdbbe0` and `e325bd6` also matched those 105 digests and 85 images. An additional independent text test checks five default glyphs, five Unicode glyphs and a return to the first page. The probe requires actual page boundaries at the specified offsets. BTA's logical stride is 17 bytes, while the Vulkan upload uses 20 aligned bytes. The old pointer code advanced by 17 bytes for every skipped glyph. The prior build lost the second and third words in one deferred batch, changing 270 RGB pixels. Its separate draws were correct. On the corrected build, one batch and three independent draws matched each other exactly. The two rows with `bf3fe7b` as the candidate record this negative control. The separate 87-image comparison of `1fdbbe0` and `e325bd6` covered 35,663,040 pixels.

In the weather fixture, freezing only the precipitation tick had left cloud coordinates dependent on the number of ticks since startup. The two runs had different live wind offsets. Both now use the same nonzero interpolation endpoints while capturing weather, then restore the original values in a finally block. No wind behavior changes during gameplay.

The new frame path processed 2,108 game calls and 1,908 world calls during the effects run, including direct test renders. Stock traversal recorded zero game frames, zero world calls, zero material uploads and zero HUD cache hits in the replacement. A separate RD4 validation launch with both Khronos instance and device layers and synchronization validation observed 3,653 game frames and 6,447 counted draws. No validation error, VUID or synchronization complaint appeared. The first narrow diagnostic build had a query initialization order fault. The successful runs use the corrected order.

The updated wake test blocks the generation worker on the membership index it now reads, checking that the borrowed cursor is unavailable during the wake and restored only after parking. The original test timed out on two launches because it was still holding the previous loaded-map monitor. The test selects the original monitor for the control and still requires the same worker state transitions and the exact unpublished result. The [population oracle](frame-population.csv) matched across stock BTA, the standard build at `1fdbbe0` and the Vulkan HUD checkpoint on all seven checks, including 25 populated columns. The fixture logged 64,206 writes, 388 overwrites and 1,062 overlay reads in one run. It exercised no item draws there.

Separate live tests covered the Nether round trip, immediate reopen, ordinary close, both directions of stock interchange and a failed final timestamp write. The failure blocked both reopening and deletion. The heavier save trial writes 81 markers, 81 independent signs with two lines and 81 boats. Reopening checks the block, text and a count of one boat per edited column. The stock process recovered all of them after a menu shutdown. The click-to-menu interval was 143.61 ms and menu-to-exit was 193.74 ms on that launch. The immediate in-process reopen reached the menu with zero intervening swaps and the durability receipt at 155.79 ms after clicking. Interrupted waits, changed session, rename failure, signed region paths and force receipt failures also have Java tests. Physical power loss remains untested.

## How to reproduce

Use the pinned inputs and isolated directories from [the engine build procedure](engine.md#reproduction). Build the standard mod, Vulkan mod and probe separately. For each mod retain the original filename in its own directory. Both arms of an ABBA series use the same unmodified probe and same flags. The launcher checks the hashes and requires two distinct binaries, complete work, fresh processes and opposite order. Each process runs on CPUs 0, 2, 4 and 6 at 854×480 on Renoir RADV with a 512 MiB initial and 2 GiB maximum heap, VSync off and an uncapped game. Separate private desktops and disposable saves run under the shared benchmark lock. One interrupted launcher left its own private process alive briefly. The interrupted series and the overlapping replay were excluded. The driver now also passes the locked file description into the service on stdin. The desktop and game were observed holding it.

```sh
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 8 --render-route
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 8 --render-route --route-cycles 8
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 16 --render-route
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 32 --render-route
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 4 --render-route --dense-scene
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 4 --overworld --lifecycle --native-spawn
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 4 --overworld --lifecycle --travel
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 4 --lifecycle --quit-trial --cargo
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 8 --overworld --steady "$saved" --long-replay
bash src/test/engine-pair.sh "$baseline" "$candidate" --rd 8 --overworld --steady "$saved" --long-replay --early-present --moving-replay --steady-frames 16384
```

For diagnostics use the isolated Vulkan launcher with `--rd 4 --all-effects --packs --hud-trial`, or `--rd 8 --render-route --vk-profile`. Use `--stock-frame` independently to test the same Vulkan backend with BTA's traversal. Use `--jit-profile` in a separate process. Export profile results with `python3 src/test/frame_profile.py "$run"` or `java src/test/RenderJfr.java "$run"`. Use `python3 src/test/renderer_pixels.py "$control" "$test"` for RGB differences. The first timed window starts after 180 clean intervals. Every tick, dirty interval and swap in the window counts. All queues must drain again before exit.

## Comparison design and results

The [renderer runs](frame-render.csv) and [lifecycle runs](frame-lifecycle.csv) preserve per-launch identities, including JAR and probe SHA-256. The left value in each pair is the frozen `bcd9c58` control. The right value is the indicated build. Results average two fresh processes on each side in ABBA order. These are local measurements, with no statistical confidence claim. The frame times are full intervals including simulation, queueing and presentation. Each process first drains its working set. The flat creative window runs stationary for 1,024 intervals and rotates and moves for 1,024 more. The ×8 variant repeats that exact turn at the same speed for eight rotations after an equal stationary window. The survival test reopens the same disposable save for each launch, with 4,096 stationary intervals or 16,384 intervals including two moves. The dense run creates 96 signs and 12 boats, verifies that all 96 signs reach the renderer and then runs the same camera pattern.

The rows trial is the intermediate build with a Vulkan hash starting `885915df`. The first RD16 and RD32 comparisons used `e43e1c4` before the HUD, interleaved bindings and short-queue revisions. All four large-distance series, the rows trial, the default short and ×8 series, the retained layout tests and the last stationary saved-world series use ordinary presentation. The other renderer series in this table use the early-present flag in both launches. Older controls ignore that property. Every test uses full resolution and the original geometry. Retained layout denotes `e325bd6`. The discarded overlap never enters these tables.

| Build and route | FPS | p99 ms | Drain s | RSS MiB |
|---|---:|---:|---:|---:|
| Rows trial · RD8 stationary | 1,121.5 → 1,348.7 | 3.56 → 3.01 | 8.33 → 8.10 | 958 → 938 |
| Rows trial · RD8 moving | 792.0 → 963.1 | 4.30 → 3.86 | 8.33 → 8.10 | 958 → 938 |
| e43e1c4 · RD16 stationary | 785.1 → 1,297.2 | 4.39 → 3.56 | 39.45 → 31.18 | 1,017 → 1,053 |
| e43e1c4 · RD16 moving | 536.7 → 817.9 | 5.34 → 4.30 | 39.45 → 31.18 | 1,017 → 1,053 |
| e43e1c4 · RD32 stationary | 604.0 → 701.6 | 5.03 → 4.13 | 218.84 → 157.09 | 1,340 → 1,365 |
| e43e1c4 · RD32 moving | 261.1 → 582.5 | 7.42 → 5.04 | 218.84 → 157.09 | 1,340 → 1,365 |
| bf3fe7b · RD8 stationary | 1,209.3 → 1,279.0 | 3.52 → 3.43 | 8.18 → 7.80 | 939 → 913 |
| bf3fe7b · RD8 moving | 694.6 → 890.0 | 4.63 → 4.02 | 8.18 → 7.80 | 939 → 913 |
| bf3fe7b · RD8 save stationary | 795.3 → 922.6 | 4.73 → 4.88 | 14.77 → 13.37 | 1,026 → 1,003 |
| bf3fe7b · RD8 save moving | 649.2 → 670.6 | 7.38 → 7.06 | 15.72 → 11.51 | 1,106 → 1,069 |
| bf3fe7b · RD4 signs stationary | 499.7 → 489.0 | 5.14 → 4.95 | 4.15 → 4.11 | 953 → 955 |
| bf3fe7b · RD4 signs moving | 616.2 → 632.4 | 4.57 → 4.33 | 4.15 → 4.11 | 953 → 955 |
| 1fdbbe0 · RD4 signs stationary | 507.5 → 573.9 | 4.99 → 4.41 | 4.27 → 4.36 | 936 → 961 |
| 1fdbbe0 · RD4 signs moving | 565.1 → 719.6 | 5.38 → 3.84 | 4.27 → 4.36 | 936 → 961 |
| 1fdbbe0 · RD8 stationary | 1,250.1 → 1,323.0 | 3.34 → 3.34 | 8.26 → 8.13 | 946 → 981 |
| 1fdbbe0 · RD8 moving | 821.2 → 750.0 | 3.98 → 4.33 | 8.26 → 8.13 | 946 → 981 |
| 1fdbbe0 · RD8 save moving | 651.6 → 665.5 | 7.37 → 6.57 | 15.02 → 13.59 | 1,068 → 1,079 |
| 1fdbbe0 · RD8 save stationary | 825.0 → 847.2 | 4.94 → 4.64 | 15.62 → 14.01 | 1,029 → 1,029 |
| 1fdbbe0 · RD8 default stationary | 1,164.1 → 1,210.2 | 3.48 → 3.33 | 7.80 → 8.02 | 952 → 972 |
| 1fdbbe0 · RD8 default moving | 770.6 → 735.7 | 4.31 → 4.81 | 7.80 → 8.02 | 952 → 972 |
| 1fdbbe0 · RD8 ×8 default stationary | 1,282.9 → 1,493.4 | 3.48 → 3.03 | 7.75 → 7.51 | 997 → 984 |
| 1fdbbe0 · RD8 ×8 default moving | 1,100.4 → 1,541.8 | 3.66 → 3.02 | 7.75 → 7.51 | 997 → 984 |
| 1fdbbe0 · RD8 ×8 early stationary | 1,299.3 → 1,529.0 | 3.51 → 3.14 | 8.00 → 8.80 | 995 → 1,003 |
| 1fdbbe0 · RD8 ×8 early moving | 1,152.0 → 1,450.4 | 3.75 → 3.41 | 8.00 → 8.80 | 995 → 1,003 |
| Retained layout · RD8 stationary | 1,108.4 → 1,217.2 | 3.62 → 3.43 | 7.85 → 7.78 | 968 → 954 |
| Retained layout · RD8 moving | 786.6 → 955.1 | 4.39 → 3.92 | 7.85 → 7.78 | 968 → 954 |
| Retained layout · RD8 ×8 stationary | 1,295.2 → 1,443.4 | 3.35 → 3.19 | 8.00 → 7.37 | 1,008 → 1,004 |
| Retained layout · RD8 ×8 moving | 1,262.5 → 1,434.5 | 3.38 → 3.18 | 8.00 → 7.37 | 1,008 → 1,004 |
| Retained layout · RD4 signs stationary | 502.4 → 615.3 | 5.04 → 4.66 | 4.17 → 4.17 | 950 → 918 |
| Retained layout · RD4 signs moving | 618.7 → 759.7 | 4.97 → 4.26 | 4.17 → 4.17 | 950 → 918 |
| Retained layout · RD16 stationary | 1,202.0 → 1,301.4 | 3.82 → 3.82 | 39.11 → 31.36 | 1,050 → 1,054 |
| Retained layout · RD16 moving | 500.7 → 870.4 | 5.65 → 4.20 | 39.11 → 31.36 | 1,050 → 1,054 |
| Retained layout · RD32 stationary | 669.4 → 693.5 | 4.89 → 4.68 | 213.71 → 156.20 | 1,289 → 1,381 |
| Retained layout · RD32 moving | 285.2 → 649.6 | 6.97 → 4.74 | 213.71 → 156.20 | 1,289 → 1,381 |

| Build and route | First s | Near s | Settle s | Four moves s | p99 ms |
|---|---:|---:|---:|---:|---:|
| 855400a · mesh budget | 1.96 → 1.59 | 3.19 → 2.70 | 16.75 → 13.19 | 8.28 → 6.67 | 10.90 → 12.69 |
| Rejected · sliced near loop | 2.08 → 1.84 | 3.03 → 2.05 | 15.35 → 15.03 | 6.61 → 7.87 | 11.41 → 12.48 |
| e43e1c4 · membership | 2.01 → 1.72 | 3.56 → 3.17 | 16.34 → 14.60 | 7.60 → 7.35 | 10.80 → 12.94 |
| bf3fe7b · early present | 1.89 → 1.69 | 2.83 → 2.74 | 15.42 → 14.76 | 7.29 → 7.70 | 11.12 → 11.98 |
| 1fdbbe0 · shorter mesh batches | 1.91 → 1.71 | 3.09 → 2.90 | 15.01 → 14.43 | 6.78 → 6.89 | 11.33 → 12.58 |
| 1fdbbe0 · one pass | 1.78 → 1.76 | 2.62 → 2.94 | 15.45 → 15.67 | 7.69 → 7.73 | 10.62 → 10.82 |
| 1fdbbe0 · ordinary present | 1.86 → 1.68 | 2.82 → 2.69 | 15.27 → 14.82 | 6.69 → 6.80 | 10.41 → 12.37 |
| Higher queue threshold | 1.89 → 1.73 | 3.06 → 3.17 | 15.23 → 15.75 | 6.91 → 8.11 | 11.72 → 11.22 |
| Retained layout · small grid | 1.82 → 1.75 | 2.92 → 3.04 | 15.65 → 15.97 | 7.98 → 7.67 | 10.25 → 11.73 |
| Retained layout · repeat | 1.83 → 1.75 | 2.86 → 2.83 | 14.93 → 15.92 | 6.95 → 8.08 | 11.36 → 10.22 |
| Rejected · far rebuild deferral | 1.72 → 1.94 | 2.84 → 2.84 | 14.41 → 15.62 | 6.64 → 6.86 | 12.46 → 10.99 |
| bf3fe7b · native spawn | 1.88 → 1.75 | 2.80 → 2.69 | 7.86 → 6.46 | — | 12.58 → 14.89 |
| e325bd6 · native spawn | 1.72 → 1.72 | 2.56 → 2.56 | 7.63 → 7.40 | — | 12.96 → 13.29 |

| Build and route | Entry p99 ms | Moving FPS | Moving p99 ms | Worst ms | Over 16⅔ ms | Over 33⅓ ms |
|---|---:|---:|---:|---:|---:|---:|
| e325bd6 · first series | 23.22 → 29.08 | 577.1 → 534.3 | 7.75 → 10.17 | 46.32 → 46.53 | 12.0 → 14.0 | 2.5 → 3.5 |
| e325bd6 · repeat | 22.85 → 23.05 | 555.4 → 606.4 | 9.16 → 6.32 | 48.12 → 50.05 | 13.5 → 16.5 | 1.5 → 1.5 |

| Build and route | Handler ms | Menu ms | Last write ms | Force ms | Through reopen ms |
|---|---:|---:|---:|---:|---:|
| Progress trial · 81 blocks | 84.4 → 23.5 | 151.7 → 139.5 | 86.4 → 122.4 | — → 138.7 | 293.3 → 272.8 |
| bf3fe7b · blocks, boats and signs | 176.1 → 16.8 | 237.7 → 167.5 | 85.7 → 94.9 | — → 109.9 | 342.4 → 288.0 |
| e325bd6 · blocks, boats and signs | 171.0 → 17.7 | 224.2 → 196.3 | 78.7 → 123.2 | — → 137.3 | 358.2 → 319.3 |

The travel rows measure fresh RD4 terrain, the original view and four moves. Each stop requires all 121 columns at the exact coordinates, no requests or light work, no dirty sections, no pending writes and a parked worker. The first p99 column includes initial loading as well as travel. It uses the established range from the 120th observation through the first of the final 180 quiet samples. The separate movement table starts at the last swap of stop zero. It includes all four moves, even their first intervals and the full quiet waits. Its entry column starts at the first observed world frame and ends at stop zero. Settle includes the observer's wait for a stable world. Near is the first complete player neighborhood. Time to the first terrain submission can improve while the aggregate p99 gets worse. In the sliced trial, stopping the near loop after 1.25 ms left slots dirty for another selection and slowed travel by 19.1%. That loop was removed. The subsequent scheduler finishes every priority selection and stops chaining extra passes when a short queue has already admitted worker meshes. Full-size queues retain the previous budget. The higher queue threshold trial stopped bursts below 512 dirty sections. Its 17.4% travel slowdown in both orders ruled it out. The next trial instead keeps the ordinary one-selection behavior throughout grids of up to 128 columns, including the small RD4 grid. It keeps the large-view path unchanged.

The menu rows time a real pause button click. The last region timestamp can precede file and directory synchronization. A blank control force value means it supplied no receipt. The control should receive no inferred durability time. The progress trial used the JAR starting `abf0bf13` and tested 81 edited blocks. The two later trials also verified one boat and one sign per chunk. In the lifecycle table, `bf3fe7b` and the shorter mesh batch trial used early presentation. The one-pass trial also disabled burst selection. All other lifecycle trials used ordinary presentation.

The [same-JAR control](frame-toggle.csv) isolates the renderer switch on `bf3fe7b`. Only `stock_frame` and elapsed time differed in the four process records. Both arms used regular presentation. The two stock frame runs reported zero replacement frames. The other two reported 7,156 and 7,019 world frames. In that comparison stationary FPS went from 1,278 to 1,365 and moving FPS from 842 to 947. The corresponding p99 times were 3.15 → 3.09 ms and 4.19 → 4.01 ms. Both FPS changes repeated in both orders. Moving p99 was nearly flat in one pair.

The first large-distance checkpoint at `e43e1c4` showed higher peak RSS by 35 MiB at RD16 and 25 MiB at RD32. RD32 main-thread allocation over the complete route dropped from 5.30 GB to 2.74 GB and staged bytes from 9.03 GB to 5.34 GB. First interval time rose from 431 ms to 522 ms in that comparison. The first interval in the renderer CSV starts at the fixture frame clock. It is different from native world-entry timing. GPU and CPU caches, thermal state, actual spawns and JIT decisions can change between processes. Neither a short run nor a favorable median guarantees a higher minimum FPS.

The most recent long survival motion comparison recorded 7 → 8 frames over 33⅓ ms across 32,768 intervals per build. Mean worst-frame duration went from 78.44 to 69.19 ms. Staging decreased from 869 MB to 545 MB and main-thread allocation from 1,060 MB to 688 MB. Both pairs improved p99. In the dense scene the first HUD version lost 2.1% stationary FPS on average. Interleaving and direct material updates recovered it in both pairs. The short RD8 route moved in the other direction on the same change, motivating the longer eight-turn comparisons.

## What costs time

The interleaved binding build also removes the per-draw cancellable material callback while keeping the original matrix and fog uploads. The CPU now binds a shared source stream once per run of compatible attributes. The pipeline key includes relative offsets, strides and rates. Constant attributes can reuse a range only when all four raw floats match in the same fenced submission. A separate Khronos synchronization run with the dense fixture recorded 4,204 frames, 421,339 interleaved draws, 215,379 constant reuses and 7,601 counted draws. No validation error was reported.

The old flat harness reset the quiet counter after each swap, causing a repeated “drained” log during the measurement. One 2,048-frame route wrote 2,051 such messages. Both arms of the corrected comparisons suppress those redundant messages, retain the drain checks and still report the final footprint. The probe also caches reflection fields. The profiled mouse poll alone took about 2 μs. Treat flat results measured with the earlier probe as a separate experiment.

The [fenced diagnostics](frame-profile.csv) give total CPU and GPU nanoseconds per stage and total draws, with window length in each row. The two RD8 columns below are from `bf3fe7b` with early presentation and the dense column is a separate RD4 launch. Each value is CPU / GPU microseconds per frame. GPU times are differences of adjacent bottom-of-pipe timestamps, with work attributed at command boundaries. They include related pipeline activity. CPU and GPU overlap. The early boundary excludes the next simulation tick from those stage totals.

| Stage | Flat still | Flat moving | 96 signs and 12 boats, still |
|---|---:|---:|---:|
| Opaque terrain | 31 / 207 | 85 / 412 | 71 / 318 |
| Entities | 83 / 6 | 102 / 7 | 150 / 102 |
| Block entities | <1 / <1 | <1 / <1 | 510 / 391 |
| Particles | 25 / 5 | 28 / 2 | 17 / <1 |
| HUD | 146 / 106 | 203 / 183 | 209 / 158 |
| Post | 90 / 131 | 131 / 207 | 155 / 170 |
| Whole GPU interval | 569 | 1,086 | 1,297 |

The flat moving sample averaged 3.6 opaque submissions, 8.3 entity draws, one particle draw, ten HUD draws and two post draws. Visibility took 37 μs of CPU time. Fence wait, image acquisition, submission and presentation averaged 111, 57, 83 and 18 μs respectively. The dense view issued 158 block-entity draws per frame. Live sign callbacks and material switches remain expensive. During one 4,840-frame travel diagnostic, the 135 frames exceeding eight milliseconds spent a combined 1.095 s in section rebuilds and 1.083 s in ticks. Waiting for immutable mesh futures accounted for roughly 1 ms in total.

The latency clock starts at the game's mouse update and ends when the present call returns. It does not include hardware sampling, compositor latency or display scanout. A separate pair on `bf3fe7b` measured 1.37 → 0.76 ms stationary and 1.57 → 1.13 ms moving, with moving p99 of 4.60 → 4.38 ms. An earlier comparison on the presentation-only experiment measured 1.53 → 0.92 ms moving. Both diagnostic pairs used 1,024 frames per window.

In matched flat JFR launches the merged client sampled 69.33 MB of allocations in 2,048 timed intervals and the HUD checkpoint sampled 36.59 MB. Neither timed window had a GC pause. The two initial intervals spanning 4,922 and 4,746 frames respectively sampled 280.64 and 166.77 MB. JFR sample weights are estimates. The main-thread byte counters in the renderer CSV cover the entire run.

The earlier long motion test at `bf3fe7b` changes position at frames 512 and 8,192. All 24 intervals over 33⅓ ms across the four launches occurred at offsets 527–809, shortly after the first move. An independent JFR replay reproduced an 81.55 ms interval 538 frames after the start. It overlapped 23 deoptimizations and no GC pause. Later long intervals overlapped light propagation, cave generation and ore placement. Across 16,384 frames there were 162 deoptimizations and three GC pauses totaling 25.80 ms. In the first movement wave HotSpot marked branches in the owner and idle-provider checks unstable nine times each. These overlaps do not identify a single cause. The profile also attributed 26.28 MB of sampled allocations to the global material setter.

## Live Rust reference

The [reference windows](frame-rust-live.csv) are from a disposable launch of the existing Linux release executable reporting 8.0.1-b10, SHA-256 `0f9d6c056edf92d13e225ad9f879d54dd5b83431d1959771b8e67532cc604899`. This is a reference binary, without a claimed source commit. No Rust code was changed. Live presentation, a HUD, focus and advancing simulation were required. The two clean stationary sets averaged 3,018 and 2,986 FPS, with mean one-second p99s of 0.71 and 0.80 ms. Five unpaused walking seconds averaged 2,536 FPS and 0.86 ms. The walking input held forward. Java followed a circular route. The software renderer and paused intervals were discarded. No headless benchmark is included.

The GPU, seed 12345, resolution, render distance, CPU affinity and unbounded frame rate match. Rust had 289 residents, 77 drawn sections and 157 quads in the stationary view. Java checked 361 residents and retained BTA's exact geometry, creative HUD and live gameplay. Rust used a different player mode, a prepared asset cache and had unavailable audio in that isolated session. These differences prevent a like-for-like FPS ratio. The Java mod has not reached those live rates.

## Decisions after the repeat runs

The two extended flat comparisons at `1fdbbe0` each used 8,192 intervals per phase in each process. The default path improved both FPS and p99 in both orders. Main-thread allocation fell from 680 to 339 MB and total staging fell from 1,240 to 633 MB. In the [per-turn data](frame-turns.csv) the first turn after that longer stationary warm-up averaged 864 → 995 FPS. The eighth turn averaged 1,172 → 1,839 FPS. Early presentation improved 841 → 965 on its first turn and 1,267 → 1,871 on its eighth. The short early-present comparison lost 8.7% moving FPS and increased moving p99 by 8.6%. Those shorter windows follow just 1,024 stationary frames. Treat the cost of the first move separately. Early presentation remains opt-in.

The longer test uses an integer frame index modulo 1,024 for the position and yaw. It does not slow the route down to amortize work. The launcher verifies the duration, p50, p95, p99 and maximum against the raw intervals and requires the requested length for both windows. This adds test coverage without changing production code.

The renderer at `e325bd6` retains the binding layout on the mesh. Enabling, disabling or changing a pointer or divisor invalidates the description. Each use still checks effective stride and takes the current buffer size, upload location and constant values. A new storage backing or an orphaned static buffer can force a rebuild. The dense validation run reused 384,774 layouts and rebuilt 3,927. It completed 3,819 game frames and 6,840 counted draws with Khronos synchronization validation active. It reported no validation error and zero remaining allocations. All 107 digests and all 87 frame comparisons against the glyph-corrected build matched, including the two mixed-font captures.

On that build the short moving comparison improved 21.4% in FPS and 10.7% in p99. The sustained moving comparison improved 13.6% in FPS and 6.1% in p99. Both pairs agreed in each comparison. Within the longer test, the first rotation alone went from 941 to 898 FPS even as its p99 improved from 4.27 to 3.97 ms. The eighth rotation averaged 1,323 → 1,740 FPS. Mean worst moving intervals across the full turns increased from 11.96 to 14.33 ms, with the pairs disagreeing on the direction. The main thread allocated 657 → 324 MB over the full test. The short renderer's first interval rose from 396 to 426 ms. These results leave cold movement and rare stalls as real limitations.


In the final dense run, steady FPS improved 22.5% and moving FPS 22.8%. Moving p99 improved in both orders. Stationary p99 improved on average with one worse pair. A separate close, force, exit and stock-read check on the same layout build recovered all 81 signs and boats. The force receipt in the in-process reopen test came at 92.93 ms after the click. The detached exit test took 180.71 ms to the menu and a further 207.11 ms to process exit. A failed write again blocked deletion and reopen. The Nether return check preserved the original marker.

### Entry, travel and rare stalls

The isolated deferral trial allowed one frame to yield the distant rebuild loop after a simulation tick. It improved the combined p99 by 11.7%. It also delayed first terrain by 12.9%, full settle by 8.4% and the four moves by 3.3%. It was removed. The other scheduling trials are listed above so that time spent reaching full coverage stays visible.

The two four-stop series on `e325bd6` each compare four independent launches. Their results disagree on movement p99 and on time to completion. Across all eight launches, the simple mean per build was 566 → 570 FPS and 8.46 → 8.24 ms p99 during movement alone. The average number of intervals over 16⅔ ms rose from 12.75 to 15.25 per route and the average worst interval rose from 47.22 to 48.28 ms. The four moves took 7.47 → 7.87 s, a 5.4% regression. Mean entry p99 rose from 23.03 to 26.06 ms. The combined p99 went from 10.81 to 10.98 ms. This leaves a real problem in fresh streaming, even with higher sustained FPS on established terrain. Across all eight launches the observer saw no missing player neighborhoods, incomplete player meshes or frames without terrain draws. Neither earlier live chunk admission nor early presentation was enabled for these two series.

In the fresh native-spawn comparison with ordinary presentation at `e325bd6`, JVM uptime to title averaged 5.662 → 5.685 s. From entry, first terrain took 1.718 → 1.716 s and the first complete neighborhood 2.559 → 2.556 s. Full drain took 6.34 → 6.08 s and settle 7.63 → 7.40 s. The loading p99 rose 2.5% in aggregate. All four launches reported zero missing 3×3 columns, missing terrain draws or incomplete player meshes. The earlier HUD build with early presentation settled 17.7% sooner but increased loading p99 by 18.4%. Different probes and launch settings keep these comparisons separate.

At RD16 the retained-layout build raised moving FPS by 73.9% and reduced moving p99 by 25.7%. Stationary FPS improved 8.3%, while stationary p99 was essentially unchanged. The full drain improved in both orders from a mean of 39.11 to 31.36 s. The renderer's first interval rose from 386 to 442 ms and peak RSS rose by about 4 MiB.

The complete RD32 repeat at `e325bd6` covered all 4,489 columns before timing. Moving FPS went from 285 to 650 and p99 fell from 6.97 to 4.74 ms. Both orders improved. Both stationary pairs improved FPS, with a small p99 loss in one pair. Drain fell from 213.71 to 156.20 s. The main thread allocated 5.26 → 2.45 GB and staged uploads fell from 8.87 to 6.24 GB across the route. Peak process RSS rose by 92 MiB and the first frame interval rose from 482 to 496 ms. The moving window kept all simulation ticks and both arms had zero frames over 33⅓ ms after the drain.

### GPU time and latency on the retained build

A separate RD8 profile using ordinary presentation without validation layers measured 698 μs of GPU work per stationary frame and 1,101 μs per moving frame. On the move, opaque terrain averaged 84 μs CPU and 419 μs GPU, the HUD 194 and 186, post 136 and 207, entities 90 and 4, and particles 21 and 2. Visibility cost 38 μs CPU. Average fence wait, acquisition, submission and presentation took 143, 56, 82 and 20 μs. The flat route has essentially no block-entity load, so the dense profile above is important.

From mouse sampling to the present call returning, this profile averaged 1.05 ms stationary and 1.63 ms moving, with p99 of 4.05 and 5.17 ms. Treat those as diagnostics on a single build. The early-present comparison above used a different checkpoint and cannot establish a latency improvement here. Physical input, compositor behavior, display scanout and speaker output were outside the isolated desktop measurements.

### Closing a populated save

The last comparison repeated the 81-column cargo test with the retained build and ordinary presentation. Handler time averaged 171.0 → 17.7 ms. There were two intervening swaps on the merged build and zero on the candidate, which presented the title on its next swap. Click through the first visible menu averaged 224.2 → 196.3 ms. The last region timestamp was later, 78.7 → 123.2 ms. The candidate's force receipt averaged 137.3 ms. The merged build supplied no equivalent receipt.

Immediate reopening alone averaged 133.9 → 122.8 ms, with one slower pair. From the original click through reopening, the means were 358.2 → 319.3 ms. The earlier `bf3fe7b` test also improved the combined interval but averaged 104.5 → 120.4 ms for reopening alone. These are independent runs of a specific save workload. The client can still wait for an unfinished publication or an owner callback.

### Between-tick admission

The separate [stream trace](frame-stream.csv) used the retained build with probe `981f99b`. Run the isolated launcher with `--order B --rd 4 --overworld --lifecycle --travel --stream-audit` and repeat with `--frame-streaming`. The audit records ordered hashes of column coordinates and population bits, ordered entity IDs and types, successful join callbacks, lighting calls and pending updates, the random-tick LCG and a digest of the serialized world RNG. It never draws a random number. Tick rows precede each game tick. On the experimental path the probe takes a second set of observations directly before and after each outer frame insertion. The checker requires every pair to match its tick and coordinate, recomputes change counts from the CSV and checks the publisher's count at close. The timing tools exclude these diagnostics.

With ordinary publication there were 248 ticks and zero frame insertions. With the experiment enabled there were 178 ticks and 147 frame insertion calls. Of these calls, 119 changed the resident count, 20 changed the populated count and 117 changed the pending light count. At tick 160, admitting column (0, −4) raised residents from 123 to 124, populated columns from 103 to 104, pending light from 0 to 40 and the live entity count from 21 to 22. The join callback count stayed at 68. None of the 147 calls changed the measured world RNG or the LCG directly. Earlier changes to the entity list and available columns can still affect the following tick.

The two processes had independent RNG initialization, wall time and worker schedules. Their absolute tick and join totals cannot establish a divergence from the same seeded state. The observations bracketing an individual insertion establish a change to the live world within one process. This is why `btaopt.frameStreaming` stays off. A presentation-only staging area would have to exclude those changes from all gameplay reads until the original ordered commit.

## Handoff

The merge baseline Vulkan SHA-256 is `0c01dc037dd0d02629c513f5f2d16efef9cf84189bb9828f2f4b93060aa7f67c`. Production build `1fdbbe0` produced standard SHA-256 `c8a90e98ae3d317720e1c26e715de756b8d839ec62c43fda5c3eb5f25567a6c7` and Vulkan `d1de363a0d69500e1f9d84b78bcbc8c1b6e4ae138b43ec064564616559a18762`. Rebuild the probe for the desired route. The CSV files distinguish each exact probe. Both production builds passed their Java tests, including 20,000 randomized queue and resident-index operations against an ordered reference. The later retained-layout build has standard SHA-256 `5c53968624f3d3609d469fe1f85dc07621fe987a388224d6c644d5b387ab5936` and Vulkan `820dfd0385b7c225bd41f4fc1b0b15dee43c90b68550a469b19a76602ca3a2e9`. Both production JARs rebuilt byte for byte with the updated probe and passed the Java suites and 46 Python tests. The probe SHA-256 after the admission audit is `d72d7364ae191b5a3622d1ef0050d64e7398eae977c9c4c0b253fe55f9cdd1f1`. The coverage check found 611 lowered calls in 62 pinned classes. The Python suite includes the extended window and lock tests.

Use the default direct Vulkan configuration first. Test `--early-present` separately. The earlier [startup and sharing experiments](engine.md#new-processes-and-native-spawn) remain separate. New JVM and empty game cache timings are distinct from a warm game cache. There was no system page-cache eviction or resident JVM measurement. Do not count the title observer as a playable spawn or a menu frame as a completed save.

Before any later optimization campaign, create one matched survival input, record its checksum, run the two independent frame toggles and compare the entire first movement wave. In the JFR motion sample, generation, decoration, section rebuilding and light propagation all occurred in the first wave. Attribute costs by thread and include deoptimizations as the provider leaves its idle path. Any proposal to move full decoration or make columns simulation-visible earlier needs a per-tick oracle for resident order, callbacks, lighting and RNG. Keep the existing experimental admission switch off until those observations agree. No Neon run was started.
