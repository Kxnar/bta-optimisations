# How the mod works

Read this before you change something for the first time. It says what the parts are, which thread runs what, and where to look. The details are in the comment at the top of each class.

## The idea

BTA does nearly everything on one thread: it generates chunks, runs the game rules, builds the terrain and draws it. This mod does three things about that.

1. **It moves work to other threads**: generating, lighting, building terrain, saving.
2. **It does the same work with fewer steps**, mostly by reading arrays directly instead of asking for one block at a time.
3. **It draws with Vulkan** instead of OpenGL, if the computer can.

One rule stands above all of them: **the result has to be the same as in BTA**, down to the pixel and the block. A shortcut that changes anything is a bug. The only exceptions are two settings that are off by default and say so, `caves=fast` and `colours=fast`.

## The words

| Word | Meaning |
|---|---|
| column | 16 × 16 blocks from the bottom of the world to the top. BTA calls this a chunk. |
| section | 16 × 16 × 16 blocks. A column has 16 of them. |
| tick | One step of the game rules. There are 20 per second. |
| worker | One of our background threads. |
| mesh | The visible faces of a section, ready to be drawn. |
| patch, mixin | A class that changes one of BTA's, see below. |
| game thread | The thread that BTA does everything on. |

## The folders

Everything is in `src/main/java/btaoptimisations`. Start with the class in bold.

| Folder | What it does |
|---|---|
| `startup` | Runs first. **`PatchSelector`** checks the version of BTA and the other mods, and decides which patches apply. |
| `threads` | **`WorkerPool`** and the workers. |
| `world` | **`ChunkStreamer`** has the loaded columns, and `ChunkMemoryPool` uses their memory again. |
| `worldgen` | **`ChunkPipeline`** makes columns ready on the workers. The rest are faster versions of BTA's generators. |
| `lighting` | **`ColumnLightSolver`** lights new columns. `LiveLightingEngine` updates the light when a block changes. |
| `save` | **`WorldCloser`** saves in the background. The rest reads and writes region files faster. |
| `mesh` | **`MeshScheduler`** decides which sections need a new mesh, and `SectionMesher` builds one. |
| `vulkan` | **`VulkanRenderer`** has the parts of the renderer. `OpenGlOnVulkan` takes the game's OpenGL calls, and `TerrainRenderer` draws the blocks. |
| `pacing` | **`TickSlicer`** spreads a tick over several frames, so that frames come evenly. |
| `entity`, `texture`, `audio`, `crafting` | Small independent improvements. |
| `cache` | `CacheFile` keeps results between sessions. |
| `mixin` | The patches, in folders with the same names as above. |

`src/main/resources/btaoptimisations/vulkan` has the shaders. `src/bench` is a second, separate mod that plays the game by itself for tests and measurements. `docs/history` has old reports and is not needed for anything.

## How patches work

We cannot edit BTA's code, so the mod changes its classes while the game loads them. The library that does this is [Mixin](https://github.com/SpongePowered/Mixin/wiki). A mixin is a class such as

```java
/** What this changes about BTA, and why. */
@Mixin(value = ParticleEngine.class, remap = false)
abstract class ParticleListMixin {
    @Inject(method = "tick", at = @At("RETURN"))
    private void opt$pack(CallbackInfo ci) { ... }
}
```

This adds a call at the end of `ParticleEngine.tick`.

- **Mixins are thin.** They catch the call, and the real work is in an ordinary class next to them that can be read and tested on its own.
- **To find who changes a class of BTA**, search for `ClassName.class` in the `mixin` folder.
- **Names.** Private things that we add to a class of BTA begin with `opt$`. Methods for the rest of the mod begin with `btaopt$` and are in an interface, for example `ChunkHooks`. To use one, cast the object to the interface.
- **The list** of all patches is `btaopt.mixins.json`. Those for Vulkan are in `PatchGroups` instead, as they only apply if Vulkan is used.
- **`-Dbtaopt.disable.ParticleListMixin=true`** switches one off, which is the fastest way to find out which patch causes a problem.
- **To see BTA's classes after our changes**, run `./gradlew runGame -Dmixin.debug.export=true` and look into `run/.mixin.out`.

Two patches cannot be written as mixins and change the instructions directly: `OpenGlCallRewriter` sends OpenGL calls to our Vulkan renderer, and `StaticFieldRewriter` gives each worker its own copy of BTA's static fields.

### Why there are so many `getClass() ==` checks

Our shortcuts know what BTA's own classes do. Another mod can have a subclass that does something else. So we ask for the exact class, and everything else goes BTA's way.

## Threads

| Thread | What it does | May touch the loaded world |
|---|---|---|
| Game thread | Everything that BTA does | yes |
| Tick thread | Runs ticks, **in turns with** the game thread | yes |
| Workers | Generate, light, build meshes, compress saves | they read blocks and light for meshes |
| Scene recorder | Records Vulkan commands | no |
| Frame submitter | Gives finished frames to the driver, if ticks are not sliced | no |
| BTA's save thread | Turns columns into bytes | reads |
| `BTA closing world` | Saves the world after you leave it | the world that was left |
| Threads from `HelperThread` | Small jobs such as writing files. Each has a name that says what it does. | no |

**The tick thread is not a second game thread.** The two hand over to each other, so only one of them ever runs. Code that asks "am I on the game thread?" has to use `TickSlicer.logicalThread()`, which is the same for both.

**Workers have no queue.** Whoever has work is a `WorkerPool.Source` and is asked for its best job whenever a worker is free. So the nearest column always comes first, even if the player has just turned around.

### Locks

There are few, on purpose. None of them is held during slow work, except that of BTA's save thread.

| Lock | Guards |
|---|---|
| `ChunkPipeline.lock` | All `Column`s, `ColumnGraph`, `SaveBacklog`, `ColumnRecycler` |
| `MeshJobs.lock` | The jobs for meshes |
| `ChunkStreamer.loadedChunks` | The map of loaded columns, which other threads may search |
| The monitor of BTA's save thread | Region files |

Two rules make the rest safe:

- A worker that decorates a column has **reserved** the 3 × 3 columns around it. Nobody else writes to them.
- Once a column is part of the world, no worker writes to it.

A worker that builds a mesh reads the world **without** a lock, while the game may be changing it. This is fine because each change marks the section as outdated afterwards. A mesh with half a change in it is replaced at once.

## The life of a column

1. `ChunkStreamer.frame` tells the `ChunkPipeline` where the player is.
2. A worker makes its **terrain**, with `ColumnWork`: from the save if it is there, or else with `BaseTerrain`, `SurfaceGenerator` and `CaveCarver`.
3. Once its 8 neighbours have terrain, a worker **decorates** it: trees, ores, structures. This runs BTA's own code in a `WorkerWorld`, which only has those nine columns.
4. Once all neighbours are decorated and so are theirs, nothing can change the column any more. `ColumnLightSolver` works out its **light**.
5. The game thread puts it into the world (`ChunkStreamer.frame`), for at most 2 ms per frame. The column is **live**.
6. `MeshScheduler` has its meshes built, and `VisibleSections` hands them to the renderer.
7. When the player has left, the column is saved if it has changed. Once nobody can be using it, `ChunkMemoryPool` takes its memory for the next one.

## The life of a frame with Vulkan

1. **Ticks.** `TickBacklog` says whether a tick is due. `TickSlicer` runs a part of it, for as long as there is time.
2. **The world.** New columns and meshes are put in place, each with a time limit.
3. **The camera.** `LateTickView` says where everything is at this moment, between two ticks.
4. **Drawing.** BTA goes through its usual steps and calls OpenGL, which ends up in `OpenGlOnVulkan`. That keeps track of the settings in `OpenGlState`, and `DrawCalls` turns each draw into Vulkan commands. For blocks, `TerrainRenderer` takes over:
   - `SolidTerrainPass` finds the sections in the picture on the thread of the `SceneRecorder`.
   - `TerrainPlanner` first draws what was visible in the last frames. Then the GPU tests the boxes around all other sections against that, and draws only those that show.
   - Water and glass come later, from back to front.
5. **Gamma and colours.** BTA's own passes over the finished picture, unless `colours=fast` is set. By now the scene recorder is often still busy with the world. Then the game thread does not wait and goes on in a second command buffer, see `RenderPasses.leaveFor`.
6. **The end.** `Submissions` sends the commands to the GPU, and `Swapchain` shows the picture.

With OpenGL, steps 1 to 3 and 5 are the same. BTA draws our meshes by itself.

## Leaving a world

The title screen appears right away, and the world is saved in the background. `WorldCloser` describes the four steps. Everything that reads or changes a save first calls `WorldCloser.await`, so nobody can ever see an unfinished one.

## Files that the mod writes

| File, in the folder of the game | Content |
|---|---|
| `config/btaoptimisations.properties` | [Settings](options.md) |
| `config/btaoptimisations.vulkan-starting` | How often the game has started with Vulkan without showing a picture |
| `.bta-optimisations/` | Results that take long to work out: shaders, decoded pictures and sounds, colours and small versions of textures. You can delete it at any time. |

Saves have BTA's format, without any addition.

## Is it still the same as BTA?

`-Dbtaopt.audit=true` makes the mod work out each result twice, in our way and in BTA's, and stops with an error if they differ. When the game ends it prints how often each kind was compared. See [Audit.java](../src/main/java/btaoptimisations/startup/Audit.java) and [CONTRIBUTING.md](../CONTRIBUTING.md) for how to run it.
