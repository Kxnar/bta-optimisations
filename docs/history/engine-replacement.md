# Java scene, streaming and session ownership

The [earlier frame renderer](frame-renderer.md) owned pass order but handed parts of the scene back to BTA. This pass moves the hand, overlays, sky, clouds, weather, regular and Photo Mode composites, actor placement and the regular HUD into the Java renderer. It also changes the local provider, the opening and closing owners and the lifetime of native and world data.

The final Vulkan client improved eight-turn RD8 movement from 833 to 1,115 FPS and reduced p99 from 7.14 to 4.94 ms. Both orders improved. The four-turn run reached 993 FPS from 935, with p99 worse in both orders, from 4.41 to 4.53 ms. The first seconds at the sign wall, survival stalls, native spawn and the first RD32 series also show regressions. The [measurements](#measured-results) retain every complete comparison, including the slower launches.

The pass changes who builds and submits the frame, who owns a loading or closing world, and what workers can prepare. The game still decides simulation order and supplies live model and widget content. The [scope and handoff](#scope-and-handoff) describes which dependencies remain.

## Where a frame changes hands

1. The original input and interpolation prefix runs once. `GameFrame` takes over after the skip-render decision. Camera picking, environment state, hand motion and the placement of the UI remain in game order. The normal world pass, the second water pass, the HUD and the final resolve issue work to the same Vulkan device. A stock traversal switch keeps the same backend for visual comparisons.
2. `FrameSky` uses the scene's retained star, dome, aurora and cloud geometry. It resolves the current pack textures at draw time. It maintains the two brightness filters, the cloud mesh radius, both color masks and the original sun and moon orientation. `Precipitation` emits both crossed planes into one stream in column order with the renderer's actual RNG. `FrameComposite` reads live color and depth targets and uniforms, including shader reloads, multisampling and the Photo Mode shader provider.
3. The actor pass resolves the current model, position, interpolated yaw, light and post-render callback. It checks block-entity distance and visibility before lighting. Both particle passes retain layer order. `FrameHud` owns component order, overlays and the atlas. The debug text block is exposed as a separate callable producer from the pinned client during transformation. It retains the client's translation and hardware checks. The ordinary HUD does no debug inventory scan. `HudText` reuses unchanged glyph data after comparing the current font, text, colors, layout and resource generation.
4. `ScenePackets` captures graphics state, native handles, offsets and indirect ranges into two bounded pages. It hands a large page to a recorder and finishes a short tail locally. Transfers, clears, render-pass boundaries and release join outstanding recording. The worker cannot follow a pointer back to the world, actor, camera, Java texture or screen. Only adjacent compatible commands can merge. In the measured dense runs changing descriptors and buffers prevented adjacent merges. Recording a page of draws is distinct from replacing them with one draw.
5. `SceneVisibility` recognizes exact vertex programs for models, skinned meshes, glyphs and particle quads. It validates input layout and range, then derives clip bounds from the actual geometry and transforms. Bone masks include every bone in an immutable mesh. Invalid or uncertain bounds keep the draw. Small batches keep CPU-built indirect records. A large group uses a compute dispatch before graphics, without a graphics pass break per list. Per-draw order survives culling. Profiling reads the output after the slot fence and verifies every command against its input. Unknown programs keep unmodified draws. Terrain retains ordered region lists and counted indirect draws.
6. A completed uncapped direct world frame can cross to `FrameFlight` after the screenshot listener. One worker owns the Vulkan queue for that submission and present. Each slot has its own command pool. The window update collects the result before another submission, resize or shutdown. There is no additional queued game image. Only GPU work and sealed recording overlap gameplay. Live callbacks still run once, synchronously, at their original ordering boundary.

Simulation continues to use BTA's timer, including multiple ticks in a long frame. Renderer workers consume independent draw snapshots. This does not provide an independently paced copy of the simulation. Model-specific geometry, animations, GUI widget content, shader inputs, item effects and resource hooks still come from the game. They can mutate later render inputs. Sampling them early or replaying a cached screen with stale input would change behavior.

## Local world ownership

* `WorldEntry` waits for publication and checks the session lock. Two bounded readers parse owned level and dimension tags for an existing local save. Only the matching constructor can consume them. Spawn region readers group requests by file, validate the exact compressed sector against the normal source and transfer single-use decoded NBT. The reader bounds nesting depth, tag counts and lengths before accepting speculative data.
* `SpawnSession` transfers the detached local world to one temporary owner before player creation. It retains forced columns and already loaded hits in probe order. The client services the real loading screen and window events. It cannot start ticking that world until the worker exits and the light queue drains. A failed screen cancels the worker and joins it. Interruption is restored after the join. A world with an existing player, listeners or an unsupported provider retains synchronous entry.
* `StreamProvider` replaces local lookup, request dispatch, ordered integration, decoration waves and eviction. It inherits the pinned provider's storage and lifecycle ABI. The generator coalesces active and prepared requests and has a 48-result limit. It never borrows the live last-query cursor. Fresh overworld climate, density and base terrain use two private preparation lanes and a six-column window. A changed layout or climate rejects the forecast. The existing priority path can still load a required column synchronously.
* `ColumnStage` admits up to six prepared columns per frame, stopping after the first completed column that reaches 1.5 ms. It prepares the lighting dependencies of interior rows and makes data available to the mesh snapshotter alone. Before reuse, the client compares the full height map. Edges retain their original neighbor lookups. Mesh workers own copied blocks and light, including the one-cell halo. Two of six job slots can cover upcoming columns. Real cache contents, renderer reuse, position, AO and asset generation gate publication. A changed neighborhood discards the result. The ordinary simulation still observes the original ordered tick commit. The separate early-mutation experiment is off because it [changed live state](frame-renderer.md#between-tick-admission).
* The small-grid follow-up addresses a long tail of one invisible rebuild per frame. After the normal selection, a rotating cursor can check 24 renderer slots and rebuild at most six within a 120 μs soft budget. It requires more than 128 outstanding sections on a grid of at most 128 columns with no near selection. The slot must be uncompiled, aligned, entirely air, free of previous block entities and backed by the exact empty model. All nine resident columns must already be populated. The normal rebuild still runs and refreshes the terrain region and visibility masks. The provider cursor and light flag are restored even on failure. A slot with any doubt stays on the ordinary queue. This is specific to direct Vulkan.
* `Veins` plans the dirt, gravel, coal, iron, gold, redstone and diamond loops in bounded parallel work. The actual variant maps, RNG consumption and writes remain ordered. Other decorators with live dependencies still execute on the world owner. Initial skylight can run alongside the height map. `LocalLighting` runs propagation in the actual LIFO order with a 12-box expansion window and the existing 64-box time checkpoints. It uses packed cold records, recycled hot records and direct positive column hits. Live listener calls stay on the owner.
* `FinalWrites` takes an eligible detached local session through metadata, player state and FIFO admission on a non-daemon closing thread. The normal save thread serializes under the save lock. Compression uses private pages. Publication and force stay ordered. Reopen, delete and exit observe the fence, including a latched failure. Unload, entity and skin callbacks return to the game thread. Contention, unsupported worlds and transitions with live dependencies retain the blocking path. Menu presentation does not signal durability.

The two uniform light pages are shared only for the pinned section implementation. The first changed write detaches the page. A missing light array remains distinct. Mesh scratch, direct vertex staging, indirect arenas, immutable material data, NBT scratch and compressed page lifetimes are bounded independently. Mapped client views never return to the private upload pool. The engine still allocates live game objects. Arbitrary third-party writes into public arrays have no compatibility guarantee.

## Verification

Use Java 17 and the Prism client, loader, dependencies and isolated directory procedure in [the build notes](engine.md#reproduction). The local references and decisions from the [14-project source review](engine.md#source-review) still apply. No Rust code or runtime is included. The GPU reported AMD Radeon Graphics (RADV RENOIR) with two frame slots and no GL API. The earlier [startup and class-sharing trials](engine.md#new-processes-and-native-spawn) are separate from this gameplay pass. Launch measurements used new JVMs without evicting the operating system's page cache. No resident JVM or machine-cold disk result is claimed.

Every timed series starts four separate JVMs in baseline, candidate, candidate, baseline order. The main control is the merged `bcd9c58` direct Vulkan client. One separate ablation uses the preceding renderer as its control. Each run uses the same JVM settings, probe, four logical CPUs, 854 × 480 target, unbounded presentation and direct swap, packet and culling options. Each launch uses a disposable private desktop and a shared lock through exit. Do not combine profiled runs with the timing series. The CSV files identify the exact binaries and probe. Percentages compare the two arithmetic means. Two observations per arm measure this workload only. First interval, completed coverage, 180 quiet intervals, warm movement and end-of-session durability are separate gates.

To repeat a series, freeze each compiled mod outside the build output, build one common probe and run the following from the repository. The driver acquires the GPU lock and launches the isolated desktop. `SAVE` denotes an already drained disposable overworld run directory. Both clients receive copies of the same input with a checked digest.

```sh
bash src/test/engine-pair.sh "$BASE" "$CANDIDATE" --rd 8 --render-route --route-cycles 4
bash src/test/engine-pair.sh "$BASE" "$CANDIDATE" --rd 8 --render-route --route-cycles 8
bash src/test/engine-pair.sh "$BASE" "$CANDIDATE" --rd 4 --render-route --dense-scene
bash src/test/engine-pair.sh "$BASE" "$CANDIDATE" --rd 4 --render-route --dense-scene --route-cycles 4
bash src/test/engine-pair.sh "$BASE" "$CANDIDATE" --rd 16 --render-route
bash src/test/engine-pair.sh "$BASE" "$CANDIDATE" --rd 32 --render-route
bash src/test/engine-pair.sh "$BASE" "$CANDIDATE" --rd 8 --overworld --steady "$SAVE" --long-replay --moving-replay --steady-frames 16384
bash src/test/engine-pair.sh "$BASE" "$CANDIDATE" --rd 8 --overworld --steady "$SAVE" --long-replay
bash src/test/engine-pair.sh "$BASE" "$CANDIDATE" --rd 4 --overworld --lifecycle --native-spawn
bash src/test/engine-pair.sh "$BASE" "$CANDIDATE" --rd 4 --overworld --lifecycle --travel
bash src/test/engine-pair.sh "$BASE" "$CANDIDATE" --rd 4 --lifecycle --quit-trial --cargo
```

For diagnostics, use the same isolated runner with a single candidate, `--order B --renderer vulkan --vk-swap --vk-packets --vk-cull` and the designated scenario. Keep `--vk-profile`, `--jit-profile`, validation layers and `--stream-audit` out of ordinary measurements. Use `--all-effects --packs --hud-trial` for captures and `--stock-frame` to run the original traversal through the same Vulkan backend. The frame checker rejects missing or duplicate passes, incomplete recorded draw counts, unread commands, inconsistent receipts and changed frame windows. It accepts a dense run without ambient particles because the fixture guarantees signs and boats only. The first dense repeat with that mistaken requirement was excluded.

The first eight-turn RD8 series timed out during movement in the fourth launch. It was discarded. The successful series uses the longer steady-test watchdog for all four launches, including both controls. Only the probe changes for that series. The fixture still measures 8,192 stationary and 8,192 moving intervals with all ticks, two drains and the same minimum quiet period. JVM arguments are unchanged. The four-turn route uses the ordinary watchdog.

### Diagnostics and breakdown

The [GPU diagnostics](replacement-profile.csv) record sums in nanoseconds. The following table gives mean microseconds per moving frame from two separate 1,024-frame profiles. They use the combined `09c46b3` code and include actual ticks, HUD and presentation. Timestamp recording changes execution time. CPU and GPU intervals overlap.

| Work | Flat RD8 CPU | Flat GPU | Dense RD4 CPU | Dense GPU |
|---|---:|---:|---:|---:|
| Sky | 28.2 | 43.2 | 2.9 | 0.6 |
| Visibility | 53.3 | 0.2 | 21.5 | 0.4 |
| Opaque terrain | 75.6 | 252.4 | 104.1 | 393.9 |
| Entities | 90.9 | 11.9 | 120.4 | 58.9 |
| Block entities | 11.6 | 0.2 | 154.5 | 193.7 |
| Particles | 25.2 | 0.7 | 82.4 | 0.6 |
| Post | 114.4 | 152.2 | 182.4 | 227.6 |
| HUD | 170.0 | 126.4 | 220.6 | 211.1 |
| Whole GPU | | 742.6 | | 1,380.5 |

Flat movement averaged 14.3 entity, one particle, two post and ten HUD draws. There was no sustained block-entity load. Dense movement averaged 10 entity and 47.8 block-entity draws. The stationary dense scene averaged 158 block-entity draws and 369 μs of GPU time in that stage. The regular RD8 moving run spent 32 μs waiting, 43 μs acquiring, 76 μs submitting and 15 μs presenting. From mouse sampling to return from presentation, the mean was 1.32 ms with 3.69 ms p99. In the dense run those values were 1.96 and 5.16 ms. The timer excludes hardware input, compositor and display scanout.

In the earlier environment checkpoint the same flat route had 4.5 entity draws per moving frame, a 1.21 ms mean input interval and 3.98 ms p99. The corresponding dense profile took 1.71 and 4.67 ms. Actor counts and timing changed between processes, so the diagnostic profiles do not establish a causal latency improvement. The new program-local list avoids allocating a pipeline lookup key when a known state returns. A material relink discards the old program's list and schedules Vulkan object retirement at the slot fence.

The prior [live Rust windows](frame-renderer.md#live-rust-reference) remain faster. The runs differ in resident count, player mode, geometry, audio and movement route. They support no exact speed ratio. The headless Rust benchmark omits presentation and simulation work and is excluded.

### Correctness

* The [image checks](replacement-pixels.csv) include 48 moving views, eight headings, transparent and solid geometry, lighting, seams, sign edits, mixed font pages, live HUD changes, four weather views, pack swaps and eleven Photo Mode effects. The RD8 comparison using the actor checkpoint and original traversal exercised the sky. All 87 deterministic captures matched, covering 35,663,040 RGB pixels. The same set matched at RD4 on the combined code, including all 107 ordered hashes. The test counted 1,910 world, hand and composite calls. The original traversal reported zero replacement passes. No aurora drew in these captures, so its brightness curve has source-level coverage only.
* The first cross-process atlas check found 6,519 changed pixels. It included live animated texture cells sampled at different phases. The revised fixture runs the reference HUD on the same atlas with no intervening simulation tick. It checks all 1,639,680 RGBA bytes inside each JVM. Both comparisons were exact. The reference invocation is counted separately. Opening the debug inspector was verified by execution, without comparing volatile hardware and memory text.
* The [world checks](replacement-population.csv) use the pinned client as oracle for generation, negative and boundary coordinates, parallel work, reuse, rivers, overlay writes and decorated output. The audit checks the initial skylight, ordered vein stream, direct interior light calculations, stale snapshots and copy-on-write isolation. Java tests also exercised 4,096 changed and unchanged height maps and 6,553,600 initial skylight cells.
* The [runtime counters](replacement-audit.csv) include validation, staging and closing trials. In the priority forecast travel audit all 155 frame admissions had equal resident and populated counts, ordered column and entity hashes, entity joins, pending light, light calls, LCG and serialized world RNG before and after. The fixture reconciles every pair with the provider total. This does not assert identical worker timing across separate launches.
* The diagnostic terrain route saw 45 priority forecast hits and 112 blocking reads taking 657 ms in total, including entry. The decoration workers supplied 22,932 ready paths. The owner took 735 unready paths directly and waited twice at group boundaries for 0.74 ms total. The profile charged 1.29 seconds of slow frames to rebuilding, with 3.35 ms waiting on worker meshes. The mesh wait is a subset of rebuild time.
* The [combined staging trace](replacement-stream.csv) adds another 134 matching pairs with 304 actual ticks and 6,068 light calls. The observer counted zero gameplay insertions at the frame hook. It reported zero missing player neighborhoods, absent terrain draws or incomplete player meshes. There were 45 priority forecast hits, 156 coalesced requests and 170 accepted terrain preparations. The owner still handles requests that cannot be fulfilled by a matching forecast.
* The [empty-section verification](replacement-clear.csv) matched the observer and provider on 450 extra rebuilds, with another 121 staged columns over 408 ticks and 6,509 light calls. Each row records one pair. The digest covers the UTF-8, comma-separated trace fields from tick through world RNG, after comparing every field except the event name. Extra rebuilds also check lookup key and chunk identity and the static light flag. The probe fails on an unmatched or altered pair. The same build matched the seven population checks in both variants and matched 107 ordered hashes, 87 deterministic RGB images and the same-atlas RGBA check.
* Synchronization validation on the dense scene used the Khronos validation layer. There were 4,227 presentations, 454,393 graphics draws, 172,608 draws on 1,798 worker pages, 363,669 checked GPU commands, 42,926 rejected draws and no validation errors. The recorder preserves order even when draws cannot merge. Queue submission finished before the receipt check on 274 of 281 handed-off frames. The driver reported zero remaining tracked Vulkan allocation on exit. The extra empty-section repeat made 3,538 presentations and 413,786 draws. It checked 334,455 GPU commands and rejected 39,497 draws. It recorded 153,987 draws on 1,604 worker pages, with 241 of 243 handed-off frames ready at collection. Validation again reported no errors.
* The combined build completed three shutdowns during generation with no surviving worker, prepared results or pending writes. The fault trial refused both reopening and deletion. Stock BTA recovered all 81 edits after an immediate exit from the menu. The dimension round trip retained its marker. The standalone suite covers interrupted waits and latched publication failures. Abrupt power loss and arbitrary third-party callbacks were outside these checks.

### Allocation and JIT

The [JFR summaries](replacement-jfr.csv) are separate fresh processes with the same profiling flags. Run `--rd 8 --render-route --route-cycles 4 --jit-profile` and then `java src/test/RenderJfr.java RUN_DIRECTORY`. The windows use the fixture clock in the log. Sample weights are estimates. A zero weight means the class did not appear in the sample.

| Binary | Warm intervals | Sampled MB | Pipeline key MB | GC pause ms | Deoptimizations |
|---|---:|---:|---:|---:|---:|
| Merged baseline | 8,192 | 222.92 | 23.23 | 22.91 | 38 |
| Environment controller | 8,192 | 114.11 | 9.95 | 10.88 | 38 |
| Combined | 8,192 | 92.98 | 0 | 10.65 | 65 |

The combined renderer had more warmed deoptimizations. Allocation and pause reductions do not establish an improvement for every frame. Earlier samples include first-use compilation, class loading and terrain. The separate Java allocation counters in the render CSV cover the game thread over the run. They exclude the opening worker and the GPU. Compare peak process RSS alongside them.

### Exact builds

All binaries use Java 17, BTA 8.0.1 and Fabric 0.18.4-bta.11. The standard and Vulkan builds passed the Java suites and 46 Python tests each. The static call-site check covered 611 calls in 62 client classes. Rebuilds used isolated output paths and the verified LWJGL dependencies.

| Build | SHA-256 |
|---|---|
| Merged baseline Vulkan | `0c01dc037dd0d02629c513f5f2d16efef9cf84189bb9828f2f4b93060aa7f67c` |
| Combined standard | `05f106caf6dc80bb836aaae2b5fd06bd074a5f535fe9ec237c56d91bbd03971f` |
| Combined Vulkan | `1373af564a32203aae59a009497750c42422ff2c2de40bec71b92424f4884faf` |
| Empty-section standard | `3262662cd1129bd26e4121982a245b9b094879fe8863819a9f2117c3b3e49c03` |
| Empty-section Vulkan | `35976d00512a401481af9d033df2ae382a90191b383209488fe56a58b21bec43` |
| Empty-section verification probe | `c112f3dbb8663c525224b69eb5e6a1faaee0da12891baf567cd839c65abb70b1` |
| Eight-turn timing probe | `3a12966e1b4abff1b4eeb739d4a35d7bb4cc7fef22424a66cf1e232d9ba0bbdf` |
| Common timing probe | `74320488e2a86f97e9dac6604c82fe362a4c2b317e6164e6eb7e38107a94dc69` |
| Extended verification probe | `b9d610a9a8ed17e3d6f0a12e2c06f905a691b6bdfc04e7cb9a665634e0c62d5c` |
| Disposable survival input | `a8cef59186e68f2cc574327c66d9500a91fde2f5bd32866ee0af0d0a4d931f8a` |

## Measured results

Read each cell as the mean for the merged baseline followed by the candidate mean. The [per-process render data](replacement-render.csv) include the precise frame count, p50, p95, p99, worst interval, frames over 33 and 50 ms, outstanding jobs, storage, CPU allocation, submission and residency counters. The [lifecycle data](replacement-lifecycle.csv) include the title, coverage, drain, settle, publication and immediate-reopen intervals. The evidence covers 26 render series, 20 lifecycle series and one direct ablation, for 188 separately launched timing processes. Playable spawn has separate neighborhood and mesh checks.

### Live rendering

All `final` and `clear` rows use the same `5d1bd15` Vulkan binary. Series starting with `retained` use the preceding `09c46b3` binary. The last production change adds bounded empty-section work on small grids. The RD8, RD16 and RD32 grids are outside its size limit. The large-distance `sky32` series uses the environment checkpoint `3557ef87` before the actor adapter, Photo Mode fix and pipeline list. The earlier `actorMoved` and `actorSaved` series use `9e733df9` with the actor and Photo Mode paths, before the HUD inspector split, ordered vein overlap and pipeline list. The series names refer to the JAR hashes in the CSV files. Flat RD8 has 4,096 intervals per phase or 8,192 for `finalSustained`. Dense RD4, flat RD16 and RD32 contain 1,024 per phase, with an additional 4,096-interval dense series. The two saved-world windows have 4,096 stationary and 16,384 moving intervals. The latter includes both entries into new terrain. The worst column is the mean of per-launch maxima.

| Series | Window | FPS | p99 ms | p95 ms | Worst ms |
|---|---|---:|---:|---:|---:|
| `final8` | stationary | 1,107.9 → 1,165.8 | 3.99 → 3.84 | 1.54 → 1.58 | 10.38 → 7.16 |
| `final8` | moving | 935.4 → 992.9 | 4.41 → 4.53 | 1.86 → 2.18 | 15.05 → 23.08 |
| `finalSustained` | stationary | 969.9 → 1,082.2 | 5.79 → 5.32 | 1.70 → 2.22 | 14.93 → 18.13 |
| `finalSustained` | moving | 833.4 → 1,114.7 | 7.14 → 4.94 | 2.45 → 2.27 | 22.05 → 14.02 |
| `final16` | stationary | 632.4 → 621.5 | 12.86 → 10.22 | 5.15 → 6.70 | 18.29 → 26.75 |
| `final16` | moving | 349.8 → 457.9 | 13.57 → 12.50 | 9.33 → 7.26 | 28.32 → 27.78 |
| `final32` | stationary | 339.3 → 248.9 | 17.54 → 24.30 | 8.07 → 16.73 | 22.23 → 42.76 |
| `final32` | moving | 197.2 → 229.2 | 18.39 → 23.28 | 9.49 → 17.38 | 23.70 → 46.53 |
| `final32Repeat` | stationary | 520.8 → 611.7 | 8.20 → 6.30 | 5.38 → 2.42 | 14.17 → 7.17 |
| `final32Repeat` | moving | 216.7 → 512.0 | 10.34 → 5.96 | 8.03 → 3.77 | 17.05 → 12.62 |
| `finalMoved` | moving | 446.6 → 528.6 | 15.36 → 11.93 | 8.82 → 5.67 | 70.63 → 68.00 |
| `finalSaved` | stationary | 638.8 → 773.1 | 7.22 → 5.28 | 3.68 → 2.06 | 15.75 → 9.64 |
| `clearDense` | stationary | 570.9 → 467.3 | 4.01 → 6.16 | 2.62 → 4.47 | 5.75 → 8.97 |
| `clearDense` | moving | 567.8 → 645.6 | 4.96 → 5.17 | 3.47 → 3.21 | 12.15 → 9.75 |
| `clearDenseLong` | stationary | 459.7 → 617.9 | 5.90 → 5.38 | 4.21 → 3.35 | 18.53 → 15.73 |
| `clearDenseLong` | moving | 611.0 → 921.6 | 5.42 → 3.72 | 3.45 → 2.04 | 19.41 → 9.18 |
| `retained8` | stationary | 960.4 → 1,177.5 | 4.47 → 3.58 | 2.22 → 1.45 | 8.24 → 7.92 |
| `retained8` | moving | 938.2 → 1,156.5 | 4.44 → 3.71 | 2.06 → 1.60 | 15.54 → 10.21 |
| `retainedDense` | stationary | 485.7 → 661.4 | 5.35 → 4.00 | 3.84 → 2.44 | 10.22 → 5.72 |
| `retainedDense` | moving | 482.4 → 653.4 | 6.76 → 5.19 | 4.38 → 3.25 | 19.94 → 8.73 |
| `retained16` | stationary | 699.1 → 1,317.7 | 8.83 → 4.15 | 4.40 → 1.08 | 12.71 → 4.92 |
| `retained16` | moving | 367.6 → 777.3 | 9.41 → 5.05 | 6.97 → 2.36 | 17.26 → 9.33 |
| `sky32` | stationary | 650.5 → 677.7 | 5.05 → 4.59 | 2.38 → 2.44 | 7.52 → 8.23 |
| `sky32` | moving | 267.7 → 636.3 | 7.13 → 5.03 | 6.43 → 2.77 | 12.66 → 7.43 |
| `actorSaved` | stationary | 859.9 → 869.7 | 5.00 → 4.77 | 1.72 → 1.82 | 13.92 → 7.74 |
| `actorMoved` | moving | 648.8 → 681.2 | 7.37 → 6.88 | 4.16 → 3.53 | 62.15 → 51.53 |

### Pair agreement on the final code

Each percentage pair shows the first and reverse launch orders, respectively. Negative p99 is faster. The last two columns sum the counts across both launches for each build.

| Series | Window | FPS change | p99 change | Over 33⅓ ms | Over 50 ms |
|---|---|---:|---:|---:|---:|
| `final8` | moving | -0.9% / +12.3% | +2.7% / +2.6% | 0 → 0 | 0 → 0 |
| `finalSustained` | moving | +36.1% / +32.6% | -38.5% / -7.2% | 0 → 0 | 0 → 0 |
| `final16` | moving | -59.0% / +255.9% | +186.2% / -66.2% | 1 → 1 | 0 → 0 |
| `final32` | stationary | -3.2% / -34.8% | -4.6% / +249.1% | 2 → 2 | 0 → 0 |
| `final32` | moving | -14.8% / +46.6% | +41.5% / +6.8% | 0 → 4 | 0 → 1 |
| `final32Repeat` | stationary | +72.6% / -14.9% | -42.0% / +14.5% | 0 → 0 | 0 → 0 |
| `final32Repeat` | moving | +237.1% / +68.5% | -59.7% / -11.9% | 0 → 0 | 0 → 0 |
| `finalMoved` | moving | +60.8% / -2.0% | -33.8% / +11.5% | 22 → 28 | 3 → 5 |
| `finalSaved` | stationary | +5.0% / +45.0% | -6.5% / -39.5% | 0 → 0 | 0 → 0 |
| `clearDense` | stationary | -28.3% / -7.2% | +73.9% / +33.7% | 0 → 0 | 0 → 0 |
| `clearDense` | moving | -3.0% / +32.3% | +24.3% / -13.8% | 0 → 0 | 0 → 0 |
| `clearDenseLong` | stationary | +57.0% / +19.3% | -18.9% / +5.9% | 0 → 0 | 0 → 0 |
| `clearDenseLong` | moving | +35.3% / +67.2% | -17.6% / -42.5% | 0 → 0 | 0 → 0 |

Flat RD8 movement in the four-turn run improved 6.2% in mean FPS. Moving p99 rose 2.6% in both orders. Neither arm exceeded 33⅓ ms. The stationary pairs improved in both metrics. In the longer eight-turn series, moving FPS rose 33.8% and p99 fell 30.8%. Both orders improved. The longer run also took 30.7% more time to reach full drain on average, with pair changes of +56% and −4%.

The RD16 series had 500 → 205 and 200 → 711 moving FPS. Both orders took less time to drain and reduced allocation. Host activity varied substantially. The mean FPS alone is insufficient to predict the result for the next launch.

During the first final-code RD32 series the host one-minute load average was above 18 on 16 logical CPUs, with unrelated CPU work active. It fell to about 3 by the last control. The lock covers participating BTA launches. Other workloads can still compete for CPU and memory bandwidth. That series reduced time to drain by 38.5% and peak memory by 13.9%. Stationary FPS fell 26.6% and moving p99 rose 26.6%. The launcher was interrupted during the second child service. That service completed under the lock. The last two used the same frozen binaries and the four logs passed revalidation in the original order.

The later RD32 repeat used the same binaries and flags. Host load was lower. Moving FPS and p99 improved in both pairs. One stationary pair was slower. Both RD32 series reached 4,489 columns and reduced drain time by about 39%. Both increased the first-frame interval by about 200 ms. These launch intervals and the earlier regressions remain relevant even where sustained movement improved.

The final moving survival runs measured 290 → 466 and 603 → 591 FPS. Both pairs allocated at least 36% less on the game thread and uploaded about 46% fewer bytes. The mean FPS and p99 improved, while the number of long intervals increased. Stationary survival improved in both orders, including p99, with a 5% slower first frame. The two saved-world phases use separate instances of the same frozen save.

### Prior builds and the dense route

On the preceding checkpoints (`retained8`, `retained16` and `sky32`), the RD8 moving window improved in both orders, by 12% and 36% in FPS. One stationary pair had a 4% p99 loss. RD16 baseline variation was large. Moving runs were 220 → 801 and 516 → 754 FPS. The second pair's p99 rose 3.4%. One RD16 launcher received SIGTERM before the series could finish. Its partial series was excluded and all four launches were repeated. The RD32 moving runs improved in both orders, by 132% and 144%, with lower p99 in both. No timed flat RD8, RD16 or RD32 movement interval in these selected series exceeded 33⅓ ms.

The earlier moving survival replay improved both FPS and p99 in both orders. The second FPS gain was only 0.5%. Across the two launches, intervals over 33⅓ ms increased from 8 to 11 while intervals over 50 ms decreased from 3 to 1. Stationary survival FPS was close, with a 0.4% loss in one pair. The two processes per arm are insufficient for claims about all rare stalls.

### Time to coverage and memory

| Series | First ms | Drain s | Peak MiB | Main thread MB | Staged MB |
|---|---:|---:|---:|---:|---:|
| `final8` | 452.4 → 440.0 | 8.88 → 8.98 | 970.2 → 972.3 | 412.7 → 243.0 | 502.3 → 272.8 |
| `finalSustained` | 489.2 → 486.1 | 9.37 → 12.25 | 1,017.3 → 992.1 | 755.7 → 396.9 | 1,080.4 → 706.2 |
| `final16` | 465.7 → 492.0 | 59.58 → 33.26 | 1,022.4 → 1,052.6 | 1,224.3 → 548.3 | 1,624.8 → 1,224.3 |
| `final32` | 666.5 → 866.9 | 448.71 → 276.15 | 1,269.9 → 1,093.0 | 6,082.1 → 2,763.1 | 8,018.5 → 4,182.4 |
| `final32Repeat` | 364.7 → 561.8 | 268.50 → 164.54 | 1,520.5 → 1,076.8 | 4,939.1 → 2,164.5 | 8,132.8 → 4,306.5 |
| `finalMoved` | 589.1 → 513.3 | 22.82 → 17.91 | 1,077.0 → 1,082.1 | 1,181.9 → 714.5 | 730.0 → 394.1 |
| `finalSaved` | 507.9 → 532.4 | 18.48 → 14.19 | 1,025.3 → 1,010.0 | 550.5 → 332.4 | 454.0 → 300.2 |
| `clearDense` | 440.4 → 416.5 | 6.12 → 4.23 | 948.1 → 937.8 | 297.7 → 119.0 | 735.1 → 489.1 |
| `clearDenseLong` | 393.8 → 424.8 | 6.77 → 3.89 | 985.7 → 985.4 | 725.0 → 199.5 | 2,118.5 → 1,594.8 |
| `retained8` | 546.4 → 466.2 | 9.75 → 9.39 | 997.2 → 976.6 | 462.9 → 245.0 | 538.8 → 529.6 |
| `retainedDense` | 414.1 → 383.0 | 4.69 → 6.10 | 951.1 → 953.7 | 271.4 → 126.3 | 607.7 → 674.5 |
| `retained16` | 465.0 → 465.2 | 46.44 → 31.54 | 1,046.6 → 1,026.8 | 1,310.6 → 567.5 | 1,931.1 → 1,212.5 |
| `sky32` | 435.2 → 491.7 | 215.08 → 156.09 | 1,313.3 → 1,037.8 | 5,255.0 → 2,369.4 | 9,869.2 → 4,910.0 |
| `actorSaved` | 464.5 → 508.5 | 14.86 → 13.00 | 1,029.4 → 988.7 | 528.5 → 302.1 | 422.2 → 258.4 |
| `actorMoved` | 484.9 → 466.6 | 14.99 → 12.88 | 1,081.2 → 1,084.6 | 1,049.5 → 664.5 | 672.1 → 416.7 |

At the environment checkpoint, the first interval rose in both RD32 pairs, even with a shorter path to complete coverage and lower peak RSS. RD32 staged about half as many bytes and allocated 55% less on the game thread. The earlier moving saved-world peak rose about 3 MiB. RSS is the OS process high-water mark, including the Java heap, loaded libraries and native allocations.

### Native spawn and save

| Series | Window | Title s | First s | Near s | Drain s | Settle s |
|---|---|---:|---:|---:|---:|---:|
| `aheadEntry` | Full run | 5.55 → 5.74 | 1.88 → 1.64 | 2.82 → 2.55 | 6.19 → 6.46 | 7.57 → 7.72 |
| `actorNative` | Full run | 6.98 → 5.98 | 1.93 → 1.68 | 2.94 → 2.44 | 6.66 → 6.32 | 8.02 → 7.70 |
| `retainedNative` | Full run | 6.28 → 6.36 | 1.94 → 1.91 | 3.20 → 2.75 | 7.53 → 6.66 | 8.89 → 8.23 |
| `clearNative` | Full run | 6.39 → 6.96 | 2.16 → 3.26 | 3.16 → 5.04 | 6.91 → 8.86 | 8.49 → 11.33 |
| `clearRepeat` | Full run | 6.89 → 11.38 | 2.18 → 2.77 | 3.60 → 4.93 | 9.43 → 8.82 | 11.34 → 11.03 |
| `clearFinal` | Full run | 6.27 → 6.16 | 1.86 → 1.69 | 2.81 → 2.40 | 6.74 → 6.06 | 8.02 → 7.48 |
| `transferCargoPair` | Full run | 5.48 → 5.85 | 0.78 → 0.80 | 0.78 → 0.80 | 3.49 → 3.30 | 4.11 → 3.96 |
| `checkedCargo` | Full run | 7.15 → 6.19 | 0.99 → 0.89 | 0.99 → 0.89 | 4.23 → 3.82 | 5.01 → 4.59 |
| `retainedCargo` | Full run | 6.63 → 6.58 | 0.88 → 0.84 | 0.88 → 0.84 | 3.92 → 4.30 | 4.64 → 5.08 |
| `clearCargo` | Full run | 9.30 → 7.87 | 1.11 → 1.06 | 1.11 → 1.06 | 5.83 → 4.00 | 6.96 → 5.33 |

The combined controller reduced time to nearby coverage in both pairs. With the small-grid follow-up both `clearNative` and `clearRepeat` showed slower neighborhood coverage in both pairs. Loading p99 rose from 14.86 to 18.68 ms and from 16.24 to 21.51 ms respectively. The repeat included a 15.47 s process-to-title launch. Both the long title interval and the first terrain interval precede most of the empty rebuild work. The final consecutive comparison to the merged baseline (`clearFinal`) had 13.85 → 14.23 ms loading p99. All three series are included. No process had a missing player neighborhood, missing terrain draw or unbuilt player section at a sampled swap.

A separate [direct comparison](replacement-ablation.csv) used `09c46b3` as the control and `5d1bd15` as the candidate with four new launches at native spawn. First terrain improved 1.83 → 1.73 s and full settle improved 8.66 → 7.14 s, both in both orders. Near time was almost unchanged at 2.51 → 2.53 s. The loading p99 clock starts after swap 120 and ends at the start of the final quiet interval. Its p99 rose from 12.54 to 14.94 ms. The [frame counts and tails](replacement-entry.csv) show why both duration and the distribution matter. The two arms contained 3,558 and 2,096 measured intervals respectively. Seven and eight exceeded 16⅔ ms. Neither had an interval over 33⅓ ms. Total time above 16⅔ ms across those frames fell from 32.21 to 17.66 ms. The prefix column uses exactly the first 768 consecutive intervals, including early frames. These comparisons do not establish a consistent reduction in loading stalls.

The cargo scenario modifies 81 columns with signs and boats. All intervals below are milliseconds. The two write clocks have different meanings. The last observed region timestamp precedes the explicit force receipt. The merged baseline has no equivalent receipt. Immediate reopen can wait for work that was outstanding at the first menu frame.

| Series | Handler | Click to title | Last region | Force | Reopen | Click through reopen |
|---|---:|---:|---:|---:|---:|---:|
| `transferCargoPair` | 176.1 → 27.7 | 251.6 → 220.1 | 80.5 → 100.7 | — → 112.4 | 126.0 → 109.5 | 377.8 → 329.8 |
| `checkedCargo` | 211.5 → 32.2 | 300.8 → 220.8 | 104.7 → 124.5 | — → 137.4 | 124.1 → 129.9 | 425.1 → 350.8 |
| `retainedCargo` | 201.3 → 31.8 | 303.9 → 216.2 | 93.3 → 126.0 | — → 139.0 | 144.7 → 148.3 | 448.9 → 364.7 |
| `clearCargo` | 288.2 → 52.9 | 413.3 → 338.6 | 134.4 → 180.2 | — → 201.7 | 180.8 → 222.0 | 594.2 → 560.9 |

In both combined cargo series, the first title frame had zero earlier swaps after the click, compared with two on the control. The repeated cargo series had a 29% faster click to title and 19% faster click through reopening. The reopen step alone rose from 145 to 148 ms. Region writes also finished later. The first cargo launcher stopped after all four games had completed. Its four logs were independently checked as `checkedCargo` and the series was repeated as `retainedCargo`. Earlier RD8 and dense series also include completed child services whose parent launcher stopped. The first two small-grid native-spawn series resumed after launch three and launch two respectively, preserving the child services and the original four-launch order. Every included timing series was reprocessed from its four complete logs with identical probe and dependency checks.

With the small-grid change, the 81-column save handler fell from 288 to 53 ms, with no intervening swap before the title. The time to the title and through reopening improved by 18% and 6% on average. One pair was slower by 48% and 77% respectively. Explicit force took 144 and 259 ms. The immediate reopen step alone took 222 ms on average versus 181 ms in the control. The same build passed the write-failure barriers, dimension marker, three active shutdowns and the stock 81-sign, 81-boat recovery trial.

### Fresh travel

Each of four moves ends only after coverage, lighting, geometry, generation and quiet-frame checks. The movement interval includes preparation and settling after each move. Total settle includes entry. Each row uses its own matched control. Do not treat rows as paired comparisons with each other.

| Series | Window | First s | Entry p99 ms | Travel s | Travel p99 ms | Settle s |
|---|---|---:|---:|---:|---:|---:|
| `oreTravel` | Full run | 2.17 → 1.79 | 23.94 → 25.87 | 7.52 → 7.00 | 8.21 → 9.58 | 15.88 → 15.25 |
| `aheadTravel` | Full run | 2.22 → 1.73 | 24.26 → 20.24 | 7.77 → 7.32 | 8.20 → 8.98 | 16.15 → 15.52 |
| `memTravel` | Full run | 1.78 → 1.98 | 19.36 → 25.27 | 6.89 → 7.54 | 8.83 → 9.98 | 15.75 → 15.95 |
| `hotTravel` | Full run | 1.78 → 1.83 | 21.22 → 25.20 | 7.22 → 7.45 | 7.64 → 8.70 | 14.97 → 16.01 |
| `cutTravel` | Full run | 1.92 → 1.77 | 21.48 → 21.86 | 7.03 → 7.59 | 9.02 → 11.78 | 14.93 → 15.75 |
| `hudTravel` | Full run | 2.03 → 1.95 | 23.39 → 30.86 | 7.71 → 7.96 | 9.77 → 12.75 | 17.53 → 17.33 |
| `waveTravel` | Full run | 1.75 → 1.69 | 20.76 → 21.70 | 6.99 → 7.01 | 9.77 → 8.45 | 15.34 → 14.97 |
| `priorityTravel` | Full run | 2.07 → 1.67 | 20.96 → 22.52 | 8.70 → 6.87 | 8.61 → 10.47 | 17.27 → 14.56 |
| `retainedTravel` | Full run | 1.95 → 1.92 | 24.33 → 22.87 | 8.56 → 7.95 | 11.22 → 11.86 | 18.23 → 16.29 |
| `clearTravel` | Full run | 2.29 → 1.82 | 27.69 → 25.61 | 7.57 → 7.52 | 10.86 → 10.80 | 16.91 → 16.20 |

In the combined renderer series the four moves finished 7.2% sooner, with travel p99 up 5.7%. With the small-grid change, fresh movement averaged 7.575 → 7.519 s and 10.86 → 10.80 ms p99. The two pairs disagreed on both measures. Mean entry p99 fell 7.5%, with one 35% increase. The two new travel runs had five moving intervals over 33⅓ ms versus six on the control. Entry still had 22 versus 23. First terrain improved in both pairs. These results leave fresh-terrain stalls unresolved.

### Earlier checkpoints

These iterations informed the recorder threshold, sparse compute cutoff and handoff policy. `mem` is the local lighting and shared-page build. `flight` handed off all eligible frames. `pool` introduced bounded staging reuse and selective submission. `cut` increased the scene threshold to 32 with a four-cycle route. `hud` added the pass controllers and inspector. `transfer` is the earlier spawn worker. The earlier `ore` and `ahead` builds preceded the final provider and submission changes. The travel series also include duplicate coalescing in `hot`, the per-vein publication change in `wave` and priority neighborhood forecasts in `priority`.

| Series | Window | FPS | p99 ms | Drain s |
|---|---|---:|---:|---:|
| `memFlat` | stationary | 1,197.3 → 1,349.6 | 3.57 → 3.12 | 8.21 → 8.22 |
| `memFlat` | moving | 673.5 → 933.1 | 4.85 → 3.89 | 8.21 → 8.22 |
| `flightFlat` | stationary | 1,170.7 → 1,134.7 | 3.39 → 3.51 | 7.91 → 7.98 |
| `flightFlat` | moving | 708.4 → 890.6 | 4.63 → 4.32 | 7.91 → 7.98 |
| `poolFlat` | stationary | 1,298.4 → 1,217.3 | 3.31 → 3.47 | 7.73 → 8.65 |
| `poolFlat` | moving | 700.6 → 930.7 | 4.68 → 4.09 | 7.73 → 8.65 |
| `cut8` | stationary | 1,205.5 → 1,276.9 | 3.50 → 3.37 | 7.86 → 8.64 |
| `cut8` | moving | 1,072.3 → 1,155.0 | 3.67 → 3.79 | 7.86 → 8.64 |
| `hud8` | stationary | 1,242.4 → 1,405.0 | 3.58 → 3.46 | 7.79 → 7.70 |
| `hud8` | moving | 966.4 → 1,193.3 | 4.10 → 3.81 | 7.79 → 7.70 |
| `oreDense` | stationary | 494.5 → 591.2 | 5.19 → 4.88 | 3.68 → 3.84 |
| `oreDense` | moving | 559.5 → 696.1 | 4.76 → 4.34 | 3.68 → 3.84 |
| `memDense` | stationary | 475.2 → 506.0 | 5.24 → 5.37 | 3.98 → 3.97 |
| `memDense` | moving | 557.0 → 611.9 | 5.21 → 4.91 | 3.98 → 3.97 |
| `hudDense` | stationary | 559.3 → 502.9 | 4.78 → 5.40 | 5.26 → 3.84 |
| `hudDense` | moving | 550.3 → 627.9 | 5.28 → 5.00 | 5.26 → 3.84 |
| `transfer16` | stationary | 1,216.4 → 1,179.8 | 4.13 → 3.79 | 38.31 → 31.47 |
| `transfer16` | moving | 563.9 → 937.9 | 5.33 → 4.31 | 38.31 → 31.47 |

## Scope and handoff

The Java renderer controls the regular world, presentation and HUD passes. It still invokes the game's individual content producers once, including entity models and GUI widgets. Unrecognized vertex programs retain their exact draw and sparse command lists retain the CPU path. The game loop owns the simulation clock and extracts render commands at the original callback boundaries. A worker can encode sealed pages and submit a finished frame. There is no independently paced simulation snapshot or second game loop.

Fresh generation, seven ore calculations, initial skylight, terrain meshes, eligible pre-player preparation and final save capture have worker paths. The live decoration writes, light propagation, actor callbacks, mandatory loads and membership changes at the tick boundary remain ordered on the owner. The opening screen still waits for a valid world. A closing session can return to the menu before persistence. Reopening and shutdown must wait for durable publication. Shared pages and reusable pools cover specific hot allocations. The game still owns mutable entity and block state.

For a later performance pass, start from the [switches](options.md#scene-commands-and-local-ownership) and rerun the first stationary sign window, the two survival moves and the four fresh moves. Track time to first valid coverage and the 33⅓ ms tail alongside FPS. Trace the owner-side priority reads, dirty rebuilds and light callbacks separately from native queue waits. Compare process launches with the same prepared files before making a startup claim. No Neon session, release or launcher-profile update was performed.
