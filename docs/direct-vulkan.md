# Vulkan client for Java BTA 8.0.1

**Experimental, Linux X11, OpenJDK 17, Fabric 0.18.4-bta.11.** Use the stock client without a renderer argument for unsupported configurations. Raw GL mods, shader packs outside the stock shader interface and multisampled targets have no compatibility layer. This mode requires Vulkan 1.3 hardware with dynamic rendering, geometry shaders, multi-draw indirect, push descriptors, depth clip control and a present queue.

## How to run

Use the [dependency instructions](vulkan.md#building-and-reproducing) for the three pinned LWJGL 3.3.3 bindings. No Rust code or custom native renderer is involved. The normal build excludes the Vulkan implementation. For an offline trial use a disposable desktop and the original launcher libraries.

```bash
python3 build.py vulkan
python3 build.py probe
trial() {
    flock /tmp/bta-opt-bench-20261220.lock /home/kenar/.local/bin/agent-gui \
        env PRISM=/home/kenar/.local/share/PrismLauncher \
        bash src/test/isolated-renderer.sh taskset -c 0,2,4,6 "$@"
}
trial python3 run.py --renderer vulkan --rd 4 --order AB --terrain-views --packs >build/client-pair.log
python3 report.py --exact build/client-pair.log
```

The image diagnostic intentionally reports every changed hash. Keep its exit status and inspect the original full-size captures. The separate `interop` mode reproduces the earlier GL-dependent implementation. Do not compare its timing or device counters with the full client as if they were the same variant.

## Architecture

The original game still owns simulation, screens, camera, models, meshes, fonts, input, sound, callbacks, draw order and reloads. A low-priority mixin selects the pinned graphics call sites after ordinary injections. It routes them to a Java command encoder. The original classes and assets remain in the original client archive. The command encoder creates a GLFW_NO_API window, checks that no context is current and selects a physical Vulkan device. All commands use its graphics queue from the first frame to the last. There is no per-pass switching or interop allocation.

Vulkan owns buffers, sampled images, color and depth targets, material and lightmap updates, shader compilation, descriptor updates, render passes, synchronization, readbacks and the swapchain. Shaderc translates the running BTA shader stages into SPIR-V. Linked parameter blocks use explicit offsets. Named varyings match across stages and image/UBO bindings are resolved at draw time. This keeps the stock sky, fog, clouds, weather, entities, held items, fluids, GUI, text, overlays, shader effects and Photo Mode on the game's normal render paths.

Two frame slots own fenced 32 MiB upload rings. Resource deletion is deferred until completion of the last referencing slot. Stream vertices are word-aligned, including the 17-byte font format and the float bone index at byte 23 of the 27-byte entity format. Terrain fetches the unaligned UVs from aligned integer words, reusing triangle endpoints through a shared index buffer after raw equality checks. The client render targets keep bottom-origin coordinates. Only the final native Vulkan blit inverts the rows for the swapchain. Readbacks are confined to explicit screenshots and diagnostics. There is no CPU copy of the normal presentation image.

The driver makes the OpenGL binding unavailable during Vulkan launches. Verification additionally traces JVM class initialization. Legacy Display, DisplayMode, EventQueue and GlobalLock classes support the original keyboard, mouse and window bookkeeping. They do not create a graphics context. No LWJGL OpenGL function binding may initialize. The separate stock launcher remains necessary if a raw GL mod must run.
