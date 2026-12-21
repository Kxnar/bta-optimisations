# Java terrain and Vulkan presentation

This is a Linux X11 experiment for the pinned BTA 8.0.1 client, Fabric 0.18.4-bta.11 and OpenJDK 17. **Keep it opt-in.** Stock image comparisons fail and the interop cost is considerable. The ordinary build and installed profile do not require Vulkan.

The production Vulkan JAR used for verification is `34cf7acc6ec42cad8ecd0a2744ca4236f7006c3797c65c5f09c83ae8040d720d`. The verification driver is `71ce4dcf02cdc2b8592545ea2bdd91559f9b9a4d706bfd486c2c6a8bb3df404c`. The ordinary build of the same Java sources, omitting the optional module, is `c276047641d740219d82d0573496ea718396a350f4733fbd51bbd2bbed27936e`.

## Ownership

* BTA runs the game loop, world, ticks, callbacks, region selection, model queries, packed mesh publication and original pass order. No Rust or wgpu code runs. The read-only design references were the Rust Edition arena, culler, terrain shader, pass and headless-test organization at `664781c` and `0b7245b`. A separate Java implementation avoids imposing the Rust world's section, atlas, depth, asset, window and callback contracts on the client.
* LWJGL creates a Vulkan 1.3 device with graphics, compute and X11 present support on the UUID of the client's GL adapter. The module requires dynamic rendering, clip control, indirect first instances, multi-draw and Linux file-descriptor sharing for memory and semaphores. It uses the system Vulkan loader and standard LWJGL shaderc. There is no custom native library on this path. The old optional one-shot diagnostic and the explicitly named Zink experiment in [the baseline](renderer.md) are separate.
* On an eligible terrain pass Vulkan consumes the actual visible lists. A Vulkan compute pipeline tests section bounds and emits ordered indexed or direct indirect commands. A barrier makes the shader writes visible to indirect fetch. Original primitive and region ordering matter for equal depth. Four indexed vertices share the six triangle indices. Free-form models and fluids retain explicit UV, normal, light, shade and tint bytes. Where profitable, a merged cube record plus an ordered tile map recovers each original triangle. The separate long-triangle GL experiment still changes interpolation.
* Shaderc compiles the hash-checked runtime terrain pair with explicit Vulkan bindings. Every list gets its own dynamic UBO offsets for matrices, fog and draw parameters. GL copies the actual UBO ranges on the GPU and supplies the linked scalar and vector uniforms from program state. The CPU never downloads pixels or indirect commands for normal presentation. The material atlas, masks, mip levels and lightmap are copied on the GPU on allocation and tracked changes.
* Vulkan loads existing scene color and depth, executes solid and translucent terrain with the live cull, mask, depth and blend states and returns both attachments. The original transparency depth pass and its color pass remain in order. The GL context continues to own the original window setup, input, sky, clouds, non-terrain rendering, overlays, post effects, GUI and Photo Mode. A GL compute pass packs the completed back buffer with a single vertical inversion and RGBA to BGRA conversion. Vulkan acquires an image, copies that buffer, transitions the image and calls `vkQueuePresentKHR` instead of the GL swap once terrain is active. An initial menu or a renderer without resident terrain still swaps through GLFW.
* One 128 MiB device-local allocation holds the 64 MiB geometry mirror, uniforms, candidates, commands, indices and bounded image exchange. This is **additional** to the resident GL buffer, stock logical VBO, CPU fallback and private attachments. The GL driver and native renderer serialize through exported binary semaphores and explicit queue ownership transitions. A twelve-slot command ring can wait for an in-flight fence on reuse. Device idle waits occur on teardown or image reconfiguration. The exchange is GPU-resident, with substantial bandwidth and synchronization costs. This implementation does not meet the original matched-memory objective.
* The ordinary client defaults to stock. Unsupported capabilities, missing optional classes, incompatible shaders and unsupported stacks leave normal terrain available. A mixed list with a spill keeps the GL path. Unsupported draw states can also use GL. Unlink restores the logical VBO before switching shaders. The final pad after a live shader reload exercises this fallback until sections are rebuilt. A successful launch alone cannot establish Vulkan coverage. The driver checks device matching, actual dispatch, draw and presentation counters, failures and, under audit, the returned command bytes.

## Building and reproducing

The optional build expects exactly these three dependencies under the ignored build directory. Download them separately. The builder checks SHA-256 values in [build.py](../build.py) before use. The disposable driver adds them to the classpath of both controls and candidates. They are not copied into the mod or the repository.

```bash
mkdir -p build/vulkan
for file in lwjgl-vulkan-3.3.3 lwjgl-shaderc-3.3.3 lwjgl-shaderc-3.3.3-natives-linux; do
    curl --fail --location --output "build/vulkan/$file.jar" \
        "https://repo.maven.apache.org/maven2/org/lwjgl/${file%%-3*}/3.3.3/$file.jar"
done
python3 build.py vulkan
python3 build.py probe
```

The normal `python3 build.py` overwrites the local candidate with a build that excludes the Vulkan module. Use only disposable, offline runs. The following launcher keeps BTA's X11 client inside the private desktop. PRISM identifies the existing read-only source for libraries and resources. The performance comparisons use the frozen `ee777bb` JAR named in the [baseline](renderer.md).

```bash
trial() {
    flock /tmp/bta-opt-bench-20261220.lock /home/kenar/.local/bin/agent-gui \
        env PRISM=/home/kenar/.local/share/PrismLauncher \
        bash src/test/isolated-renderer.sh taskset -c 0,2,4,6 "$@"
}
trial python3 run.py --rd 4 --order BA --renderer vulkan --terrain-views --packs >build/vk-pair.log
python3 report.py --exact build/vk-pair.log
trial python3 run.py --rd 4 --order AB --renderer gl --terrain-views --packs >build/gl-pair.log
python3 report.py --exact build/gl-pair.log
trial python3 run.py --rd 4 --order BA --renderer vulkan --gl41 --angles >build/fallback.log
python3 report.py --exact build/fallback.log
trial java -cp "$(python3 -c 'import build;print(":".join(map(str,[build.OUT/"test.jar",build.MOD,*build.DEPS])))')" dev.kxnar.bta.mesh.DepthTest
reference=build/baseline/bta-optimisations-0.1.0.jar
for rd in 8 16 32; do
    trial python3 run.py --order BAAB --baseline "$reference" --renderer vulkan --rd "$rd" --render-route >"build/vk-rd$rd.log"
    python3 report.py "build/vk-rd$rd.log"
done
```

The Vulkan image gate deliberately returns failure while pixels differ. For visual inspection only, the private desktop can expose the fixture window by adding `-Dfixture.showWindow=true` to the test JVM. Default launches keep it hidden. The render route uses a Creative player to prevent an idle Survival death during the high-distance drain. Both builds continue ticking normally, with any position corrections reported. Saved RD8 replays retain the original Survival save.

## Findings

The first device probes caught an unsigned device-limit field and a lost feature chain. A subsequent launch failed before queue submission because the semaphore call required an empty texture list. Those runs fell back and were rejected. An early live build bound both uniform blocks too early. Reading the assigned fog binding at draw time reduced the angle-zero error from 53,101 pixels to 554. In the isolated desktop the actual Vulkan swapchain showed the world, fog, hand, GUI and toast overlays. The ordinary hidden-window fixture gives a black desktop capture even while rendering internally.

RADV Renoir reports no optimal X8_D24 depth attachment. The incoming BTA target has 24-bit depth. The live path uses D32 float with the original negative-one-to-one clip range and positive viewport height. The GL compositor writes depth back to the original target. This preserves the direction of depth testing, with different fixed-point quantization and interpolation. The [earlier depth comparison](renderer.md) found deviations up to four D24 codes. Near texture boundaries there are also large individual color differences. The exact cause of every pixel mismatch has not been isolated.

The Vulkan audit compared 1,519,800 indirect-command bytes, 75,990 commands, 7,235 draws and 1,501 presentations. It reported no skipped eligible lists, waits for command slots or spill in this flat fixture. The same scene changed from per-list exchange to 1,815 pass submissions. The reported GPU transfer count dropped from 51.3 GB in the earlier unbatched run to 15.7 GB in this run. This counts specified copies, not memory-controller traffic. The flat scene exercises opaque lists. A separate saved overworld launch exercised actual blended and depth-only terrain. The one-shot Vulkan replay is never used as evidence of live operation.

The final stock comparison passed **51 of 85** ordered records. The failures were the scene, eight turn sequences and eight angle images, the moving sequence, billboard and container images, ten pad records before reload and both Photo Mode records. The reload pair matched through the GL fallback. The command audit is independent of image accuracy. No tolerance, pixel masks or changed simulation settings were applied to make those records pass.

## Earlier OpenGL checkpoint

The preserved [20 launches](renderer-runs.csv) compare `bc2ae2d` with `ee777bb` before the indexed renderer or Java Vulkan work. Median paired percentage changes follow. Negative time changes are improvements.

| Workload | Stationary FPS | Stationary p99 | Moving FPS | Moving p99 | First frame | Drain |
|---|---:|---:|---:|---:|---:|---:|
| RD8 Survival | −7.44% | −0.23% | −5.00% | +6.39% | Separate windows | — |
| RD8 Creative | −10.23% | +3.28% | −4.34% | +2.50% | +25.29% | −6.16% |
| RD16 Creative | +6.94% | +1.98% | +6.64% | +2.50% | +36.14% | −25.96% |
| RD32 Creative | −0.27% | −1.23% | +14.86% | −11.43% | +38.07% | −39.65% |

The later indexed checkpoint `fea9841` reproduced the incoming JAR SHA-256 `a4ba9c73396934a68cc30048f81728e38f44b4cc1c8c9b24fb94fc4cf932bfb4` and passed an independent 85-record stock comparison. Sorting mixed models by face had previously changed nine pixels across nine moving frames, even with face rejection disabled. The checkpoint keeps their draw order. Later integration restored raw halo validation at publication, cleared reusable chunk references, separated scalar uniform slots, tightened GL state checks and restored the compact retained rectangle path. No measurements from the indexed checkpoint are attributed to the final Vulkan build.

Integration with the sibling branch was deliberately left separate. At `20b1931`, overlapping tracked paths include both build and verification drivers, options, mixin lists, the pinned-client selector, probe configuration, scenario, window fixture and Java test entry point. Review those files before any future integration.
