# Tests after the initial port

These are client results for Java 17, Mesa on AMD Renoir and BTA Fabric 0.18.4-bta.11. The [first comparison](verification.md) describes the reference JAR, fixture, per-frame counters and test platform. The [component trials](diagnostics.md) explain the fresh-world interruptions. The [port map](port.md) names the mechanisms still on Java's original paths.

## Build identity

| Revision | Production JAR SHA-256 |
|---|---|
| `8bf2a8c`, earlier profile | `a9bad52c9cea312ba8b858d9259b0fe205b34d350e99c7d7f639d08160d68c01` |
| `fe84ad1`, section worker | `55baed71e99f59c442fee75a4787c8a92ae23f8a78d40775c4255ff53572b115` |
| `cf19acf`, model templates | `d8b14421237695e3e5661277f8c9e728bb6843d843aa9cf4e06af4e2d9da72a0` |
| `242e8e2`, optional noise preparation | `01b90b0f418187c839ef18a8de7630e6262ef730ec2c03c7ed7696818eb2dd36` |
| `435cc2c`, bulk reads | `c1041c5fd2e68a71d038ba56350afdfcec304089dbb30f135633f91b9f2830f9` |
| `5022859`, visibility and lighting | `3403eb63b97ee854c5e3f02b22acb5acc950c6e15760c74eb5373e0444adb173` |

The last build in this table has 49 mixins. Across flat and overworld verification, all 43 distinct targets exported transformed classes. The guard checked 90 original class resources. The separate probe SHA-256 was `63fe62e912672314d32e0dbf5637543af81dbed1cabdc5a2bb5ad0ef3c517a7e`. No verification flags are used in timings.

## What was compared

- The section worker copies a padded 18³ neighbourhood and light data from ordinary sections. It reads only this snapshot and immutable compiled geometry. The caller generates the first eight vertical rows and a worker generates the last eight. The caller checks identities, origin, renderer reuse, model generation, AO setting and every copied row before publishing any geometry. A rejected snapshot, unsupported model or busy worker returns to the original rebuild. GL calls run on the caller. Use `-Dbtaopt.mesh=false` to disable.
- The probe compared raw GPU bytes against synchronous Java rebuilds in the same process for 48 patterns with smooth lighting on and off, including unsupported blocks. Fourteen deliberately stale snapshots were rejected. An audited overworld run recorded at least 608 accelerated sections and 39,574 quads. The audit compares every accelerated stream to Java before upload. The test does not cover every block or resource pack.
- Ordinary JVMs can iterate the compiled model's face map in different orders because Java direction objects have identity hashes. This also happened between two controls. Normal cross-process comparison checks the full face multisets for the synthetic patterns. The additional `--ordered` test fixes HotSpot identity hashing only in both test processes and checks unsorted bytes. Its 48-pattern digest was `094a27fc0d6017837a16e1c7b168de0c246081239abbd773aa1e46d453852dd7`. The option is excluded from all benchmarks and normal play.
- The first-person visibility cache uses the actual combined matrix and exact camera coordinates. Renderer reset, rebuild, movement, camera type, culling mode and external access to mutable frustum planes invalidate reuse. The original rotating slot rule still applies. The audit repeats each skipped cull and checked over 10,000 reuses. The final frame digest in the ordered flat test was `3feff7187c1880b34f1107d7c7fe3fd02667982261313ecb3172115ce01e13a2`.
- The light cursor reads a packed value directly only when both loaded and provider lookups would hit the same live last-query key. The audit rechecks each bypass. A separate engine perturbed sky and block light across seams at x = −16 and 16, z = −1. It popped one update at a time, checking six bounds, remaining depth, transient light samples, then the settled 25³ volumes. All 1,386 steps gave digest `e23c4e5dbe686199067747de164826b0149a4b5540faf62e2dd16f32d98cb128` in stock and mod. Normal gameplay retains Java's 64-update time checkpoints.
- The 64-bit tick mask marks four-block bands. The probe compared more than 10,000 skipped cells against live tick flags, along with direct writes, bulk updates and unload. Java still advances every random draw. The new comparisons also cover 16,384 block-property slots, 20,000 collision queries and 3,784 spawning callbacks. The model dispatcher, spawning table and decoration counters are verified against live state. A unit test applies 25,000 arrival and removal operations.
- Twelve asynchronous chunk saves round-tripped with identical sections, lights and heights. A separate lock test holds the writer lock while the queue is empty. Java reports idle in that state, even though it removes the last entry before writing it. The mod reports busy until the lock is free. The `435cc2c` build also reopened the same changing sentinel through three consecutive world changes.
- Bulk decoding borrows one 256 KiB buffer and one 8 KiB input page per reader thread. The largest decoded chunk in the replay was 216,855 bytes. The buffer is unavailable to recursive reads. Oversized, malformed or truncated zlib input rewinds before the first byte is handed to NBT. Tests compared bytes delivered before failure and the exception with Java, including bad trailers. Uncompressed and gzip sectors stay on their original paths.
- The optional density forecast holds at most one pair of numerical fields per generation thread. It shares the existing single worker and has no waiting queue. The queue may have changed by the time the caller asks for the fields. Reuse requires the same generators, coordinates, dimensions and scales. The idle and close barriers join unused work. The `5022859` overworld audit counted at least 49 hits and two discarded requests, with both fields recomputed serially. The 64-chunk stock digest still matched.

## Timing

Changes below use the median of each pair’s percentage change. Group medians are reported separately. Each fresh and replay comparison has three pairs, fixed seed 12345, RD 8 and four logical processors. A is the earlier profile unless specified. Each pair uses the same driver, dependencies and affinity, and both orders occur. The replay copies the same saved input with digest `7e2e9253f391afa0a41d3a0dc31d137aa5e7da1cef24007489698411b3ab7531` for every run. The fresh-world clean FPS interval spans 179 frames. The replay includes 4,096 consecutive intervals with intervening updates, then requires another 180 clear samples. Each result includes startup and shutdown checks. Thermal conditions and scheduling varied. The short interval does not represent a typical play session.

| Fresh build | Drain time | Streaming p99 | Short FPS | Main thread allocation | Process time |
|---|---:|---:|---:|---:|---:|
| [Section worker](worker-comparison.csv) | +2.62% | −7.14% | +7.31% | −18.95% | +1.08% |
| [Templates and spawning](template-comparison.csv) | −2.37% | −14.58% | −1.78% | −8.84% | −1.33% |
| [Visibility and lighting](cursor-fresh.csv) | +0.26% | −5.19% | −2.65% | −32.96% | −1.03% |

The [forecast trial](forecast.csv) compares `242e8e2` with `cf19acf`. Only the newer JAR understands the lookahead flag. Median drain fell 6.45% and p99 fell 6.09%, but main-thread allocation grew in all three pairs, by a median 15.88%. The feature remains off by default. The [earlier replay](replay-current.csv) compares `242e8e2` with lookahead off against the earlier profile. FPS rose by a paired median 0.94% and p99 fell 14.53%.

The [region trial](region-reads.csv) parsed identical compressed input for all 361 saved chunks in one JVM. Each chunk was re-encoded with the pinned NBT writer and compared before timing. After one warm-up pair, five alternating pairs reduced total decode and NBT parse time by a median 26.66%, with reductions of 24.84% to 27.52%. This measures in-memory decode only. No region lookup, disk access, entity creation or GPU work is timed.

## Replay regression and worker lifetime

The [visibility and lighting replay](cursor-replay.csv) was slower than the same earlier profile in all three pairs. Median FPS change was −5.16%, frame median +9.03% and p99 +12.21%. The earlier 0.94% FPS gain cannot be extrapolated to this build. No live profile used this JAR. The next revision walks the existing candidate bitset when the view changes and records just the visible slots still waiting for their rotating check. It also adds draw membership and item lookup changes. This is a combined build comparison. It cannot isolate those changes.

Revision `036f0e0` produced JAR `6cae4ba2c382c1b05a5af946a95e169e2139f66e3c723780116e18374d4cbd6c` and probe `340219521d0066cb977f0428b7da62bcdee268a562e249e2eb5e1f4f4a5fa247`. It matched stock on 27 flat-world checks, including all 647 item keys before and after reload and four metadata values for each. Both registration routes and an escaped map entry were exercised. Access to a writable entry view permanently turns off the secondary index for that dispatcher.

[Three close cycles](worker-close.csv) per JVM compared this revision to stock. After one settled close the probe enqueued 48 remote positions before each of two closes. Stock returned with a live generation thread both times, one prepared chunk and 39 or 38 requests remaining. The mod returned with no live worker and both queues empty on all three cycles. Both builds saved and recovered all three block edits. Close times varied in both directions. The test exercises an orderly close with queued terrain work and does not simulate a power failure.

## Item, clone and world trials

The [item and close revision replay](worker-replay.csv) at `036f0e0` measured +17.56% paired median FPS and −8.09% p99. The first pair lost 3.93% FPS. Two unusually slow controls strongly affected these medians.

The next revision `d6d75dd` produced production JAR `92d6f7d6be5ed1ab69baa26960cc73cf062d26543204a8b793a6a76b8fba2ccb` and driver `40de5076fd3ed22e8633a1ec16bba7b49ccc29e7721b8720044caa6eda499ec7`. It passed 28 comparisons on both default and fixed identity hashing. Clone tests compared 592 destination cells after copies, moves, overlap and filtering. They checked a furnace tag, a mismatched nonempty filter on a regular block, unloaded endpoints and the resulting notification state. Java permits an origin on the boundary of the source box. The test explicitly distinguishes that case from a strictly interior origin. Java still writes all source and destination tile data. In a separate world the 64-chunk digest matched again, with 608 worker meshes and 40,154 quads recorded by the last audit checkpoint. The 0.2.0 timing recorder ran with both directions of same-save cross-loading.

| Workload | Measure | Median paired change | Pair range |
|---|---|---:|---:|
| [Fresh vs stock](gate-stock.csv) | Time to title | −51.22% | −52.92% to −48.73% |
| Fresh vs stock | Queue drain | −11.49% | −15.47% to +0.24% |
| Fresh vs stock | Streaming p99 | −12.98% | −21.38% to +8.95% |
| Fresh vs stock | 179-interval FPS | −11.19% | −12.26% to +12.18% |
| Fresh vs stock | Main thread allocation | −48.69% | −59.84% to −33.44% |
| Fresh vs stock | Whole process | −24.78% | −26.23% to −15.80% |
| [Replay vs earlier profile](gate-replay.csv) | 4,096-interval FPS | +0.27% | −11.39% to +12.47% |
| Replay vs earlier profile | Frame median | −0.66% | −6.55% to +15.41% |
| Replay vs earlier profile | Frame p99 | +5.14% | −1.93% to +18.22% |

The two reference builds differ. The [fresh trace](gate-phases.csv) shows 11 to 49 clear starts before the qualifying quiet interval. The lower short-window FPS recurred in two of three pairs. Startup, allocation and whole-process time improved in all three. The replay does not establish an overall FPS win and p99 regressed in two of three pairs. Neither the timing nor the grouped trials establish a single cause.

## Portal and visibility checks

The production code in `178d524` produced JAR `0eb21f6ce2e4a022d228aa12bcb655b84082b2011ebdc213ed2f6921af284c07` and driver `0fc417c560e81f11a79058b71ccdf01b1de8421affc8007c9e906f45388e7813`. The loader checked 100 original class resources. Flat and overworld audits exported 46 distinct targets for the 52 configured mixins. All 103 JAR entries are mod classes, mod metadata or the class pin list. The Java unit suite and eight Python tests passed at this revision. The subsequent three-way trial adds a ninth Python test.

All 29 flat-world comparisons passed with ordinary and fixed identity hashing, including the seven new portal cases. The overworld 64-chunk generation result still matched. The stock portal algorithm searches both dimensions’ configured height ranges. A first test placed red portal blocks below the Nether's minimum Y of 63 and failed for both builds. The corrected fixture places them across the 79/80 seam. The fixture includes two equidistant columns, two heights, a width of two cells, high block-ID flags, a colour miss, the return trip and a Drift portal. It compares success, position, facing and velocity. The combined portal digest is `2852f733af6315e0fb8319d9315b55e76dd675695c9d436b2068f816339d0ff4`.

- [Portal trials](portal-trial.csv) compare `178d524` with `d6d75dd` in six separate flat JVMs. Both sides retain every loaded check and priority request. Each timed pass searches the seven cases four times. Excluding pass zero, median time per 28 searches fell from 1,420.77 to 61.58 ms. The median paired reduction was 95.10% with range 91.66% to 96.10%. These worlds have many unallocated sections. The result is specific to portal searches.
- [Visibility trials](view-trial.csv) compare the earlier sparse scan against view reuse in one settled RD 8 overworld. Each window covers 4,096 calls with the same camera and 1,434 active slots. The driver verifies all visibility bits and the cull step after every window. The comparison follows one AB warm-up with AB, BA, AB, BA, AB. Median times were 71.40 ms and 0.28 ms per window, saving about 17 microseconds per call at a fixed view. No game ticks or camera motion occur inside the timed loop. This does not predict whole-frame FPS.

## Extended replay and launch

The [longer replay](extended.csv) used three BA, AB, BA pairs against the initial profile. Each measured 16,384 consecutive intervals, including re-dirtied frames, and completed with 361 chunks loaded and another 180 clear samples. FPS changed by a paired median +1.06% with range −12.40% to +6.32%. Median frame time changed by −0.23% with range −5.86% to +21.19%. P99 frame time rose in every pair, by a median 2.68% with range +2.23% to +7.50%. The earlier profile had a group median p99 of 6.958 ms and this build 7.207 ms.

All [three same-process closes](current-close.csv) retained the edited block across reopening and returned with no live generation thread, prepared chunks or queued requests. Fresh and reopened overworld launches at RD 4 with recorder 0.2.0 passed in both directions between stock and this build. A separate offline Prism launch using a disposable instance, the production JAR and the fixture driver reached the title in 6,474 ms, activated the dirty list, generation and save queue hooks, loaded 121 chunks and exited after 1,524 frames. This was a smoke test. It did not exercise audio hardware or a real account session.

## Three-way lighting trial and profile decision

The [lighting trial](lighting-ablation.csv) rotated three JVMs per round, ABC, BCA and CAB. A was the earlier profile, B was `178d524`, C had the same JAR as B with only `Lights$Cursor` disabled. The same 16,384-interval replay, CPU affinity, driver, save and final drain applied throughout. The trial reuses no JVMs or save copies.

| Comparison | FPS | Frame median | Frame p99 |
|---|---:|---:|---:|
| B versus A | +7.05% | −5.61% | +5.25% |
| C versus A | +5.70% | −3.41% | +1.92% |
| C versus B | −1.26% | +2.42% | −2.24% |

Turning the light cursor off changed p99 by −3.16% to +13.23% relative to B. The effect reversed between rounds. There is no consistent evidence that the cursor caused the tail regression.

The [six extended pairs](extended-combined.csv) are the first three pairs above followed by the three corresponding A and B observations from this trial in launch order. This combines two sets with identical binaries and inputs. The C runs are reported separately. Each launch contributes once to the combined result. Across them, FPS and median frame time improved in five pairs, while p99 got worse in five. The median paired changes were +4.55% FPS, −4.08% frame median and +3.97% p99. Group p99 changed from 6.989 ms to 7.204 ms. These tests do not establish an improvement in stutter.

The dedicated Prism profile was updated to the verified `178d524` JAR for the repeated median gains, faster reads, portal scans and the shutdown fix. The previous binary remains available locally for rollback. Both speculative noise lookahead and pipelined compression remain disabled by default. The slower tail and short fresh-world intervals remain open issues.

## Reproducing the additional checks

Use the setup in [verification](verification.md). Keep old mod JARs outside source control and preserve their original filename when building each revision. The `--baseline` option selects the A build. Without it, A has no performance mod. The SHA-256 values above identify the binaries used for each comparison. All outputs, worlds and captures stay in the ignored build directory.

```sh
python3 build.py
python3 build.py probe
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BA --verify --ordered > build/ordered.log
python3 report.py --exact build/ordered.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BA --close-trial > build/worker-close.log
python3 report.py --closes build/worker-close.log
old=build/previous/bta-optimisations-0.1.0.jar
taskset -c 0,2,4,6 python3 run.py --rd 8 --order BAABBA --overworld --baseline "$old" > build/upgrade.log
python3 report.py build/upgrade.log
saved=$(grep '^/' build/upgrade.log | sed -n '2p')
taskset -c 0,2,4,6 python3 readbench.py "$saved"
taskset -c 0,2,4,6 python3 run.py --rd 8 --order ABBAAB --overworld --steady "$saved" --baseline "$old" > build/upgrade-replay.log
python3 report.py build/upgrade-replay.log
taskset -c 0,2,4,6 python3 run.py --rd 8 --overworld --order B --view-trial > build/views.log
python3 report.py --views build/views.log
before_portals=build/before-portals/bta-optimisations-0.1.0.jar
taskset -c 0,2,4,6 python3 run.py --rd 4 --order ABBAAB --portal-trial --baseline "$before_portals" > build/portals.log
python3 report.py --portals build/portals.log
taskset -c 0,2,4,6 python3 run.py --rd 8 --overworld --order BAABBA --steady "$saved" --steady-frames 16384 --baseline "$old" > build/long.log
python3 report.py build/long.log
```

The three-way lighting check uses the same input, same driver and one candidate JAR. A is the original profile, B the current default, and C the same candidate with only the light cursor disabled. Each occupies each run position once. Report both the individual rounds and comparisons within each round.

```sh
(
  for variant in A B C B C A C A B
  do
    case "$variant" in
      A) set -- --order A ;;
      B) set -- --order B ;;
      C) set -- --order B --ablate light ;;
    esac
    taskset -c 0,2,4,6 python3 run.py --rd 8 --overworld --steady "$saved" --steady-frames 16384 --baseline "$old" "$@" || exit 1
  done
) > build/three.log
python3 report.py --lighting-trial build/three.log
```

The example creates a fresh replay input. Use the same folder for both sides and report the fingerprint printed by the reader benchmark. To reproduce the optional density comparison use `--lookahead` with the pre-forecast JAR as baseline. The `--verify` mode enables shadow checks, optional parallel compression and optional lookahead. It is deliberately excluded from the timing series.
