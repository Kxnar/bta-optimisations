# Resident terrain experiment

The player configuration still uses the renderer from [the previous client phase](client-phase.md). This branch targets the pinned 8.0.1 client and loader on Java 17. The comparison build is `ee777bb`, SHA-256 `d11ff67018000c1d32ca16edcb6728e766a366d3699debd3f63bef50b3f8b943`. No user instance needs to change.

The following describes the frozen `bc2ae2d` baseline. [The independent Java Vulkan module and later results](direct-vulkan.md) supersede its Vulkan tests. [Raw baseline runs](renderer-runs.csv) include all 20 alternating distance and saved-world launches.

## What runs

The replacement owns the terrain packet format, arena, vertex decoding and draw submission. BTA still invokes models, owns renderer slots and chooses the order of rebuilds, passes and visible entries. It also owns the window, render targets, post chain, sky, fog, clouds, particles, UI and Photo Mode. There is no alternate simulation, tick limit, draw distance, LOD or image scaling.

* A six-entry lookahead examines only already loaded columns. It never wakes the provider. Two daemon workers can build different sections, each from an immutable one-cell halo and an immutable palette. They have no world, cache, GL or renderer handles. A queued job can run on its owner if needed. The two passes and original nine requests still run at BTA's normal decision point. A reset cancels speculation. Origin, world, slot lifetime, atlas generation, AO, raw ids and light bytes are checked before publication. A mismatch keeps the synchronous path. The owner consumes the result in BTA order and leaves unsuccessful requests dirty.
* The opaque path uploads palette coordinates, float UVs, signed normals and one 16-byte record per retained face. A flat rectangle may span both tangent axes. Only shapes with the same orientation, palette, UV mapping, four identical AO codes, identical light and fixed white tint can merge. If a rectangle and its tile indices are smaller than separate faces, the parity path retains that rectangle with a four-byte index per original face. The vertex shader recovers the original triangles in order. This saves transfer bytes, with no reduction in primitive count. The separate single-rectangle draw experiment takes derivatives before wrapping the atlas lookup. Atlas animation and mip generation remain live.
* Mixed models, tint callbacks, tiles and fluids run on the owner. A second encoding shares an exact dictionary of UVs, winding, signed normals and RGB bytes across repeated unit geometry. Each instance retains all four light and shade bytes. A fractional position, flipped zero or unrepresentable shape keeps four original corners. The two duplicate triangle endpoints must match by raw bits. A malformed or oversized stream keeps its original upload. The decoder never infers a liquid from an atlas layer.
* A 64 MiB immutable storage buffer stays resident across frames. It has a coalescing offset allocator. BTA's logical VBO addresses, hash assignments, region translations and visible set ordering remain intact. The logical VBO is still reserved. A compact CPU copy can repopulate it on shader replacement or an incompatible binding. All copies and the arena count towards memory. On overflow new entries spill to BTA's VBO in the same draw order. Audit launches intentionally mirror resident ranges into the logical VBO and compare packet reconstruction and actual SSBO readback.
* A compute kernel emits ordered indirect draw arguments from the visible ranges. Reuse is keyed to BTA's own membership invalidation. Ordinary geometry can appear between packed commands. The pass retains both transparent draws when BTA requests a depth mask. The optional directional test rejects both triangles together only when both projected windings are back facing, away from the eye plane. The optional depth hierarchy uses an actual prefix of the current list, a depth copy, 4 by 4 maxima and 32 by 32 parents. It can zero a suffix command only for a section with known bounds behind every covered tile. Near-plane crossings, unknown bounds and unsupported state stay visible. It never trusts an old depth image.
* The shader specialisation checks the pair of loaded sources by SHA-256 and tests linking before installing the decoder. The remainder of the lighting, fog, emissive, mask and alpha code comes from the running client. A GL transform-feedback probe on Radeon found that `unpackUnorm4x8` differed from the normalized vertex input on 126 of 256 bytes. A table of correctly divided byte values removed a one-channel, one-pixel discrepancy in the grass fixture.

## Vulkan

The native Linux experiment creates a Vulkan 1.3 graphics queue and checks dynamic rendering, multi-draw indirect, nonzero first instances, storage range, memory types, image capabilities and clip-depth control. It builds SPIR-V from the same pinned shader pair at runtime. It snapshots one live opaque list with real commands, arena, matrices, fog, uniforms, atlas layers, mips and incoming framebuffer. It runs `vkCmdDrawIndirect` into independent attachments and compares RGBA and depth with the actual GL pass. This diagnostic pays for device creation, copies, pipeline compilation, completion, readback and comparison. It never presents an unchecked frame. The full-client Vulkan experiment uses Mesa Zink in a disposable process. Zink also changes how the rest of the client is rasterised. The two experiments have different comparison boundaries.

## Reproduction

Use the [existing setup](verification.md). Keep a frozen copy of the earlier JAR in a separate folder under the local build directory, with its original filename. The driver creates a separate network namespace and an unused game directory for every process. The source pack, original game archive, generated shader sources, images, saves, native binary and diagnostic captures stay outside Git. Build on an idle machine and serialize all performance launches, including diagnostics.

```bash
python3 build.py
python3 build.py probe
reference=build/baseline/bta-optimisations-0.1.0.jar
trial() {
    flock /tmp/bta-opt-bench-20261220.lock taskset -c 0,2,4,6 python3 run.py "$@"
}
trial --rd 4 --order AB --renderer gl --terrain-views --packs --directional --hiz >build/views.log
python3 report.py --exact build/views.log
trial --rd 4 --order BA --renderer gl --angles --gl41 >build/unsupported.log
python3 report.py --exact build/unsupported.log
trial --rd 4 --order AB --renderer gl --terrain-views --packs --greedy >build/rectangles.log
python3 report.py --exact build/rectangles.log
trial --rd 4 --order AB --renderer zink --angles --packs >build/zink.log
python3 report.py --exact build/zink.log
```

The optional JNI build uses the local Java 17 headers, Vulkan 1.3 headers, shaderc, OpenGL and Vulkan loader libraries. Set `VULKAN_HEADERS` to the include directory if using a local extraction. The production mod has no native dependency by default.

```bash
bash src/native/build.sh
trial --rd 4 --order B --renderer gl --native-replay build/libbta-replay.so >build/native.log
grep VULKAN "$(head -1 build/native.log)/game.log"
```

For saved replays use a fresh disposable RD8 overworld from this driver. Its save digest must be identical for each process within the comparison. The stationary window starts after 180 consecutive clean swaps. The longer replay moves three chunks west then three south, checking all 361 coordinates at each stop and at the end. The distance route uses an ordinary flat world, 1,024 stationary intervals and 1,024 moving intervals with continuous rotation and translation. The driver reports player position and the count of corrections if the idle player strays outside the central area. The driver requires a second 180-frame drain. A swap interval is a client timing, not display presentation latency.

```bash
trial --rd 8 --order B --overworld >build/seed.log
saved=$(head -1 build/seed.log)
replay=(--rd 8 --overworld --steady "$saved" --renderer gl --baseline "$reference")
trial "${replay[@]}" --order BAAB >build/stationary.log
trial "${replay[@]}" --order BAAB --moving-replay --steady-frames 16384 >build/moving.log
python3 report.py build/stationary.log
python3 report.py build/moving.log
for rd in 8 16 32; do
    trial --rd "$rd" --order BAAB --render-route --baseline "$reference" --renderer gl >"build/distance-$rd.log"
    python3 report.py "build/distance-$rd.log"
done
trial "${replay[@]}" --order BA --pipeline-trace --render-profile >build/timers.log
trial "${replay[@]}" --order B --jit-profile >build/compiler.log
java src/test/RenderJfr.java "$(head -1 build/compiler.log)"
```

The timer probe records terrain CPU elapsed time and GPU timestamp intervals per pass, checks delayed query availability and rejects dropped samples. The pipeline observer measures logical entry bytes, rebuild latency, queue age and first submission. Resident logs separately count actual candidate uploads, packed geometry, VBO spill, audit mirror bytes and restoration. They exclude allocator capacity and driver-internal copies. A submitted entry can be offscreen or occluded. The JFR reader aligns frame intervals with pauses, sampled allocation weights, deoptimisations and compilation durations. A compiler thread overlapping a slow frame does not show that it blocked the renderer. No prewarming or system JVM tuning is used. The timing report rejects diagnostic launches.

## Reference and integration boundaries

Rust reference revisions `0b7245b` and `664781c` have the same renderer source. The comparison used the arena, packed mesh, greedy plane traversal, terrain UV handling, GPU culling and render passes. BTA uses an atlas, conventional depth, mutable callbacks and a different visibility schedule. The authoritative inputs are the client classes and runtime shaders, with hashes checked against BTA 8.0.1. Neither the Rust checkout nor the research directory supplies runtime files.

The sibling branch at `57de820` and this work touched eight common integration files. Check `run.py`, `report.py`, `PinnedClient.java`, `btaopt.mixins.json`, `ProbeConfig.java`, `Scenario.java`, `fixture.mixins.json` and `Tests.java` when integrating. The resident provider interface is a separate read-only mixin. No storage or lifecycle changes from that branch are included here.

## Baseline observations on Radeon Renoir

The HotSpot tiered compiler and default flags were unchanged except in dedicated diagnostics. This is an experimental build. None of the optional paths is enabled in the installed profile.

The production SHA-256 was `07d92209dfde4736117293bbaf9109cb4f2327c1ca9d174925600a6b8223d222`. The final verification driver was `7acf572e92a31d6d9e97b8fe7601f74e1005740055fb3932d3936b4cd83473ef`. The Java suite and 26 Python tests passed. A stock versus resident pair at RD4 with directional and depth checks passed 85 ordered records and all 17 captured images. The scene includes first frames after turns, 48 moving frames, mixed geometry, seams, edits, relinking with live geometry, FOV and two Photo Mode effects. A queued-snapshot check rejected seven kinds of stale input twice. The run emitted 7,232 resident draws and 343 compute batches. It retained 10,016 fewer cube records with the original triangles recovered at draw time. The depth hierarchy ran 5,723 times with zero rejected suffix commands. This fixture cannot establish the correctness or speed of a positive rejection. An earlier build passed 63 records with Mesa restricted to GL 4.1.

The camera fixture initially placed the player outside the loaded columns while updates were paused, and then on the boundary that shifts BTA's region grid. Both attempts timed out. Later runs moved between 4.5 and 12.5 within the loaded centre. A separate early fixture populated a section assumed empty by an existing test. The new pad now runs after the empty-section and tile tests. Two pixels of the player differed in both Photo Mode images on the first complete pair. The pinned MobRenderer uses the player's tick count in its limb animation. The two final clients entered the photo fixture at ticks 58 and 96. The render-only fixture supplies ticks 64 and 87 respectively for the plain and blur effects and restores the original counter. No comparisons mask pixels. The gameplay loop never runs with this override.

The single-rectangle experiment merged 10,350 faces on an earlier build but changed eight of the twelve pad records, even with continuous UV derivatives. That experiment remains separate. An early accelerated Zink draw changed 578 pixels of the flat scene and failed 22 image records. The later native Vulkan replay drew nine indirect commands into a 409,920-pixel framebuffer, changing 180,946 color pixels from the incoming image. Compared with the matched GL result, 246 RGBA pixels and 146,648 depth codes differed. Of those depth codes, 81,581 differed by one step and the maximum difference was four steps. The GL attachment had 24 depth bits. RADV did not expose the requested packed 24-bit format, so the comparison converted Vulkan D32 float to 24-bit codes. The diagnostic staged 79,961,088 bytes and took 604 ms including setup and comparison. Both Vulkan routes fail the exactness requirement for primary presentation. Neither is a supported replacement for normal play.

One instrumented AB pair on a shared disposable RD8 save saw the following timings. A used the frozen predecessor. B used the production hash above. Both reached 361 loaded chunks and a second 180-swap drain. The timer probe took 4,096 opaque and 4,096 translucent samples per JVM. These observations include query overhead and different simulation work.

| Diagnostic | A | B |
|---|---:|---:|
| First submitted frame | 1 | 1 |
| World setup to first submission | 1.588 s | 0.958 s |
| Dirty to build p95 | 20.785 s | 15.764 s |
| Dirty to submission p95 | 6.024 s | 4.299 s |
| Successful builds | 5,065 | 5,116 |
| Unsuccessful calls | 3,773 | 6,434 |
| CPU elapsed per terrain pass, mean / p99 | 41 / 107 µs | 58 / 123 µs |
| GPU timestamp interval, mean / p99 | 441 / 1,130 µs | 679 / 1,662 µs |
| Logical bytes | 97,333,824 | 104,556,816 |

B sent 16,227,796 terrain bytes and 1,311,392 command input bytes with no spill or mirror writes. Peak live compressed geometry was 10,389,104 bytes and peak CPU fallback storage was 9,920,208 bytes. Workers supplied 1,904 jobs, with five outstanding at peak and zero remaining. Dirty builds completed sooner in this pair, but CPU and GPU pass times increased.

JFR and inlining diagnostics used a separate JVM. The initial profile sampled RenderGlobal.cull and CameraFrustum.isVisible most often among renderer methods. The implementation now reuses validated camera coordinates for invisible slots, and stores the original float distances during a priority scan. The latter retains the pinned visibility ordering and repeated-reference shift. Splitting command construction reduced the size of the prepare method from 560 to 397 bytecodes. HotSpot still declined to inline it. The final 379.27 ms first frame overlapped 26 deoptimisations, 30.87 MB of sampled allocation weight and a 501.75 ms compilation of renderAttached with no GC pause. A 28.30 ms streaming frame included an 18.40 ms pause. The longest warmed frame took 10.54 ms including a 5.37 ms pause. There is no evidence that compilation alone explains the remaining stalls.

Two initial BAAB pairs per workload on the earlier dictionary build `02f5cf37` used the frozen predecessor as A. Paired changes are medians of the two within-pair percentages. The stationary 4,096-interval run changed FPS by +3.08% [−4.21, +10.38] and p99 by +6.78% [−11.98, +25.53]. The moving 16,384-interval run changed FPS by −8.15% [−9.67, −6.62] and p99 by +6.29% [+1.32, +11.25]. All final coordinates were checked. Treat reductions in upload traffic separately from sustained frame performance.
