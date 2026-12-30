# Settings

The first launch creates `config/btaoptimisations.properties` in the game directory. Restart the game after editing it. All three settings default to `auto`.

| Setting | Values | Behaviour in `auto` |
|---|---|---|
| `renderer` | `auto`, `vulkan`, `opengl` | Uses Vulkan when the driver and installed mods support it. Falls back to OpenGL. |
| `world` | `auto`, `on`, `off` | Runs chunk loading, generation, decoration and lighting in parallel unless another mod changes world generation or storage. |
| `meshes` | `auto`, `on`, `off` | Builds chunk meshes in parallel unless another mod changes terrain rendering. Vulkan requires this mesh builder. |

JVM properties override the file. For example, `-Dbtaopt.renderer=opengl` overrides `renderer=auto` for that launch.

## Troubleshooting

Search the startup log for `[BTA Optimisations]`. It lists the active renderer and worker settings, along with any [mod conflicts](compatibility.md).

```text
[BTA Optimisations] Renderer: Vulkan. Chunks on all cores: on. Meshes on all cores: on. Examined 3 other mods
```

To isolate a problem, apply these changes in order and retest after each restart.

1. Set `renderer=opengl` to switch off Vulkan.
2. Set `meshes=off` to use BTA's mesh builder.
3. Set `world=off` to use BTA's chunk pipeline.
4. If the issue persists, remove the mod and retest.

If the game closes just after `Checking Vulkan support`, launch it again. In `auto` mode the next launch skips the check and uses OpenGL. If the check succeeds but Vulkan fails twice in a row before showing its first frame, the next launch also uses OpenGL. Delete `config/btaoptimisations.vulkan-starting` to retry Vulkan.

## Developer options

Use `-Dbtaopt.<key>=<value>` as a JVM argument or add `<key>=<value>` to the settings file. All times ending in `Micros` are in microseconds.

<details>
<summary>Worker scheduling and frame budgets</summary>

| Property | Effect |
|---|---|
| `workers=N` | Cap the worker count. |
| `leastWorkers=1` | Minimum active workers under load. |
| `frameMicros=5500` | Reduce active workers above this frame time. Includes GPU waits on integrated graphics. |
| `nice=10` | Linux worker niceness (0–19). |
| `meshMicros=1500` | Per-frame budget for new meshes. |
| `editMicros=4000` | Per-frame budget for nearby block edits. |
| `publishMicros=2000` | Per-frame budget for adding columns to the world. |
| `slices.done=0.85` | Target fraction of the tick interval by which tick processing should finish. |
| `disable.slices=true` | Run each tick in a single frame. |

</details>

<details>
<summary>Rendering</summary>

| Property | Effect |
|---|---|
| `caves=fast` | Skip sections behind solid ground before the GPU tests them. Single-pixel gaps between blocks can show sky instead of a cave. |
| `colours=fast` | Apply colour correction and gamma in fewer passes. Colour values can differ from BTA by one or two levels out of 255. |
| `disable.occlusion=true` | With `caves=fast`, draw sections behind walls. |
| `disable.probes=true` | Skip GPU visibility tests. |
| `disable.ground=true` | Use BTA's terrain shader in Vulkan. |
| `disable.post=true` | Use BTA's original post-processing shaders in Vulkan. |
| `disable.curve=true` | With `colours=fast`, apply gamma in a separate pass. |
| `disable.frameFlight=true` | Submit and present Vulkan frames on the game thread. Already the default in single player with tick slicing. |
| `disable.recorder=true` | Record Vulkan commands on the game thread. |
| `disable.parts=true` | Wait for the recorder at the end of a render pass and keep using one command buffer. |
| `disable.shaderCache=true` | Recompile Vulkan shaders at startup. |
| `disable.recipes=true` | Do not remember Vulkan pipelines between sessions. |
| `disable.sharedLight=true` | Allocate a separate light page per section. |
| `disable.apart=true` | Disable the large-buffer allocation workaround for AMD integrated GPUs. |

`caves=fast` and `colours=fast` trade exact rendering for speed and are off by default. See the [measured gains](performance.md#24-december-2026).

</details>

<details>
<summary>Startup, memory and saves</summary>

| Property | Effect |
|---|---|
| `rehearsal=0` | Skip title-screen warmup. |
| `disable.classes=true` | Skip preloading world classes at the title screen. |
| `veilMillis=1500` | Maximum time to hide initial frames behind the loading screen, in milliseconds. Set to 0 to show them immediately. |
| `disable.stock=true` | Disable reuse of block and light arrays. |
| `disable.detach=true` | Finish writing chunks before returning to the title screen. |

</details>

<details>
<summary>Diagnostics</summary>

| Property | Effect |
|---|---|
| `disable.NAME=true` | Disable a patch by name, e.g. `disable.RandomTicksMixin=true`. Dependent patches are disabled together. |
| `trace=true` | Log skipped patches at startup and chunk pipeline state once per second. |
| `audit=true` | Cross-check results against BTA at runtime, and print at exit how often each was compared. Significant overhead. |
| `pairs=true` | Allows `tools/bench.py --pairs` to draw a picture without the shortcuts of the terrain renderer. |
| `vkProfile=true` | Measure GPU and Vulkan submission times. |

</details>
