# Whole-client Vulkan for Java BTA 8.0.1

**Experimental.** Tested on Linux X11, AMD Radeon Renoir with Mesa RADV, OpenJDK 17 and Fabric 0.18.4-bta.11. The separate stock client remains the default. The Vulkan module targets the original pinned client and its bundled models. Raw GL mods, external shader interfaces and multisampled targets are outside the verified configuration. Select stock at launch for those cases.

## Final RD8 result

Use `--renderer vulkan --vk-swap --vk-packets --vk-cull` to reproduce the measured configuration. The equivalent Java properties are `-Dbtaopt.renderer=vulkan -Dbtaopt.swapTarget=true -Dbtaopt.vulkanPackets=true -Dbtaopt.vulkanCull=true`. The test used the same 854×480 render size and disposable Survival snapshot for all three clients. The exact-order packet path was active. Both long-triangle greedy meshing and depth reduction were off.

Each row summarizes two fresh processes from the [stationary](direct-stationary.csv) or [moving](direct-moving.csv) comparison. FPS, p99, first in-world frame interval and initial drain are arithmetic means of the two per-launch values. Worst and peak are maxima. Stall counts are summed over both launches.

| Window | Client | FPS | p99 ms | Worst ms | >33⅓ ms | >50 ms | Peak RSS MiB | First ms | Drain s |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Stationary | Stock | 622.1 | 6.83 | 11.47 | 0 | 0 | 1097 | 416 | 17.87 |
| Stationary | Resident GL | 839.4 | 5.59 | 9.58 | 0 | 0 | 1429 | 411 | 14.26 |
| Stationary | Vulkan | 873.3 | 4.96 | 16.89 | 0 | 0 | 1549 | 406 | 15.17 |
| Moving | Stock | 496.4 | 10.91 | 75.98 | 13 | 2 | 1146 | 443 | 22.31 |
| Moving | Resident GL | 617.1 | 7.55 | 254.46 | 11 | 2 | 1745 | 476 | 14.93 |
| Moving | Vulkan | 648.8 | 7.37 | 72.39 | 12 | 2 | 1102 | 406 | 15.20 |

Vulkan led stock by 40.4% stationary and 30.7% moving. Against the resident GL checkpoint, it averaged 4.0% more FPS stationary and 5.1% more moving, with 11.3% and 2.4% lower p99. It won both stationary FPS pairs but split the moving pairs. The two resident moving launches measured 659 and 575 FPS, including one 254 ms stall. Two runs per backend do not establish a durable advantage. Other resident runs averaged 671–672 moving FPS. Vulkan had one more interval over 33⅓ ms than resident GL, longer average initial drain in both comparisons, a worse stationary maximum and greater peak stationary RSS. The full set of performance and memory goals has not been met.

Across the moving launches Vulkan averaged 822.5 MB of host staging over 24,399 presentations. This includes 25.2 MB of packet data for 171.5 MB of logical terrain and 23.3 MB of command inputs. Direct presentation does not stage screen pixels. The per-process average was 188,307 reused draw lists, 2,708 accepted mesh jobs and 9.02 s of cumulative frame-slot fence waits. Each run ended with zero pending jobs, stale presentation frames, diagnostic readbacks or tracked Vulkan allocations. Device allocation peaks were about 225 MB. Peak RSS remains variable, including a 1,549 MiB stationary Vulkan process. No change was made to heap or GC flags.

The [initial moving build](direct-initial-moving.csv) averaged 533 FPS, 7.75 ms p99 and 1,306 MB of staging. [Packed direct rendering before command reuse](direct-packed-moving.csv) averaged 634 FPS, 7.65 ms p99 and 1,079 MB. The final build staged 37% fewer bytes than the initial implementation. These were separate controlled series with different probe revisions. Only the comparisons within each series use identical driver binaries.

## Reproducing the checks

Use the [binding instructions](vulkan.md#building-and-reproducing) for the three SHA-256 pinned LWJGL 3.3.3 dependencies. The client JAR contains no game files, Rust code or custom native library. The ordinary build excludes the Vulkan implementation.

```bash
python3 build.py vulkan
python3 build.py probe
trial() {
    /home/kenar/.local/bin/agent-gui flock /tmp/bta-opt-bench-20261220.lock \
        env PRISM=/home/kenar/.local/share/PrismLauncher \
        bash src/test/isolated-renderer.sh taskset -c 0,2,4,6 "$@"
}
trial python3 run.py --renderer vulkan --vk-packets --vk-swap --vk-cull --rd 4 --order BA \
    --all-effects --packs >build/client-pair.log
python3 report.py --exact build/client-pair.log
```

The exact comparison retains its nonzero exit on a single differing hash. Inspect the differences with the paths printed by the launcher. The image report requires Pillow and compares RGB only. The original exact check covers additional data including alpha.

```bash
mapfile -t pair < <(grep '^/' build/client-pair.log)
python3 src/test/renderer_pixels.py "${pair[1]}" "${pair[0]}" >build/pixels.csv
```

For API checks the launcher disables the OpenGL library for the entire Vulkan process. Verification additionally traces JVM class initialization. The four legacy classes Display, DisplayMode, EventQueue and GlobalLock support BTA window bookkeeping and keyboard and mouse input. The test rejects every other initialized class in the LWJGL OpenGL package. These checks complement synchronization validation with `VK_LAYER_KHRONOS_validation` and `VK_LAYER_ENABLES=VK_VALIDATION_FEATURE_ENABLE_SYNCHRONIZATION_VALIDATION_EXT`. Use the layer only for diagnostics. The ordinary launcher leaves it off.

[VulkanAudit](../src/test/java/dev/kxnar/bta/VulkanAudit.java) reads the installed client class files with ASM, applies the same graphics lowering and checks the resulting Java method descriptors against the packaged implementation. It found 611 lowered calls in 62 client classes. The standalone offline ColorizerGenerator utility has its own main loop and is excluded. Static coverage does not establish that every screen, format or state combination was exercised.

## Rendering

The original game owns simulation, camera, input, menus, callbacks, sound, world state, draw order and asset reloads. A low-priority mixin translates graphics call sites after ordinary injections. The Vulkan mode creates a GLFW_NO_API window and verifies that no context is current. The original window and the X11 Vulkan surface refer to the same native window. Selection checks include Vulkan 1.3 hardware, graphics and presentation support, dynamic rendering, depth clip control, geometry shaders, multi-draw indirect and push descriptors. Indirect first instances are required for packets. Compute culling also requires a compute-capable graphics queue. An unsupported explicit configuration stops with an error. There is no switch to GL inside a pass.

Vulkan owns buffers, sampled images, color and depth targets, atlas and lightmap uploads, shader compilation, descriptor updates, synchronization, readback and presentation. Shaderc compiles BTA's live shader stages to SPIR-V. Parameter blocks use explicit offsets. Named varyings match across stages, and image and uniform bindings resolve at draw time. This keeps sky, fog, clouds, weather, entities, held items, fluids, GUI, text, overlays, post effects and Photo Mode on the same device. [The historical interop trial](vulkan.md) is a separate launcher option.

Two fenced 32 MiB rings hold transient data. The queue retires deleted resources after the last referencing slot. Dynamic state, descriptor offsets, sampled views, index bindings and vertex bindings are cached within each command buffer. Full clears can use attachment load operations. Image dependencies use the actual producer and consumer stages. A bounding box per mip orders potentially overlapping atlas writes even when the image remains a transfer destination. Frame resources, including all retained command ranges, count against the memory budget.

BTA's 17-byte font vertices and 27-byte entity vertices are word-aligned on upload, including the bone index at byte 23. The base terrain path reconstructs the unaligned floats at byte 18 from four aligned words. An index buffer shares triangle endpoints only after byte comparisons. Unrecognized topology keeps its original vertex order.

The plain Vulkan mode renders to a bottom-origin image and blits once for presentation. With `--vk-swap`, the final pass targets the acquired BGRA image directly. A negative viewport, corrected scissors, winding and fragment coordinates preserve the screen convention. Screenshot readbacks invert rows and convert channels. The acquire semaphore is consumed by the first submission, including early submissions for screenshots. During an extent mismatch the obsolete frame finishes at its original resolution in a temporary attachment and is counted as stale. Performance checks reject stale frames. There is no cross-API copy, synchronization or intermediate CPU image.

## Terrain variants

* `--vk-packets` keeps the original logical buffer offsets. Each 16-byte-aligned packet must fit inside its BTA entry. Workers operate on immutable snapshots, with at most six pending jobs. The owner validates revisions, settings and halo data against the actual cache and publishes in original order. Packed worker faces retain the material palette, per-corner shade and block and sky light. Uniform rectangular regions can retain a tile map for exact original triangle order. Mixed models use a dictionary of byte-exact position offsets, normal, tint and UV data. Fluids, displaced geometry and other arbitrary primitives can retain four literal corners or original raw vertices. On growth, Vulkan copies the existing buffer and transfers its offset map. Removal invalidates the entry. Only verification retains CPU packet oracles and checks actual device bytes before reconstructing logical VBO slices.
* `--greedy` with packets replaces compatible opaque tiles with two triangles per rectangle. The fragment shader repeats atlas coordinates with derivatives from the continuous UVs. Equality requires compatible template, plane, light, shade and tint data. This variant changes interpolation and remains a separate experiment.
* Each submission slot can reserve the first 512 KiB of its existing ring for indirect lists. Reuse requires the same ordered starts and counts, a matching geometry revision and, for computed commands, identical transform and cull inputs. A slot cannot overwrite commands submitted earlier in the same frame. Capacity exhaustion uses temporary ring space. Cache reclamation waits for the slot fence.
* `--vk-cull` generates ordered indexed indirect commands on the GPU. Eight padded bound corners provide frustum tests. Known single-sided geometry also permits direction tests with an unmirrored perspective transform. Unknown bounds stay visible. Zero counts preserve order. `--hiz` optionally reduces the current opaque depth attachment to 4×4 maxima and 32×32 parents. Near-plane intersections, unbounded geometry and unsupported viewports stay out of the depth test. Depth decisions never survive a frame. Orthographic draws retain Vulkan graphics commands without interrupting the active pass for compute. Readback of GPU-generated commands is an audit-only diagnostic.

## Timing method

The [matrix launcher](../src/test/benchmark-renderer.sh) runs six fresh JVMs in opposite-order triples. The stock client uses the same probe and dependencies. The resident GL control is a frozen build of `fea9841`. Its production SHA-256 is `a4ba9c73396934a68cc30048f81728e38f44b4cc1c8c9b24fb94fc4cf932bfb4`. The Vulkan arm is the local optional build. Every launch uses a disposable world and isolated hardware-accelerated Xwayland desktop. The CPU set is 0,2,4,6. Java uses the existing tiered compiler and the fixture's unchanged 512 MiB initial and 2 GiB maximum heap. No prewarming, JFR, compiler logging, GPU timer queries, captures or validation layers are used in primary timings.

```bash
bash src/test/benchmark-renderer.sh "$resident" flat 8 SGVVGS --vk-packets --vk-swap
bash src/test/benchmark-renderer.sh "$resident" stationary 8 GSVVSG "$seed" --vk-packets --vk-swap --vk-cull
bash src/test/benchmark-renderer.sh "$resident" moving 8 VSGGSV "$seed" --vk-packets --vk-swap --vk-cull
```

The seed must be a disposable RD8 overworld from the same build directory. Every copy in a comparison is checked against one complete save digest. The Creative route contains 1,024 stationary and 1,024 continuously moving intervals. Survival uses separate launches for 4,096 stationary or 16,384 moving intervals. Frame times include ticks and newly dirty frames. The harness verifies complete coverage and 180 quiet frames at exit. Time to initial drain is measured from the in-world clock to the first sample of its initial 180-frame quiet period. Title time and total process time are separate. Per-process peak RSS includes the JVM and mapped native pages. Vulkan allocation peaks count device allocations owned by this module and exclude swapchain and driver internals. Upload counters cover the whole process, including menu and drain, and cannot be equated to GPU memory bandwidth.

## Correctness on the integrated build

Commit `f0b72ed` produced the following artifacts. All remain local.

| Artifact | SHA-256 |
|---|---|
| Optional Vulkan build | `a6296120dae0caa6b4033a5ba21858f82aefee65e229bfad84fd272ca407a2db` |
| Ordinary build | `2bd79e06fa73b38b3c15902ef1059997d4d993155a4f88a7d152d18f97c26c72` |
| Final probe | `c057947e5b13095cfcfb21cc9f2f930fd48dc3ff4523c028eba87d710432512c` |

Both builds passed 29 Python tests and the Java suite. One early test intermittently rejected both immediate offers to the mesh worker's synchronous queue. Its Future can finish before the worker is ready to accept the next offer. The test now retries for at most one second and checks all the original bytes. The game scheduler is unchanged by that test fix.

A visible window created without a GL context resized from 854×480 to 960×540 and back on the private compositor. BTA's screenshot command round-tripped all 409,920 RGB values of the smaller menu. The menu background and animated snow vary between launches. They are excluded from static pixel comparisons. Both the Vulkan and stock captures showed the menu text, controls and layout. During gameplay the probe verified moving views, instantaneous turns, window and inventory transitions, signs, edited and removed blocks, placement across a negative seam, teleports, shader reload, FOV, all 11 Photo Mode settings, four weather views, pack transitions and a shutdown after the work drained. It rejected seven stale snapshots and seven stale queued jobs in each direction across the seam.

With packets and direct presentation, the final validation launch recorded 1,811 presentations and 7,732 indexed terrain submissions. It transferred 8,647,360 bytes for 90,464,472 logical terrain bytes. The probe reconstructed 77,061,936 bytes from checked packet contents. A second validation launch with compute recorded 1,852 presentations, 1,085 dispatches, 10,894 audited commands and 2,404 rejections. All 30 still images and all 48 pan frames were byte-identical between these two Vulkan launches. Neither reported a validation error, a stale presentation, pending jobs or a remaining device allocation at shutdown.

The first compute test lost four center pixels of the player in Photo Mode. The effect happened on frames with a dispatch even with depth reduction disabled. Orthographic draws now keep the active graphics pass intact. Repeating with depth enabled gave 1,721 presentations, 3,241 reductions, 68,822 audited commands, 10,721 rejections and 44 orthographic submissions. That test used probe `d3e49c52` before adding the queued snapshot check. The 30 images and 48 pan frames matched the pre-compute Vulkan reference. The command audit checks count, order, index, first vertex and address integrity after the slot fence. It does not independently prove every rejection invisible.

**Stock pixels still differ.** In both final comparisons, 49 of 98 records matched exactly. The 49 failures were image records. All non-image records matched, including logical VBO bytes, seams, mixed models, fluids, atlas reloads, animated texture data, audio, ticks, lighting and saves in this fixture. Exact hashes remain a failing diagnostic. [RGB differences across all 78 exported frames](direct-pixels.csv) use the largest absolute R, G or B change per pixel. In 48 pan frames the median was 636.5 changed pixels, including 48 changing by over 40 steps out of 255. At worst 72 pixels per pan exceeded 40, and the worst per-frame mean maximum-channel difference was 0.0337. The worst mean in the six pad views was 0.0692. The largest Photo Mode count above 40 was one pixel. The visible differences I found in sampled full-resolution comparisons were isolated texture-edge and rasterization differences. I saw no obvious missing faces, flipped output, lighting discontinuities, transparency errors or HUD shifts in the inspected motion, rain, snow and Photo Mode samples after the fix. This is limited visual evidence for the tested settings. It does not cover every game state, GPU or pack.

## Iterations and diagnostics

The [exploratory launches](direct-experiments.csv) are individual observations. Order numbers identify the rows in this file. Some independent series interleaved under the shared lock. Changing game clocks mean different numbers of simulation ticks and rebuilds. Avoid interpreting small differences between individual runs as reproducible improvements.

* The initial whole-client build `6829849` retained uncompressed terrain vertices with shared indices. In six [RD8 Creative runs](direct-flat.csv), mean stationary FPS was 696 stock, 818 resident GL and 789 Vulkan. Moving FPS was 639, 565 and 618. One resident run fell to 503 moving FPS. In the [stationary survival comparison](direct-saved.csv), stock averaged 613 FPS, resident GL 880 and Vulkan 667. Vulkan first-frame time averaged 489 ms from the in-world anchor, with the first 180 clean samples starting after 16.75 s.
* Snapshot meshing and the frustum and distance caches reduced the Creative initial drain in two exploratory runs to 8.33 and 8.52 s. Cached bindings and narrower barriers gave mixed results. In particular, a saved stationary launch measured only 621 FPS. A separate greedy run retained 10,350 fewer quads on the pad fixture but changed interpolation. Its first pad view had 1,480 changed RGB pixels relative to exact-order packets. Keep greedy separate.
* With packets and direct swapchain rendering at `515c3d3`, the [matched stationary survival runs](direct-packed-saved.csv) averaged 738 FPS with a mean p99 of 4.76 ms. Stock measured 596 FPS and 7.43 ms. Resident GL measured 870 FPS and 5.62 ms. This build still regenerated the indirect list on the CPU each frame.
* The cached CPU command build `26123061` reused 182,807 lists in the 16,384-interval moving survival launch and staged 905 MB across the process. At RD16 the single Creative launch completed all 1,225 columns, with a 39.04 s drain, 944 stationary and 486 moving FPS, and p99s of 3.86 and 5.63 ms. RD32 completed 4,489 columns in 209.75 s, at 529 stationary and 257 moving FPS and 5.84 and 7.03 ms p99. The RD32 process staged 9.77 GB over 135,098 presents, with a 426.4 MB Vulkan allocation peak and 1,346 MiB peak RSS. These two runs used the CPU list cache without compute. They are single runs without contemporaneous controls at those distances.
* On `f0b72ed`, adding depth reduction to compute in an exploratory saved stationary comparison dropped FPS from 855 to 788 and raised p99 from 4.58 to 4.72 ms. The number of dispatches increased from 9,604 to 30,722 and the second launch built 24,939 pyramids. No hierarchy is used in the primary timing comparison.

### HotSpot and stall analysis

Use `--jit-profile` for a separate JFR and targeted compilation and inlining run, then `java src/test/RenderJfr.java "$game"`. This aligns the in-world frame clock with JFR events. Allocation weights are statistical and include background threads. Compilation duration overlapping a frame does not establish that compilation blocked that frame. No changes to system Java, installed settings or tiering were made.

In the early Creative recording, RenderGlobal.cull and CameraFrustum.isVisible led with 75 and 63 top-frame samples. After the CPU scene changes the injected cull and ViewState.outside had 17 and seven samples. First use in those two recordings was 391.5 and 367.5 ms. The worst warmed interval regressed from 7.67 to 16.67 ms. Those are diagnostic launches with different background activity.

The cached moving survival recording on `26123061` had a 383.96 ms first frame with 22 deoptimizations, 42.62 MB in sampled allocations and zero GC overlap. In the warmed 16,384 intervals, seven GC pauses totaled 34.11 ms. The worst frame took 56.62 ms, with ten deoptimizations, 13.25 MB in allocation samples, overlapping WorldFeatureOre compilation and no GC pause. One of the twelve slowest frames overlapped a 5.74 ms pause. World.getChunk and World.isBlockLoaded accounted for 466 and 177 MB of warmed allocation weight. World generation and chunk access are shared with the lifecycle work and were left untouched.

Inlining diagnostics flagged the 604-byte draw preparation method, 828-byte descriptor method and 337-byte buffer exposure method. A separate candidate split the cache-hit, sampler, uniform and upload paths and used primitive ID maps. HotSpot inlined the new 241-byte preparation path and its 225-byte sampler helper. With diagnostics disabled and identical dependencies, [four ABBA moving launches](direct-jit.csv) averaged 627.4 FPS for the integrated build and 637.4 for the candidate. Average p99 worsened from 7.285 to 7.406 ms. Intervals over 33⅓ ms increased from seven to eleven. The candidate won one of the two FPS pairs. It was discarded.

### Submission, GPU timestamps and coverage

Separate RD8 Creative diagnostic launches used pipeline tracing and 2,048 opaque plus 2,048 translucent timestamp intervals per process. These include empty passes. A Vulkan timestamp ends dynamic rendering, which can perturb work. Times are per original terrain call, not end-to-end GPU frame time. CPU timing excludes the surrounding timer calls. These runs provide direction and have a different cost structure from uninstrumented FPS.

| Diagnostic | First submission | Dirty to build p95 | Dirty to submit p95 | CPU mean / p99 | GPU mean / p99 |
|---|---:|---:|---:|---:|---:|
| Stock | 814 ms | 9.48 s | 12.90 s | 16.7 / 63.4 µs | 153.6 / 719.5 µs |
| Resident GL | 736 ms | 7.71 s | 10.60 s | 22.3 / 143.7 µs | 124.4 / 997.8 µs |
| Early Vulkan before the alignment fixes | 827 ms | 9.54 s | 12.44 s | 29.8 / 107.7 µs | 225.3 / 1,301.3 µs |
| Packed direct Vulkan, CPU submission at `515c3d3` | 764 ms | 8.18 s | 10.86 s | 32.1 / 110.0 µs | 153.7 / 837.0 µs |
| Packed direct Vulkan, GPU commands at `f0b72ed` | 757 ms | 8.02 s | 10.65 s | 41.3 / 160.5 µs | 154.5 / 692.8 µs |

All five first submissions occurred on world frame one, with 4,681 completed builds, 302 submitted entries, 13,375,488 logical bytes and zero undrawn entries at exit. The final compute trace used 1,293,760 bytes of packed uploads and 2,429,360 bytes of command input. It issued 5,289 dispatches and reused 22,400 lists. There were 2,280 unsuccessful rebuild attempts. Submission means an entry reached the draw list. It does not establish that every pixel of the requested view was present on frame one. The latest GPU p99 improved, but the mean stayed above resident GL and CPU submission regressed. The first-world interval in the uninstrumented CSV uses a different clock origin from first terrain submission.

The current resident GL control with the final probe matched 95 of 98 stock records. Differences were confined to the upper 77 rows of three sky and precipitation views. The largest affected count was 271 pixels and none changed by more than 40 levels. This indicates run-to-run variation even without a change to the graphics API. A prior stock launch included the Vulkan dependencies and was rejected as a GL control. Its replacement used the same dependency list as the GL run.

One early interop launch continued briefly when an outer lock process stopped. Later an interrupted launcher left a disposable stock game alive during the start of an earlier Vulkan motion trial. Both affected motion-series processes were excluded. The launcher now acquires the lock inside the disposable systemd service so its lifetime covers the actual game even if the outer client is disconnected. Only fresh completed series enter the matched tables.
