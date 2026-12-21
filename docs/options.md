# Client options

The default profile uses Java 17, BTA 8.0.1 and BTA Fabric Loader 0.18.4-bta.11. It keeps the player's graphics, distance, tick rate and save settings. The mod checks original client class hashes and loaded mod versions before installing mixins. Unknown combinations disable patches. A stock launch uses a separate copy of the fixture with the performance mod absent.

## Experiments

These JVM arguments are all off by default. Add a flag to a separate test instance's Java arguments to try it. Several options depend on a clean client and incompatible or unsupported configurations use the ordinary path.

| Java argument | Scope and reason |
|---|---|
| `-Dbtaopt.frameStreaming=true` | **Disposable saves only.** Publish up to six prepared columns per frame. The changed moment of admission can affect simulation. [Tests and limits](engine.md) |
| `-Dbtaopt.packedLights=true` | Pack the older entries in the light queue. The active merge window and processing order stay intact. |
| `-Dbtaopt.immediate=true` | Try combining compatible consecutive triangle lists. No merges occurred in the measured scenes. |
| `-Dbtaopt.vkProfile=true` | Collect Vulkan submission, acquire, presentation and device timestamps on supported queues. Use separate diagnostic runs. |
| `-Dbtaopt.adaptive=true` | Estimate surface work, split across complete horizontal planes and run small sections on the caller. Mixed results across three clients. |
| `-Dbtaopt.paceUploads=true` | With `gpuUpload`, use ordinary CPU expansion if the preceding dispatch fence is still busy. Never defers a rebuild. |
| `-Dbtaopt.visibility=true` | Share conservative frustum rejections across nearby boxes and clip wholly rear-facing instances of the pinned particle shader after callbacks. |
| `-Dbtaopt.probes=true` | Combine the loaded-map membership test and lookup for local random ticks and light scheduling. Inconclusive warm lighting times and slower first passes. |
| `-Dbtaopt.gpuTerrain=true` | [Experimental Linux base terrain](client-phase.md) on a private GL 4.3 context with shader int64. Always computes and checks a CPU reference. Independent of mesh upload. |
| `-Dbtaopt.gpuUpload=true` | Transfer compressed opaque CPU faces and expand to BTA vertices on GL 4.3. Faster in the isolated rebuild test, mixed wall time in fresh worlds. [GPU checks](gpu-upload.md) |
| `-Dbtaopt.indirect=true` | Reuse unchanged GL draw command buffers. The median replay pair was slower. |
| `-Dbtaopt.uniforms=true` | Reuse bit-identical built-in shader inputs. No reliable gain in 16,384-frame windows. |
| `-Dbtaopt.cursor=true` | Reuse local chunk probe coordinates and empty tile snapshots. Fewer allocated bytes, slower warm rebuilds. |
| `-Dbtaopt.lightBounds=true` | Rule out disjoint light updates before testing for a merge. Two of three pairs were slower. |
| `-Dbtaopt.terrainCache=true` | Reuse eight unlit bases per standard overworld generator. Most normal requests visit a position only once. Requires the base terrain worker. |
| `-Dbtaopt.lookahead=true` | Prepare the next pair of density fields. This selects the speculative path instead of concurrent base interpolation. |
| `-Dbtaopt.readAhead=true` | Try an extra region read during travel. Saved entry already verifies one predicted sector at a time. |
| `-Dbtaopt.pipeline=true` | Overlap a page of compression with subsequent serialization. Slower in the first close trial. |
| `-Dbtaopt.batch=true` | Allow grouped final compression under the existing ownership barrier. The normal writer often finishes before the wait. |
| `-Dbtaopt.batch=true -Dbtaopt.admit=true` | Try to collect the final local save requests before releasing an uncontested writer lock. Small real-menu sample. |

Use the [client comparisons](client-checks.md) and [terrain and region checks](third-wave.md) for results and limitations. A setting that changes the client JAR, shader pack, area or mod set requires its own validation.

## Isolation

[Local lifecycle](lifecycle.md) covers the default single-player changes. The following switches isolate individual paths during testing.

| Switch | Effect |
|---|---|
| `-Dbtaopt.disable.finalWrites=true` | Wait for ordinary save publication before leaving through the pause menu. |
| `-Dbtaopt.disable.spawnReads=true` | Disable the saved-entry sector forecast. |
| `-Dbtaopt.disable.fastSurface=true` | Use the pinned surface pass with the earlier local biome shortcut. |
| `-Dbtaopt.disable.ViewerMixin=true` | Run preview-world block queries through the ordinary world methods. |
| `-Dbtaopt.disable.PreloadMixin=true` | Decode preloaded effects without the disk PCM cache. |
| `-Dbtaopt.disable.BackgroundMixin=true` | Use the game's menu image decoder without the prepared background caches. |

For a problem investigation, individual defaults can be turned off with `-Dbtaopt.NAME=false`. The supported names are `atlas`, `bands`, `baseTerrain`, `fluids`, `items`, `mesh`, `mixed`, `neighbours`, `packed` and `schedule`. Disabling `mixed` removes the three general model hooks. The opaque halo classification belongs to the worker path. Disabling `packed` keeps the worker's expanded output and removes eligibility for compressed GPU transfer. Some fast paths are automatically disabled with HalpLibe or on systems exposing fewer than four CPUs.

Use `-Dbtaopt.disable.CodecMixin=true` to isolate PCM assembly and scratch reuse.

The separate verification driver enables additional assertions and optional test hooks. Leave `btaopt.audit` and trace properties unset for normal play. Never add the probe or timing recorder to a player profile.

## Replacement terrain experiments

See [the renderer notes](renderer.md) for the exact comparison procedure and backend limitations. All of these paths are opt-in.

| Argument | Effect |
|---|---|
| `-Dbtaopt.renderer=gl` | Resident terrain on OpenGL 4.5 with shader draw parameters. Requires the pinned shaders and compatible client stack. |
| `-Dbtaopt.renderer=vulkan` | Use the [full Java LWJGL Vulkan renderer](direct-vulkan.md) on Linux X11. Requires the separate Vulkan build and bindings. |
| `-Dbtaopt.swapTarget=true` | Render the final pass directly into a Vulkan swapchain image. The driver option is `--vk-swap`. |
| `-Dbtaopt.vulkanPackets=true` | Retain cube records, exact corner dictionaries, free-form quads and ordered indirect lists in Vulkan. The driver option is `--vk-packets`. |
| `-Dbtaopt.vulkanCull=true` | Generate perspective terrain commands with Vulkan compute. Requires Vulkan packets and a graphics queue with compute. Use `--vk-cull` without `--greedy`. |
| `-Dbtaopt.renderer=interop` | Historical [GL interop terrain experiment](vulkan.md). |
| `-Dbtaopt.renderer=zink` | Diagnostic only. Request process-local Mesa Zink with the disposable driver. |
| `-Dbtaopt.greedy=true` | Retain compatible two-dimensional opaque rectangles and use fragment derivatives across repeats. Requires resident GL or Vulkan packets. Changes interpolation. |
| `-Dbtaopt.directional=true` | Test projected winding of packed GL cube faces. Vulkan compute includes its own conservative direction test. |
| `-Dbtaopt.hiz=true` | Build a depth hierarchy from current opaque draws. GL tests the suffix of eligible lists. Vulkan compute tests later lists against the existing depth attachment. |

Do not combine the replacement with the earlier `gpuUpload` or `indirect` experiments. The separate native Vulkan replay and timing flags belong to disposable diagnostics only.

## Isolating engine changes

Use `-Dbtaopt.disable.burst=true` to limit dirty selection to one pass and `-Dbtaopt.disable.detach=true` to wait for final chunk capture on quit. Disabling detach also disables the detached batch's Linux file flush. The ordinary write barrier still applies. The Vulkan controls `-Dbtaopt.disable.streamCache=true` and `-Dbtaopt.disable.shaderCache=true` turn off reuse of small streams and compiled shader stages respectively. For the previous inline compute behavior, combine `-Dbtaopt.disable.groupCompute=true` with `-Dbtaopt.computeMinimum=0`.

The [engine report](engine.md) covers the class sharing experiment. Its archives belong to the disposable benchmark only.

## Vulkan frame renderer

The pinned direct Vulkan client runs the Java frame renderer by default. These switches isolate its parts for comparison. See the [verification and timings](frame-renderer.md).

| Java property | Effect |
|---|---|
| `-Dbtaopt.frameRenderer=false` | Keep the Vulkan backend and BTA frame traversal. The fixture equivalent is `--stock-frame`. |
| `-Dbtaopt.earlyPresent=true` | Present an uncapped direct world image after screenshots, before the next update. Use `--early-present` with `--vk-swap` for diagnostics. |
| `-Dbtaopt.disable.frameMaterials=true` | Keep name-based BTA material uploads. |
| `-Dbtaopt.disable.hudText=true` | Rebuild the information panel glyphs on every draw. |
| `-Dbtaopt.disable.interleaved=true` | Bind each vertex attribute separately. Disabled attribute constants still use the current submission only. |
| `-Dbtaopt.disable.neutralPost=true` | Always use the general post shaders. |
| `-Dbtaopt.disable.visibilityRows=true` | Test the moving camera without the grouped terrain bounds. |
| `-Dbtaopt.disable.indirectCount=true` | Issue fixed-size indirect command sequences on devices with counted draws. |
| `-Dbtaopt.computeMinimum=16` | Set the smallest ordinary list eligible for compute culling. |
| `-Dbtaopt.disable.directKeys=true` | Route world reads through the ordinary provider methods. |

### Scene commands and local ownership

These switches are useful for isolating the [replacement renderer and streaming work](engine-replacement.md). The standard build has the local world changes. Graphics switches apply to direct Vulkan only.

| Java property | Effect |
|---|---|
| `-Dbtaopt.disable.scenePackets=true` | Record graphics directly on the client thread. Also disables the scene command builder and queue handoff. |
| `-Dbtaopt.disable.sceneVisibility=true` | Keep ordered indirect graphics commands and remove the model, skinned mesh, text and particle compute stage. |
| `-Dbtaopt.sceneMinimum=32` | Minimum scene records for a GPU command-building dispatch. Smaller sets use full indirect commands. |
| `-Dbtaopt.disable.recorder=true` | Encode all graphics snapshot pages locally. |
| `-Dbtaopt.recorderBatch=96` | Minimum draws before lending a page to the recorder, subject to page capacity. |
| `-Dbtaopt.disable.frameFlight=true` | Keep queue submission and presentation on the game thread. |
| `-Dbtaopt.alwaysFrameFlight=true` | Hand off every eligible uncapped gameplay frame. Early presentation uses the synchronous path and takes precedence. |
| `-Dbtaopt.disable.ProviderMixin=true` | Use the threaded BTA provider and ordinary lighting implementation. |
| `-Dbtaopt.disable.spawnSession=true` | Keep pre-player terrain and lighting preparation on the client. |
| `-Dbtaopt.disable.EntryMixin$Session=true` | Read both metadata files in the constructor. Quote this property in a shell to protect the dollar sign. |
| `-Dbtaopt.disable.clearMeshes=true` | Disable extra uncompiled air rebuilds on small direct Vulkan grids. |
| `-Dbtaopt.disable.columnStage=true` | Skip frame-based height plans and mesh forecasts for incoming columns. |
| `-Dbtaopt.disable.terrainAhead=true` | Disable the six-column fresh overworld preparation window. |
| `-Dbtaopt.disable.sharedLight=true` | Keep independent light arrays for generated and loaded sections. |
| `-Dbtaopt.disable.nearForecast=true` | Stop predicting density inputs for the next selected priority rebuilds. |
| `-Dbtaopt.disable.veinOverlap=true` | Wait for the whole group of ore paths before consuming its results. |
