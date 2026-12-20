# Client port status

Numbers follow the 75 data rows of the 19 December Rust port map, in order. A partial row names exactly what changed. The loader, game and hardware used in the checks are in [verification](verification.md).

## Terrain

| Rows | State | Implementation or next check |
|---|---|---|
| 1 | Implemented | Track dirty renderer identities in insertion order. Each run holds 64 stable slots. Deletion clears a bit without shifting later entries. Duplicates, indexed insertion or custom renderers fall back to an ordinary ordered list. |
| 2 | Adapted | A heap would change BTA’s far picks. Store the highest priority and near status per run, invalidate on camera movement, visibility changes, reset and insertion, and skip only complete runs that cannot affect the output. Preserve the unusual repeated-reference shift. Java still sorts near entries and commits rebuilds. |
| 3–4 | Stock | Rebuild remains synchronous. Unavailable neighbours still issue requests. False returns stay dirty. Quick load, per-frame limits and upload timing remain with BTA. |
| 5–7 | Partial | After all nine cache requests and the loaded check, a null block array with the stock air model needs only one identical no-op cell to initialise the tessellator. Allocated zero arrays and any renderer with prior tiles take the full loop. Skip empty tile removal sets. No neighbourhood snapshots yet. |
| 8 | Open | Worker meshing would share a static tessellator, mutable world queries, tile dispatch and GL calls. Isolate those first. |
| 9–12 | Different backend | The packed quad format, custom fallbacks, face merging and liquid encoding require shader, UV, AO and translucency changes. Preserve Java vertex layout and draw order. |
| 13–14 | Adapted | A sorted gap map tracks the first usable interior range. BTA rejects exact fits. Check the same rule, split or coalesce on insertion and removal, and locate live entries by binary search. Java retains allocation, growth, upload, visible buffers and multi-draw. |
| 15 | Adapted | Track nonempty slots by original array position. Walk set bits in ascending order, keeping the original rotating visibility test. Use the ordinary loop while more than half the slots are active. Reset makes an uncompiled renderer a candidate even with both empty bits set. |
| 16–18 | Open | Occlusion reuse, indirect GPU draws, reversed depth and pass reordering require separate visibility and GL state evidence. |
| 19 | Stock | BTA already meshes stars and clouds. |

## Dynamic rendering, UI and sound

| Rows | State | Implementation or next check |
|---|---|---|
| 20–22 | Stock | Entity and tile rendering uses live Java references. Model and spawner reuse would need skin, pose, equipment and preview lifetime tests. |
| 23–24 | Stock | BTA batches ordinary particles, then calls lit renderers separately. Keep every simulation and weather callback. No precipitation geometry cache yet. |
| 25–27 | Adapted | Keep every animation and mip step. Match each upload by texture, level, rectangle and exact bytes. Suppress only unchanged transfers with a 2 MiB atlas data limit, plus one lightmap. Drop cached content on allocation, deletion, restitch and direct texture updates. |
| 28 | Different backend | Keep the original display and post-processing chain. |
| 29–30 | Partial | Reuse atlas prefixes and the current internal crafting list. Reject impossible slot counts for ordinary shaped and shapeless recipes, and mismatched single item IDs before resolving stack copies. Keep live group, override, NBT, custom matcher and first-match handling. Guidebook search indexing remains open. |
| 31–34 | Partial | The recorder is a separate test mod. BTA preloads effects and streams music separately. Reuse a regular sound file’s URI while checking existence on every use. New files and directory changes take the live path. Preserve resource arrival, subtitles, source ordering and presence policy. Audio onset and device behaviour remain unmeasured. |
| 35 | Partial | Image transfer uses a single row of scratch. No atlas or pack reference is retained across reloads. |

## World

| Rows | State | Implementation or next check |
|---|---|---|
| 36 | Partial | Add a packed-coordinate membership index to the generation queue. Retain BTA's lock, copy, FIFO, pruning, interruption and synchronous takeover. |
| 37–40 | Open | Parallel preparation, ready results, pristine neighbour reuse and decoration overlays require private generators and exact publication, population and RNG order. Keep the original generator and six-entry prepared drain. |
| 41–44 | Partial | Filter climate ranges by temperature and humidity once per worker plane. Fill every matching altitude and variety using Java’s range test in insertion order. Retain numeric registry calls and gap diagnostics. Direct local indexing in the generator's private section arrays. Retain the original noise, block registry calls, null storage, counts, last chunk and packed section layout. |
| 45–47 | Partial | Use ordinary section arrays for heights, direct skylight and packed light reads. Preserve the asymmetric top and bottom bounds, opacity, old dark bytes, block light and null storage. Keep all loaded checks, legacy propagation, merge order and timing checks. |
| 48 | Implemented | Retain the actual fastutil random-tick set for a stationary single player after a full refill at retained capacity. Movement, player count changes and the initial growth pass use Java's loop. No skipped random draws. |
| 49–51 | Partial | Read ordinary tick cells directly, retaining all LCG draws and the live tick flag. Cache complete 5×5 neighbourhoods until eviction and retain the final provider lookup. Large spawn-cap queries walk a resident index in Java x/z order. Vertical masks and spawn-rule caching still need invalidation on raw writes. |
| 52–57 | Partial | Java already tracks ordered deadlines, section entities and path nodes. Reuse the positive neighbourhood test for moving entities, keeping pushes, per-entity updates and current bounds on Java. Finer item grids and shape pruning remain open. |
| 58–59 | Partial | Skip repeated eviction scans after a complete valid sweep until arrival, removal, forced centre, distance or player centre changes. Tick, intake and decoration still run. Clone copying remains on the original path. |

## Startup and storage

| Rows | State | Implementation or next check |
|---|---|---|
| 60, 63–65 | Partial | Reuse a private local ZIP filesystem only within the current recursive atlas enumeration. Each call still resolves resources and walks the original directory. Close on return or failure. Never reuse a previous pack, result array or miss. Persistent caching and selective language reload remain open. |
| 61–62 | Stock | The Java registry remains live. Do not embed the Rust exporter. The air path checks the current dispatch every time. |
| 66–67 | Partial | Read portal IDs directly inside ordinary chunks after the original requests. Preserve existence checks, colours and both search passes. Keep the most recent region soft reference under Java’s cache lock and invalidate on flush. There is no parallel disk reader. |
| 68–69 | Partial | Keep the three save FIFOs and the save lock. Index queued chunk identities and use array-backed queues. This does not create snapshots, merge independent chunks or change pending reads. |
| 70 | Partial | Batch small NBT writes, reuse one completed deflater per thread and promptly close region inputs. Remap repeated biome IDs within each v2 or v3 section. Keep the original compression level, byte ordering, NBT and region framing. |
| 71–74 | Open | Parallel compression, grouped writes, dirty-only batches and background close need session ownership, fault injection, retries, same-save reopen and durability checks. |
| 75 | Excluded | Never clamp catch-up ticks or change the simulation clock. |

The separate server study, speculative GPU generation and distant terrain are outside this client implementation. No upstream renderer code or game assets are distributed.
