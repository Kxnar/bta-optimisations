# Client port status

Numbers follow the 75 data rows of the 19 December Rust port map, in order. Rows distinguish implemented work, backend dependencies and remaining checks. The loader, game and hardware used in the checks are in [verification](verification.md).

## Terrain

| Rows | State | Implementation or next check |
|---|---|---|
| 1 | Implemented | Track dirty renderer identities in insertion order. Each run holds 64 stable slots. Deletion clears a bit without shifting later entries. Duplicates, indexed insertion or custom renderers fall back to an ordinary ordered list. |
| 2 | Adapted | A heap would change BTA’s far picks. Store the highest priority and near status per run, invalidate on camera movement, visibility changes, reset and insertion, and skip only complete runs that cannot affect the output. Preserve the unusual repeated-reference shift. Java still sorts near entries and commits rebuilds. |
| 3–4 | Partial | Accept a worker result only if world, origin, renderer reuse generation, model generation, AO option, raw block IDs and light bytes still agree. A failed match uses the live synchronous path. False rebuilds stay dirty. Quick load and per-frame budgets stay with Java. |
| 5–7 | Adapted | Keep all nine requests. Read an aligned centre directly. With the stock air model, absent storage or an all-zero array needs only one no-op cell. For ordinary opaque cubes, capture the centre and a one-cell halo from 27 sections. Row masks reject buried cells. Other models, previous tiles and unsupported heights take the original traversal. |
| 8 | Adapted | Run the upper eight rows of a supported section on one daemon while the caller runs the lower eight. The two halves form a single ordered buffer. No queued work survives a rebuild. All GL calls, tile handling and publication remain on the render thread. Busy workers fall back. |
| 9–12 | Different backend | The packed quad format, custom fallbacks, face merging and liquid encoding require shader, UV, AO and translucency changes. Preserve Java vertex layout and draw order. |
| 13–14 | Adapted | A sorted gap map tracks the first usable interior range. BTA rejects exact fits. Check the same rule, split or coalesce on insertion and removal, and locate live entries by binary search. Java retains allocation, growth, upload, visible buffers and multi-draw. |
| 15 | Adapted | Track nonempty slots by original array position. Walk set bits in ascending order, keeping the original rotating visibility test. Use the ordinary loop while more than half the slots are active. Reset makes an uncompiled renderer a candidate even with both empty bits set. |
| 16–18 | Open | Occlusion reuse, indirect GPU draws, reversed depth and pass reordering require separate visibility and GL state evidence. |
| 19 | Stock | BTA already meshes stars and clouds. |

## Dynamic rendering, UI and sound

| Rows | State | Implementation or next check |
|---|---|---|
| 20–22 | Stock | Entity and tile rendering uses live Java references. Model and spawner reuse would need skin, pose, equipment and preview lifetime tests. |
| 23–24 | Adapted | Compact particle deaths in tick order, keeping indexed access, additions from callbacks and random cap removal live. BTA batches ordinary particles and calls lit renderers separately. Rain, snow and other surface queries skip absent sections and read material from present cells. Weather ticks, random draws and geometry are unchanged. |
| 25–27 | Adapted | Keep every animation and mip step. Match each upload by texture, level, rectangle and exact bytes. Suppress only unchanged transfers with a 2 MiB atlas data limit, plus one lightmap. Drop cached content on allocation, deletion, restitch and direct texture updates. |
| 28 | Different backend | Keep the original display and post-processing chain. |
| 29–30 | Partial | Reuse atlas prefixes and the current internal crafting list. Reject impossible slot counts for ordinary shaped and shapeless recipes, and mismatched single item IDs before resolving stack copies. Keep live group, override, NBT, custom matcher and first-match handling. Index guidebook pages after each update. Validate ordered group keys on every search, reuse group positions and rebuild each variant list using the current recipes. All search, slot, translation and adapter callbacks run. |
| 31–34 | Partial | The recorder is a separate test mod. BTA preloads effects and streams music separately. Reuse a regular sound file’s URI while checking existence on every use. New files and directory changes take the live path. Preserve resource arrival, subtitles, source ordering and presence policy. Audio onset and device behaviour remain unmeasured. |
| 35 | Partial | Image transfer uses a single row of scratch. No atlas or pack reference is retained across reloads. |

## World

| Rows | State | Implementation or next check |
|---|---|---|
| 36 | Partial | Add a packed-coordinate membership index to the generation queue. Retain BTA's lock, copy, FIFO, pruning, interruption and synchronous takeover. |
| 37–40 | Partial | For a standard overworld density generator, evaluate the two independent Perlin limit fields concurrently on machines exposing at least four CPUs. A single idle-expiring daemon receives only the upper noise bank and numerical arguments. No waiting jobs. The caller joins both fields before any terrain writes. Count loaded neighbours at publication and eviction. Reject incomplete decoration neighbourhoods under the resident map lock and retain the full Java check on positive candidates. Keep the six-entry prepared drain. An optional one-request lookahead also prepares both limit fields for the next queued coordinate. Discarded jobs finish at the idle barrier and the session joins its outstanding work on close. Preparation of whole chunks, shared pristine terrain and decoration overlays remain open. |
| 41–44 | Partial | Filter climate ranges by temperature and humidity once per worker plane. Fill every matching altitude and variety using Java’s range test in insertion order. Reuse the three existing climate arrays throughout the sixteen overworld section lookups. Retain altitude shifts, numeric registry calls and gap diagnostics. Direct local indexing in generator block arrays and surface biome reads. Cache up to 1,024 detached coordinate copies for the provider’s last-query slot. Keep Java noise, registry calls, null storage, accounting and the packed section layout. |
| 45–47 | Partial | Use ordinary section arrays for heights, direct skylight and packed light reads. Preserve the asymmetric top and bottom bounds, opacity, old dark bytes, block light and null storage. Reuse completed legacy light update records by layer with at most 256 per layer per engine. Only the owner thread recycles after propagation returns. Keep all loaded checks, legacy propagation, merge order and timing checks. |
| 48 | Implemented | Retain the actual fastutil random-tick set for a stationary single player after a full refill at retained capacity. Movement, player count changes and the initial growth pass use Java's loop. No skipped random draws. |
| 49–51 | Partial | Seed a 64-bit mask from live tick flags on chunk load. Mark a four-block band on a tickable write, four bands on bulk updates and every band on unknown or repaired data. Preserve every LCG draw. Cache complete 5×5 neighbourhoods until eviction. Reuse 289 temporary single-player spawning positions after clearing the set. Keep each loaded lookup, RNG draw and spawn rule live. Large spawn-cap queries walk a resident index in Java x/z order. |
| 52–57 | Partial | Java already tracks ordered deadlines, section entities and path nodes. Reuse the positive neighbourhood test for moving entities, keeping pushes, per-entity updates and current bounds on Java. Prune disjoint boxes before allocation for three fixed-shape block logic classes. Still run loaded probes, entity and block filters and custom shapes. Finer item grids remain open. |
| 58–59 | Partial | Skip repeated eviction scans after a complete valid sweep until arrival, removal, forced centre, distance or player centre changes. Tick, intake and decoration still run. Clone copying remains on the original path. |

## Startup and storage

| Rows | State | Implementation or next check |
|---|---|---|
| 60, 63–65 | Partial | Reuse a private local ZIP filesystem only within the current recursive atlas enumeration. Each call still resolves resources and walks the original directory. Close on return or failure. Never reuse a previous pack, result array or miss. Persistent caching and selective language reload remain open. |
| 61–62 | Adapted | Build a model lookup by block ID and identity on successful registration. Clear it before dispatcher reload. Fall back to the live map for an unknown key. Reusable cube templates live with the compiled model and expire on atlas UV changes or dispatcher reload. The air path checks the current dispatch every time. Clear all block property tables once instead of repeating the complete fill for each block slot. Java already owns the registry and needs no exporter. |
| 66–67 | Partial | Read portal IDs directly inside ordinary chunks after the original requests. Preserve existence checks, colours and both search passes. Keep the most recent region soft reference under Java’s cache lock and invalidate on flush. There is no parallel disk reader. |
| 68–69 | Partial | Keep three save FIFOs, index queued chunk identities, and require the save lock to be free before accepting an empty queue on close. Compression can consume immutable pages. No cross-slot coalescing, region-read redirection or early session release. |
| 70 | Partial | Batch small NBT writes, reuse one completed deflater per thread and promptly close region inputs. Remap repeated biome IDs within each v2 or v3 section. Keep the original compression level, byte ordering, NBT and region framing. |
| 71–74 | Partial | Read or initialise both complete region header tables in bulk. Use the original incremental path on short reads of pre-existing truncated headers. Track free sectors in a bit set and use big-endian word writes without reordering locations and payloads. Skip the progress counting pass only in a local world with ordinary chunks and no progress callback. Keep the original eligibility pass, ordering and seven-save limit. Optional compression overlaps one 32 KiB page with the next page’s serialization. The save thread joins before publication. It stays off after slower close trials. Grouped writes, dirty-only tracking and background close are still open. |
| 75 | Excluded | Never clamp catch-up ticks or change the simulation clock. |

The separate server study, speculative GPU generation and distant terrain are outside this client implementation. No upstream renderer code or game assets are distributed.

## Remaining dependencies

- Generic model rendering uses shared lighting scratch, mutable vector fields, the current dispatch tables and live world sources. Only an inspected cube subset with no colour callbacks or custom logic can enter the isolated worker. Fluids, tiles and other models keep the live renderer.
- The stock terrain generator reseeds mutable RNGs and runs decoration against live chunks. Lookahead shares only read-only Perlin sources within a single generator. Whole-chunk preparation still needs independent random state, stable publication order and a decorated-world trace.
- The save worker holds a shared lock through serialization. Moving writes out of the lock requires owning the serialized bytes and coordinating reads against pending writes by save, dimension and position. Region lookup, session locking, error propagation, disk-full handling and same-save reopen need tests before enabling asynchronous close.
- The tick index relies on the pinned write sites. Section arrays are public, so it is disabled for external content stacks. The tests cover setBlockId, bulk section data, load and unload. External raw writes would require an additional invalidation API.
- Packed Rust geometry, texture-array wrapping and reversed depth require a different OpenGL pipeline. The existing checks cover Java vertex streams and a deterministic view. They cannot certify a shader replacement, every camera trajectory, custom packs or all mod combinations.
