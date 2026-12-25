# Client checks and incremental results

The installed build at revision 92f8a53 was checked with driver 677f773. SHA-256 identifies each artifact below. Each measurement changes one group against the preceding revision. All timing groups use three pairs of fresh clients, in alternating AB or BA order, on CPUs 0, 2, 4 and 6. The isolated tasks use render distance 4. Each client runs four repetitions and contributes the median of the last three. The warmup is kept in the linked CSVs. Percent changes use the median of the within-pair ratios. Negative means less time or allocation.

| Work per repetition | A | B | Paired change | Range |
|---|---|---|---|---|
| [65,536 item queries](drop-grid.csv) | 9ef6173 | 6ded72b | −83.53% | −84.92 to −82.77% |
| [192 lighting changes through GPU completion](lightwork.csv) | 6ded72b | db5b8bc | −4.92% | −8.05 to −3.97% |
| [6,250,000 biome lookup bytes](biome-slices.csv) | db5b8bc | 10f68f9 | −93.44% | −95.08 to −93.39% |
| [1,048,576 label widths](text-widths.csv) | 10f68f9 | 2f2b4ed | −66.96% | −69.44 to −65.63% |
| [96 asynchronous saves](region-payload.csv) | 2f2b4ed | 580aa8e | −0.80% | −6.45 to +6.53% |
| Save thread allocation in the same test | 2f2b4ed | 580aa8e | −49.56% | −50.20 to −49.55% |
| [65,536 collision sweeps](sweeps.csv) | 580aa8e | 92f8a53 | −9.42% | −11.55 to −6.22% |

These timings apply to the workloads listed above. Item merging, game ticks and complete frame times have different costs. In particular, save elapsed time was inconclusive. The first collision pass took a median 7.54% longer [−14.70, +12.75]. Title time in the biome comparison fell 8.59% [−8.68, −5.09].

## Behaviour and scope

- **Items.** This checkpoint intersects two-block intervals on each axis before testing current Java bounding boxes. The [engine pass](engine.md#dense-queries) later narrowed those intervals to one block. Set bits follow section list order. Moving items remain candidates during nested callbacks. Section edits and unload detach the grid. Mixed queries test all non-items including moving boats and carts. The timed scene holds 512 items and moves one on every eighth query. The correctness scene uses 321 items, section reinsertions, NBT reloads, zero-width queries, vehicle bounds and 28 ticks of real movement, clumping, pickup and expiry. Stock and mod both ended with 94 active drops and 373 sticks in inventory. Hidden writes to public entity lists or bounding boxes by other mods would need invalidation. This path is disabled on external content stacks.
- **Lighting.** Only an exact hit in the parked provider can combine a neighbour's loaded, sky or emission and saved-light reads. Every scheduled update still enters the original engine. The timing test changes sky and block light across both sides of section boundaries, runs the engine to completion, rebuilds all dirty meshes, calls glFinish and verifies the light bytes. Each repetition used 32 rebuild calls. The separate transient trace matched Java over 1,386 steps.
- **Biomes and spawns.** The default table has three different temperature/humidity slices among 2,500 combinations of altitude and variety. A slice key names the complete ordered set of active ranges. Compute exact half-open samples using double division, then copy rows into the original lookup. Discard the plan after construction. Gaps, oversized rule sets and unsupported IDs keep the previous path. Tests also cover 64 overlapping rules, the high mask bit, sign and range endpoints. Spawn attempts resolve the live corner ID against the indexed registry. Missing biome data goes through Java's lazy generation. Spawn weights and checks remain live. The veto fixture compared 3,784 decisions and the subsequent RNG state.
- **Fonts.** Build all 65,535 glyph positions in reverse order to retain the first occurrence, then run the original blacklist. Store up to 256 short immutable text widths per renderer. A font initialization invalidates them. The benchmark cycles recurring labels with changing counters. The fixture covers Unicode fallback, formatting, mutable builders, custom callbacks, hash collisions and replacement glyph sizes. The same label measured 40 and 72 pixels with the two fixture files, then returned to its initial width on removal.
- **Storage.** Retain private light nibble arrays until NBT serialization consumes the owning compound. The original public serializer still produces independent arrays. Write an ordinary compressed chunk payload of at most 32,763 bytes with its five framing bytes in one call. Preserve the original seek and location and timestamp ordering. Tests cover every possible pair of packed light bytes, reallocation, overwrite, negative region coordinates, region bytes excluding timestamps, file size deltas and reopened chunks. Writer allocation fell from 6.31 to 3.18 MB per repetition. No claim of power-loss durability.
- **Collision.** Keep the complete Java sweep, including the extra border and every loaded, block, entity and metadata filter. Use direct storage only when the current chunk would be returned immediately. Check 4,096 sweeps against stock with connected fences, slabs, a filter subclass, vehicles, unloaded and height boundaries. Compare box order, all six endpoints and callback order. An independent 20,000-case shape test also runs.

## Integrated verification

The production JAR has 68 configured mixins and 136 class pins. Some hooks depend on the mod set, CPU count or explicitly enabled diagnostics. Probe 677f773 requires 180 consecutive clear samples, including a parked generation thread, no prepared or undecorated work and an empty save queue under the writer lock. It rejects worker failures reported by Java even when the game reaches shutdown. Earlier incremental timings used the original 180-sample drain and each test's own completion barriers.

The clean profile passed 39 stock comparisons with generated directory and ZIP resource packs, including ordered GPU readbacks, seam lighting and the final RGB frame. The default and short overworlds each passed 64 generated chunks, 32 shared-generator checks and an ordered 25-chunk population trace. Timing recorder 0.2.0 verified fresh and reopened saves in both directions. All three same-process closes preserved the sentinel block. No old generation thread, pending requests or prepared chunks survived those closes. A disposable Prism launch activated BTA Fabric 0.18.4-bta.11, the dirty index and both queue hooks. It loaded 121 chunks, confirmed idle and shut down after 1,545 frames. All worlds in these tests were disposable. The null audio driver does not verify physical device onset.

## Binary identities

| Revision | Production SHA-256 | Timing driver SHA-256 |
|---|---|---|
| 9ef6173 | `08c252cae8a0726b9a35227f72135b2ad2490eaf8b5c2258c4a8cfb07e4679ad` | `fc20210f4f98668a76d9310577bc926ddbc9c7f80f384c43ca7b5274cf8e6f0c` |
| 6ded72b | `c0599a838c960d51ce131c0bb80db12470e6a4f976317e3a07baa9242cecf49b` | `72591dc62fddfbe86a1603225f78614806dbc77bbdcb38dab4e2cad6f1b392bb` |
| db5b8bc | `abb0c0f1474b4f6bc44f0e6a29632098ca88e0143c4c0b86ccbd392ede65750e` | `708e26583c57145581fca27a6e3cff38dda252035d9f1e2aeea20fa436932150` |
| 10f68f9 | `7230b470b637ac5718feb24244b3f67946a20817dae0315db44d2580b2971e11` | `8367cac843a71a449185796318f928542c27e6bbee040184939d9835c1bde1cc` |
| 2f2b4ed | `65b09622e70b0e7b2c7c1e5b827737561c04bab66fa644ba45d7c6970478362f` | `f471b92085a640503b72d2579309deee477d8a51827c443677b24a642cdfb0ac` |
| 580aa8e | `aa5bfde2f47aef4cadf4c32bcd8fa8782c27e678415315421c53d2a0223b53f0` | same as 2f2b4ed |
| 92f8a53 | `35b60f57057171a0693304cacfe0dc68fa897cb3423cf0f533d3a6a4115ff9d5` | `f666ec31df7171afa40c2549c2c1eb377e0eb5f9435497e90208510e90cfac9c` |
| 677f773 | same as 92f8a53 | `0778da105a8ac38bd8f0c00d1d30afbaaf857b1b21cf34576996503705b01985` |

## Running the checks

Build the mod and probe as described in [verification](verification.md). Each A/B pair uses one probe JAR. Save A to a separate directory under the original filename, rebuild B, and point `old` at A. All commands below run from the project root. Do not use an existing player world as a fixture.

```sh
taskset -c 0,2,4,6 python3 run.py --rd 4 --verify --order AB --packs > build/packs.log
python3 report.py --exact build/packs.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --verify --overworld --population --order BA > build/world.log
python3 report.py --exact build/world.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --verify --overworld --population --short-world --seed -39153 --order AB > build/low.log
python3 report.py --exact build/low.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BAABBA --baseline "$old" --drop-trial > build/drops.log
python3 report.py --drops build/drops.log
```

For the other isolated comparisons substitute these options in the last two commands, using the corresponding A and B builds.

| Test | run.py | report.py | Order |
|---|---|---|---|
| Neighbour lighting | `--light-trial` | `--light-work` | ABBAAB |
| Biome tables | `--biome-trial` | `--biomes` | BAABBA |
| Text widths | `--font-trial` | `--fonts` | ABBAAB |
| Region output | `--overworld --save-trial async` | `--saves` | ABBAAB |
| Sweeps | `--sweep-trial` | `--sweeps` | BAABBA |

## GPU command reuse and camera checks

With `-Dbtaopt.indirect=true`, an unchanged terrain list can reuse ordered GL draw commands on GL 4.3 or ARB_multi_draw_indirect. Require at least four draws and a repeat before promoting a list. Bound the resident buffers to 24 with at most 8,192 commands each. Retain all Java visibility and order decisions. Audit mode reads back count, instance count, first vertex and base instance. A world change or window shutdown releases the buffers.

This mode stays **off**. Against 92f8a53 the [three saved-world pairs](indirect-replay.csv) at distance 8 gave a median paired FPS change of −10.44% [−10.52, +37.30] and a p99 frame time change of +10.81% [−19.38, +23.84]. Each run includes 4,096 intervals after initial drain. The order was BAABBA.

In the stock comparison the first indirect build passed 32 checks, with 2,972 indirect draws, 38 uploads and four buffers released. Driver 732b04b adds an eight-view test using real framebuffer reads. It turns 45 degrees per step and edits the wall halfway through. Each view receives twenty renders for the rotating visibility test. With indirect draws enabled, all 40 checks passed, including every RGBA byte in the eight views. The second test exercised 3,255 indirect draws, 58 uploads and four releases. These are settled views. The test does not compare every intermediate frame as the camera moves.

## Save and Quit

The probe opens the pause screen, waits for the rendered menu to swap, then clicks its real Save and Quit button. Timing continues through the first rendered main menu swap and GPU completion. The hidden XWayland window cannot measure physical monitor presentation. The return from the handler and the title boundary both require an idle writer. Every client immediately reopens the same world and checks all 81 edited chunks.

| A → B | Order | Paired click to title | Paired reopen |
|---|---|---|---|
| [9ef6173 → b3e460c, defaults](quit-transition.csv) | BAABBA | +15.51% [−5.20, +17.75] | +16.71% [−4.97, +29.17] |
| [92f8a53 → b3e460c, grouped at wait](quit-batch.csv) | ABBAAB | +2.22% [−5.80, +7.44] | −5.81% [−11.19, −2.76] |
| [b3e460c → single-region admission prototype](quit-admit.csv) | BAABBA | −2.09% [−3.01, +0.89] | −4.82% [−5.75, +1.15] |
| [b3e460c → 184ed55, multi-region admission](quit-across.csv) | ABBAAB | −2.55% [−17.07, −0.32] | −17.88% [−24.39, −11.35] |

All 24 clients passed the writer and edit checks. The original grouping at the final wait caught **zero** writes during all three actual button clicks. The writer had already drained them. The optional admission path tries to hold the idle queue lock only through the final local enqueue pass. It releases the lock before waiting. Eligibility, callbacks, serialization order, disk publication order and region cache limits remain with the existing writer. Only deflate workers receive private bytes. Single-region groups covered 30, 44 and 54 of 112 chunks. Multi-region groups covered 87/112, 95/112 and 102/116. Pause opening through title changed by −2.39% [−13.85, +2.98] in the last comparison. A separate asynchronous trial matched stock across four batches of 96 chunks, including raw region bytes except the real-time header, file sizes and reopened content.

Both grouping and admission remain off by default. Three pairs give limited evidence for latency, especially with synchronous disk writes on a shared device. Use `-Dbtaopt.batch=true -Dbtaopt.admit=true` to test both. Neither flag releases session ownership early.

| Revision | Production SHA-256 | Driver SHA-256 |
|---|---|---|
| b3e460c | `b7a68587e34cb3013bed20eb0daff9e3e142f64cc16286faad5fb24c3518d4e2` | same as 677f773 |
| 4edf3af | same as b3e460c | `2066572db42400d6be099fbc754f5b9e2cd3aac712b2dff6d50305a2f0326b8f` |
| Single-region trial | `4b6af026e8f37457b2e99638fe567696d73b4757720ce860e3c1fc3600e70e26` | same as 4edf3af |
| 184ed55 | `158cd811593a00ab91dcd50e624a418c1be887d40502c61f2acd1cf424ad4991` | same as 4edf3af |
| 732b04b | same as 184ed55 | `a8cf4be5b2d9255fb7afc6b0faaeeba6e070dc7567984d6f9dea1bef0e0fe4bd` |

```sh
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BA --angles --indirect > build/angles.log
python3 report.py --exact build/angles.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order ABBAAB --quit-trial --admit --baseline "$old" > build/quit.log
python3 report.py --quits build/quit.log
```

## Default client compared with stock

Revision 732b04b, production binary 184ed55, no optional modes. A is stock with Fabric and the separate probe. B adds the mod. These tests ran on the same Ryzen 7 5700U under XWayland with four logical CPUs, uncapped frames, Java 17, render distance 8, overworld seed 12345 and no preloaded mod atlas cache. Each of the twenty launches ended at 361 loaded chunks with a parked generation worker, no pending requests, lighting, decorations or dirty sections and an empty queue under the save lock. Numbers are per-build medians and the median and range of five within-pair changes. The ratio of medians can differ from the median of ratios.

| Workload | Stock | Mod | Paired change | Range |
|---|---:|---:|---:|---:|
| Fresh JVM to title | 12.98 s | 6.19 s | −53.81% | −55.43 to −51.73% |
| Fresh world after opening to sustained drain | 23.73 s | 21.76 s | −8.99% | −19.03 to +7.69% |
| Streaming p99 frame interval | 16.44 ms | 14.49 ms | −11.83% | −21.68 to +6.41% |
| Main thread allocated after world open | 4,092 MB | 2,348 MB | −42.61% | −52.46 to −20.15% |
| Whole fresh process including shutdown | 39.69 s | 30.51 s | −23.38% | −28.95 to −13.57% |
| Saved scene FPS | 519.16 | 568.39 | +11.80% | −0.04 to +57.28% |
| Saved scene median frame interval | 1.545 ms | 1.415 ms | −6.52% | −30.75 to −0.34% |
| Saved scene p99 frame interval | 9.30 ms | 8.08 ms | −9.42% | −34.10 to +0.74% |

[Fresh clients](combined-fresh.csv) ran BAABBAABBA. Streaming interval statistics skip the initial 120 samples and end at the beginning of 180 clear samples. [Drain phases](combined-phases.csv) include temporary quiet periods. Main thread allocation measures cumulative bytes, not peak memory. [Saved clients](combined-replay.csv) ran ABBAABBAAB. Each copied the same disposable world with input fingerprint `7e2e9253f391afa0a41d3a0dc31d137aa5e7da1cef24007489698411b3ab7531`. After the first drain each measured 4,096 more intervals, then required another full drain. The game kept ticking, so tick counts and changes to the world vary with elapsed time. The last two stock runs were much slower. All runs are included. This fixed scene does not establish performance on other GPUs, multiplayer or sustained travel.

```sh
taskset -c 0,2,4,6 python3 run.py --rd 8 --overworld --order BAABBAABBA > build/fresh.log
python3 report.py build/fresh.log
python3 report.py --phases build/fresh.log
saved=$(grep '^/' build/fresh.log | sed -n '2p')
taskset -c 0,2,4,6 python3 run.py --rd 8 --overworld --order ABBAABBAAB --steady "$saved" > build/replay.log
python3 report.py build/replay.log
```

## Repeated shader, light and section work

- Revision 008b19f adds opt-in reuse of built-in shader uniforms with `-Dbtaopt.uniforms=true`. Preserve all argument computations and recheck each float bit, including signed zero. Invalidate the whole table on unlink. Pack shaders, post-processing programs and shader subclasses retain live setters. The stock comparison with `--angles --packs --uniforms` passed 47 checks. The first 512 sampled skips included 169 matrices. Explicit shader reloads with a pack and after removing it each checked 64 sequences of GPU alpha, colour and matrix reads.
- Revision 8f8d2db uses one interior section during the read-only part of a light relaxation. The centre and six neighbours must all fit in that section. The fallback remains active at boundaries and during generation. In the controlled audit 10,000 neighbour samples matched the stock accessor, along with the block and sky decisions. All 40 stock comparisons with eight angles passed. In [three ABBAAB lighting pairs](stencil.csv) against 008b19f, median paired time changed by −2.46% [−3.81, +10.88]. This was inconclusive.
- The local section experiment reuses one detached probe position for a stock provider and an empty snapshot for an empty renderable tile list. A sign is added, checked across three rebuilds and removed. Both tested versions passed the 40 stock comparisons and sign checks. In [the first test](cache-pairs.csv), indexed positions and empty sets reduced allocation 70.18% and **increased** elapsed time 14.21% [+1.66, +15.53]. The [single cursor](cache-cursor.csv) reduced allocation 68.47% and increased elapsed time 5.73% [+5.69, +19.86]. Each pass rebuilt 32,768 empty sections with alternating priority and a GPU completion barrier, against 8f8d2db. The first version was discarded. The second is off by default and can be checked with `--cursor` or `-Dbtaopt.cursor=true`.

| Trial | Production SHA-256 | Driver SHA-256 |
|---|---|---|
| 008b19f | `8e6739b4c2739da95c88a3f394aceda9bf9bb4900a156ec4e0cc1bc3dee33d3e` | `00f869fdbdf1e09dfa66a57e3839a5a9b405e52765dcf3ed501fe65c6c72dc22` |
| 8f8d2db | `e7368d025d0c5d706b3e08ab11570476cf25b5895e3c46780c5e25918b3c746b` | same as 008b19f |
| Indexed positions | `4449025f978d4bae45cef6deeb114f57c7f7ac3e39127264f4779f30db603f46` | `9bf55af08b2ab2ac4b791bd1856b41d27018e6072a195b5dd471bc74afda5dad` |
| Local cursor before gating | `6037e433a2b34eb2f1e5813b870a31e3ae2198dd2643c56faae804b7aefc32f3` | same as indexed positions |

## Liquids, packets and storage

Each row below uses three pairs of fresh clients at render distance 4, four passes per client and the warm median. The first four compare against c132cdc. The last compares against c39486c. All measurements use Java 17 and CPUs 0, 2, 4 and 6.

| Work per pass | Build | Order | Median paired change | Range |
|---|---|---|---:|---:|
| [8,192 full section packet round trips](surfaces-packets.csv) | 4111d87 | BAABBA | −81.57% | −83.41 to −79.78% |
| [28 portal searches](surfaces-portals.csv) | 4111d87 | BAABBA | −6.60% | −16.48 to +3.60% |
| [384 fluid rebuilds, reuse only](surfaces-fluids.csv) | 4111d87 | ABBAAB | +8.40% | −33.81 to +14.63% |
| [384 fluid rebuilds, weighted corners](plane-fluids.csv) | c39486c | BAABBA | −23.49% | −32.75 to −19.91% |
| [131,072 pending and region probes](pending-pairs.csv) | f1d7137 | ABBAAB | −79.57% | −80.05 to −79.22% |

- Full section packets use a big-endian short view over the caller's byte array. Absent fields retain existing data when decoding. Validate all lengths before changing a section. Partial updates, short input, packet aliasing and unusual field layouts fall back to Java. The stock comparison covers 256 full and partial cases. A separate test covers all 64 combinations of allocated block, metadata and light fields at four start offsets and replays truncated inputs. Warm main-thread allocation dropped 98.49%, from 135.4 to 2.04 MB. No network transport or server was timed.
- The portal bound rejects only unfiltered scans after an earlier winner, following Java's priority load and location check. Distance is to the continuous interval of possible column centres on each axis. The 12,000-case bound test checks all 256 column centres. Seven real searches cover an equal-distance tie, a colour miss, stacked destinations, negative coordinates and Nether and Drift portals. All final position, velocity and rotation bits matched. The timing result was mixed.
- Fluid checks compare ordered vertex buffer bytes for 24 still and flowing water, lava and acid scenes. Include level patches, sixteen metadata values, random light, an ice edge, a vertical seam and mixed depths. The first version reused the four height samples used to find bounds and the repeated vertex light samples. That was slower in two pairs. The second also combines exact counts and eighths in an unobstructed patch. A maximum of 44 contributions fits in a byte. Keep Java's final division, slope, UVs, emission and draw order. In both versions all 2,502,192 bytes agreed on the 24 readbacks at the end of each timed pass. Each pass includes GPU completion. Nether-specific bubble overlays were not exercised.
- The pending index is local to one unmodified FIFO and the paired world identity. It rechecks positive coordinates, scans misses in original order and drops all hints at enqueue or dequeue. A live recent region uses the same soft reference as the Java cache. The trial holds the real lock with 128 pending objects and a loaded region. Half the queries hit the queue. An extra object for the first coordinate must win on disk. A temporary position change, another world identity, reads before publication, flush, and 129 completed writes were checked. This isolates lookup cost under a large backlog.

### Moving between views

[Three BAABBA pairs](travel.csv) compare f1d7137 with stock using fresh overworlds. The client moves three chunks per leg, first west, then south, east and north. All five stops require a live player in the expected chunk, the right 11×11 resident square, a parked generator and 180 consecutive clear frames. All 30 stops passed. The four legs together took 8.42 s for stock and 7.07 s for the mod at the median. Paired time fell 18.20% [16.02 to 18.93%]. Including initial streaming, p99 frame time fell 22.43% [14.51 to 29.68%]. The first leg alone was slower in one pair. Each move is an instantaneous reposition within loaded terrain. This does not simulate continuous player input or maximum-speed flight.

| Revision | Production SHA-256 | Probe SHA-256 |
|---|---|---|
| c132cdc | `5f010b03f371a2d163a9db809e560ab61c2f0a445ac1100bf316380b847c0057` | `9bf55af08b2ab2ac4b791bd1856b41d27018e6072a195b5dd471bc74afda5dad` |
| 4111d87 | `bb2f1b97ac60677f928bb7368d3d01e9d5a7a4829028bda0d73d81b9da12d92e` | `353a81268f17d7c458b59f549f1454cd6334d5715ea7e373152d5bd7ee42129e` |
| c39486c | `9928d9b64ef4b782dc0c0be41661fd8e01d2ca3bbbe47a71cd2502ae37031a00` | same as 4111d87 |
| f1d7137 | `56ee878fde52cec3f7a92e1406aee3106373e5bdd842a056760378e207fbd028` | `cf119ceba2e9ccbd7e3ecb2db510d511b9e1251338669469b0e073ef18400f27` |

```sh
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BA --angles --packs > build/exact.log
python3 report.py --exact build/exact.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BAABBA --overworld --travel > build/travel.log
python3 report.py build/travel.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BAABBA --fluid-trial --baseline "$old" > build/fluids.log
python3 report.py --fluids build/fluids.log
```

Use the same pattern with `--packet-trial` and `--packets`, `--pending-trial` and `--pending`, or `--portal-trial` and `--portals` for the other isolated tasks.

## Scheduled updates and languages

Production bb8fe50 (`fd1b30c03cad050c664fb1c91a45bc3909d157ba7e25fc5daa0a7976d7ffe3dd`) keeps Java's original two scheduled-tick sets. Entry construction still advances the tie counter, including on duplicates. A plain membership insertion also answers the duplicate test. Java reads the earliest deadline before removal and decides whether it can run. Removing that exact tree head preserves callback reentry. Complete 2×2 neighbourhoods use a separate positive cache, invalidated on eviction and unload.

Driver `3f4d1c04c87f6f6c37a61692f250e08fb309f9287627425728734645e0f94484` checked the callback trace for 4,096 positions. It covered immediate updates, duplicates with different delays, unloaded positions, a second block at the same position, future deadlines, the 1,000-entry boundary, forced drain and a callback scheduling itself. The [32,768-position timing trial](deadlines.csv) against f1d7137 used BAABBA. Each client ran four times and retained the last three for its median. Median paired time changed by −11.75% [−36.84, +28.72%]. The sign varied across runs. Use `--deadline-trial` and `--deadlines` for that test.

The combined `--angles --packs` run passed 52 stock comparisons. The language component selected a directory, its changed translation and a ZIP, returning to English each time. Texture generation did not advance. A miss across 13 generated archives left 13 file descriptors open in stock and zero with the mod when measured immediately afterwards through Linux procfs. A matched Language object already closes its ZIP. The new scope closes skipped archives on advance, return and exception. It retains no translation snapshot.

The initial scheduler mixin failed to bind to the intended overload. Explicit descriptors corrected the launch. An immediate-tick fixture also initially targeted a block moved by the clone test. The fixture now requires an empty cell above that structure. Neither failed run was included in the timing data.

## Client matrix and mixer

Probe `8431eb83ae878dd9af14766e27f4d2d4f4a242f9175e7712d3d1f0302848e796` adds actual Paulscode and OpenAL Soft checks on bb8fe50. The first probe attempted to remove a stream after draining the command queue. The decoder had not finished initialising and its worker failed. That run was rejected. The replacement waits for stream completion under the library's stream list lock and requires the worker to remain alive. No audio settings on the user's system are changed.

Four short OGG effects were preloaded twice. Playback retained the same decoded SoundBuffer and OpenAL handle for each file. The mixer check hashes decoded PCM, pitch and source volume. A separate streaming source played a short OGG to completion without entering the resident maps. Stock and mod matched with the null output device. This does not test physical speaker latency or full-length music transitions.

The clean profile passed 53 stock comparisons, including the pack and camera sequences. A separate pair with HalpLibe, Mod Menu and LegacyUI passed 37 comparisons with ordered meshes. Both standard and short overworld tests checked 64 generated chunks, concurrent generation and a 25-chunk population sequence. The timing recorder confirmed save reopen in both directions, and the in-process close test passed three cycles with the same-save marker. There is no dedicated server or live multiplayer measurement in these results.

Enabling indirect draws, per-program uniforms and the section cursor together also passed all 53 checks. These options are independent of the default performance numbers.

## Sustained uniform comparison

The experimental built-in uniform cache stayed **off**. The [six saved overworld runs](uniform-sustained.csv) used 0477978 on both sides, with `--uniforms` only in B. All used the earlier 361-chunk input, order BAABBA, distance 8 and `--steady-frames 16384`. Paired FPS changed by −0.97% [−2.77, +7.33%] and p99 frame time by +0.99% [−10.33, +3.46%]. These data do not establish a frame-time improvement. See the [separate mesh upload comparison](gpu-upload.md) for exact build hashes.

The bb8fe50 profile passed an isolated launch through Prism with the a8c2c04 driver. Fabric loaded the renderer, generation request list and save FIFO. The fixture reached 121 loaded chunks, 180 quiet frames and shutdown at frame 1,520. The dedicated instance contained only the production JAR after the test.

## Mixed terrain and inventory rendering

The general terrain path can reject a fully surrounded block after BTA has selected its model and render pass. This requires six live adjacent IDs equal to the current block and a model with a cull direction for every face. The block must cull itself or have stock opaque behaviour. Other blocks keep the full path. Model lighting reads a single section for a normal surface, leaving the original neighbour rule for interior lighting. The snapshot worker also accepts an opaque neighbour with a non-cube model in its border if only the opacity and light answers matter. The centre still requires supported geometry. Grass in the border checks this distinction.

The mixed build passed 57 comparisons with default settings and again with compressed uploads enabled. Audits checked 10,000 metadata samples, 10,000 light lookups and the original renderer on at least 1,000 buried cubes. Twelve dense patterns include light, changing metadata, ice, glass, water and both AO settings. The container check compares all four colour channels on three frames of the actual inventory UI. It changes stack counts, removes a slab, adds basalt and restores the original slots. The first and last images were identical and the middle image differed. A separate HalpLibe, Mod Menu and LegacyUI pair passed 38 checks. Both heights passed generation, generator concurrency and population checks. The recorder verified both directions of cross-build save and reopen.

The [mixed section trial](mixed-sections.csv) compared against 0477978 in ABBAAB order with the optional uploader off. Each of four passes rebuilt 192 sections including GPU completion and twelve VBO comparisons. Paired warm median time changed by −16.32% [−19.63 to −6.19%]. Run with `--mixed-trial` and report with `--mixed`. The production SHA-256 is `2ba2e316e4c43dff06187f3f621ed88e097473932629d1c3563698ccb4ae46f9`. The probe is `09b37f58638ab1b62672fd04861aff4af0e92026a2334b44892b196c39b0a079`.

## Path queries and moving frames

The path finder can reuse its last chunk reference for reads within the same fixed ChunkCache. The finder still resolves each block from live storage, evaluates metadata and behaviour and runs the original heap, costs and tie breaks. The verification pass checked at least 10,000 cell reads against the public lookup and compared complete node sequences for 128 searches. Cases include a creeper and a dropped item, changed door states, a trapdoor, slabs, liquids, constrained searches and negative coordinates.

The [five pairs](paths.csv) used `--path-trial` against a33fed3 in BAABBAABBA order and `report.py --paths`. Every process ran 1,024 searches per pass. All output digests matched. Warm median pass time fell by 6.11% paired, with four faster pairs and a range of −11.45 to +4.07%. First-pass time rose by 6.23% paired, including JIT compilation. The client SHA-256 was `31ae9b3cbb79c9cbba9af52fb9f178ff9af20eebc19ebc9434a6b973cecaa26f` and the driver was `06e58f0dc44965ebb30de3d89db25f3ca5a2fbc2b4bfe3290f8bf96b752cfdde`.

The 68 checks with `--angles --packs` include all 20 consecutive rendered frames after each of eight abrupt turns, and 48 frames of simultaneous camera rotation and translation. An initial mismatch affected one pixel in moving frame 18. Stock alone produced both pixel values. Advancing each of the 65 animations separately identified the magenta drift portal tile. The driver now advances the live tile to a wrap, then advances it once per moving frame and hashes all of its layers as well as the entire RGBA framebuffer. Both sequences matched. No pixels are masked. The camera test uses controlled time, a deterministic test scene and ordered mesh generation. It does not establish universal equivalence for arbitrary worlds or texture packs.

## Unlit terrain reuse

The `--terrain-cache` experiment shares the density field and base terrain before surfaces and caves. Each generator owns an eight-entry ring. A match requires the same generator, world type, section layout, block IDs, ocean height, coordinates, temperatures and humidities. Nonfinite climate values bypass the cache. One producer can serve two simultaneous requests. A full or busy worker keeps Java's direct fallback. Results detach individual 4,096-cell sections before mutation or publication. The shared arrays never enter a public chunk. Surfacing, cave carving, lighting and population still run for each new chunk.

Both standard overworld heights passed 64 exact generation cases, 32 concurrent jobs, 73 repeated and eviction cases and an ordered 25-chunk population trace. In the repeated test each pair requests the same position. The driver overwrites every nonempty block array and both climate arrays in one result before checking its sibling and regenerating the coordinate. The final request revisits the first position after ring eviction.

The 12 runs used the same production SHA-256 `2fa3db4bc62e60737ccaf14bffca348e96edeb939e91be1a9a77ab7431f1e1e8` and driver `d49a6b1acbf8b0ce2874c02b4ea85a24acbcb18726c21cac83b0248ef8bca58a`, enabling reuse only on B. Each process ran four passes of 96 full chunks with `--overworld --terrain-trial` at distance 4. All digests matched within each workload. With [eight recurring coordinates](pages-warm.csv) in BAABBA order and `--repeat-terrain`, median warm pass time changed by −53.09% paired [−53.74 to −47.80%]. With [96 distinct coordinates](pages-cold.csv) in ABBAAB order the paired change was +0.43% [−0.09 to +1.65%]. Java already decorates resident neighbours. Repeated generation is uncommon and this option stays off.

## Decoration order and light queue candidates

With `--overworld --verify --population`, a test-only sparse overlay captures block and metadata writes on the owner thread. It checks every subsequent section read of a changed cell against the most recent write, validates final storage and hashes all writes in order. A production client never uses this overlay. Live decorators can produce side effects between any two writes. Saved neighbours, entities, lighting, callbacks and world RNG stay under Java ownership. Fast column reads bypass some public getters, so read counts differ. Both clients checked the reads that did reach those getters.

Using `--terrain-cache --light-bounds`, the extended overworld matched stock for 64,206 writes, including 388 overwrites across 130 sections. The short overworld at seed −39153 matched all 38,838 writes, including 1,190 overwrites across 85 sections. All five generation, parallel, repeated, ordered-write and population digests matched at each height. The lighting check sends all rejected boxes to the original expansion method in audit mode. Each world exceeded 10,000 checked rejections. The 12-entry search, merge arithmetic, newest-first traversal, 64-step checkpoints and three-millisecond budget stay in Java.

The [light workload](light-bounds.csv) used `--light-trial --light-bounds` and `report.py --light-work`. Both variants used `096be0187f5195ab6f5e8922d7398ecd068d182fcdf36780df1b7ff03d91de9d` with driver `2f8da8dca2ff2ef34a8bc1193147c8382427af98db9d0a5b2c9ce2adfc38ca69`. Only B used the early rejection. All 24 passes matched the lighting digest and rebuild count. Warm time for 192 light edits with GPU completion changed by +2.69% paired [−13.28 to +5.68%] in ABBAAB order. Two of three pairs were slower. The extra bound check remains off.

## Animated texture layers

The CPU transfer path is limited to a stock DynamicTextureCustom and a stock icon with exactly sized frame and destination arrays on every layer. A whole frame uses a contiguous copy. A blend scans bytes in order and calls BTA's own float blend for each byte. The original boundary cases, clocks, random draws, mip generation and texture bindings stay in the game. Invalid layouts and subclasses use the stock implementation.

The verifier compared all layer bytes at 64 steps for each of 49 actual sheets, including 0, 1, the smallest positive float, the representable value immediately below 1 and intermediate fractions. It restores the original buffers without moving the animation clocks. The independent camera sequence advances a real texture via the normal manager and compares the resulting motion. There were 69 matching checks with `--angles --packs`.

The [six animation trials](frames.csv) used `--frame-trial` against 81a373b with order BAABBA and `report.py --frames`. Each pass invoked 512 transfers per sheet and hashed the last two results of each 64-step interval. All 24 passes matched. The median paired change in warm time was −51.45% [−52.26 to −47.10%]. The first pass had more variation [−46.66 to +46.79%]. This measures CPU frame transfers, excluding uploads and GPU drawing. Production SHA-256 was `bcca4495bb9dcffee40c21a15ebecc4b10c0769c5bc2294c72a8974c25dbb991` with driver `83fbd4095f9fb9d1375057d28b229e839defb9acdac815b0938fd5175a11929f`.
