# Local client lifecycle

See [the subsequent startup and interaction trials](instant.md) for the current cache layout, preview spawn and prefetch changes.

The comparison build is `ee777bb`. The tests use BTA 8.0.1, Fabric 0.18.4-bta.11 and the existing OpenJDK 17 tiered compiler. All runs use disposable directories. Nothing here changes an installed profile.

## Ownership and order

- The Rust asset version in `bta-assets/src/paths.rs` identifies a prepared representation. The Java mod already has registry objects and an atlas cache. Two additional caches store the raw bytes of long preloaded effects and 1024 × 512 menu images. The input digest includes the source bytes, runtime and format. Audio includes both codec limits. Each entry has a version, bounded length, checksum and exact end check. A miss decodes normally. The limit is eight PCM slots of 12 MiB and 32 image slots of 2 MiB each, plus headers. The files stay local. Pack selection, random draws, sound initialization and cleanup, stream decoding, mixer buffers and GL uploads still belong to BTA.
- Rust `sim.rs` ensures the spawn and restored player columns. Java uses the current forced area, player visibility and finding-spawn flag to decide which of 289 requests actually load. The ordinary threaded provider admits a forced 5 × 5 area even before it has a player. Removing outer probes can change a dimension transition. Reordering the inner ones can change decoration. All progress callbacks, loads, lighting and the post-load tick remain in order.
- For saved entry, the next Z sector can be read and inflated ahead during `prepareLevel`. The speculative scope is local to that world and thread and closes even on exceptions. Compressed bytes must still match the live sector. The normal loader owns NBT, entity activation and publication. No missing sector becomes a cached miss. The existing generation worker, resident index, six-result drain, cancellation and optional live forecasts cover the roles of Rust `streaming.rs` and `world/residency.rs`. The Rust 1.5 ms limit and nearest-first reordering would change Java's initial tick and population sequence. Repeated local world queries now reuse up to 1,024 private coordinate keys. They still call the same provider on every hit and miss.
- In Rust `0b7245b`, pause input is consumed before world work. In BTA the actual button handler already enters `changeWorld(null)` before the next world draw. Java still performs the pause checkpoint, player and level metadata, eligibility, FIFO admission, serialization, unload callbacks and generation join. Clean local menu exits can detach sealed NBT. Two workers compress the bytes. One FIFO publishes through the pinned region writer and applies size deltas. At most 64 frames plus the producer are outstanding. Raw pages larger than 256 KiB drain older jobs and finish synchronously. Transitions through a portal and active-world shutdown retain the ordinary save path.
- Rust `live/session.rs` joins a closing session on conflicting access. Its `storage.rs` retains pending data and counts in-flight work. BTA shares one region cache across worlds, so the Java barrier covers every pending publication, including aliases and writes already removed from a queue. It joins before a new session lock, read, cache flush through the save format, rename, deletion, world open, portal or process shutdown. Interrupts do not abandon the wait. The writer rechecks the storage token and requires successful completion of the timestamp write. BTA otherwise catches IOExceptions inside region publication. Failure is logged and latched. Conflicting operations fail until restart. This is not a journal or a power-loss guarantee.
- Routine open, change, provider unload and exit no longer request redundant full collections on the local path. Java retains emergency recovery, the user's heap sizes, JIT policy and GC selection.

## Integration review

World queries on the pinned local client reuse immutable column keys on the owner thread. Primitive block and data reads keep the same bounds and call the same provider. Custom chunk or section types use their virtual accessors. The preview world still runs its spawn search, including random draws and the block displayed at the origin. Its block reads now compile separately from live queries. A previous experiment placed scratch coordinates in several thread-local maps and slowed replay. That version was removed.

The two-dimensional and three-dimensional Perlin loops preserve the pinned floor rules and addition order. The surface pass uses a cached biome for each eight-block band on known default or extended overworld data. It writes through the original generator result. Missing biomes, unusual section gaps and shared terrain pages take the previous path. The reader and writer index the first section tag for each Y value.

Default textures can use LWJGL's PNG decoder on bounded, non-interlaced eight-bit RGB or RGBA inputs with checked chunk lengths, types and CRCs. Indexed, grayscale and unsupported images use ImageIO. Resource pack interaction, menu RNG, animation, mipmap generation and uploads stay on the original thread. The default colour map cache keeps at most 64 entries and the menu retains six images in memory. Both return independent output data.

## Measurements

The lifecycle observer starts the world action after a rendered title swap. Title uses JVM uptime. Entry starts at the driver action before creating the configuration or calling `startWorld`. It includes the first swap with terrain submission, an alive player, no covering screen and all nine surrounding columns resident. Near coverage additionally requires a completed build at the actual 3 × 3 section origins one block below player Y and an empty light queue. Each observed missing column neighbourhood, incomplete section neighbourhood and frame without a terrain draw has a separate count. These checks cannot certify pixel coverage. The camera and pack comparisons use full framebuffer and vertex oracles separately.

Settle includes 180 consecutive clear frames, worker sleep, empty queues and save idleness. Travel includes four moves, every stop and the last settle. Steady replay includes a 4,096-frame interval and a second settle. The frame p99 in a steady replay describes that interval. The `q0_ms` and `q3_ms` columns are mean frame times over its first and last quarters. The ordinary stream p99 excludes the first 120 and final 180 frames. The pause trial edits 81 chunks, opens the real pause screen, clicks the button after a swap, observes the menu swap and immediately reopens. Timestamp completion is measured separately from handler return. The reopened time includes the marker checks. Whole process time includes teardown. These are local hidden-window GL swaps with null audio output, not physical display or speaker measurements. Cold means an empty application cache. Warm means identical seeded application caches in new JVMs. No OS caches were cleared.

## 20 December 2026 trials

The starting point is `ee777bb`. The first lifecycle pass `57de820` went through stock checks, JFR and alternating trials before the Neon HIGH review. The integration uses the same CPU mesher and renderer as the starting point. It leaves the installed profile alone.

| Input | SHA-256 |
|---|---|
| BTA client | `389f042bfd5c02f2bb282303a679a2371e6d6d8c80c6d7afec0a9f48c749b982` |
| Starting mod | `d11ff67018000c1d32ca16edcb6728e766a366d3699debd3f63bef50b3f8b943` |
| First lifecycle pass | `2e970ba0fd94fd4b6222be7a8003032e8a8a75a422c9d6257b049f14c77e5325` |
| Integrated mod | `8d2ba25143d1c50751d44bcee9329a187a55db886b5e85e48302b536c7ddcb6b` |
| Lifecycle probe | `19dd689a655ef086c27177a8ab893912490de9092e73ff86e6da358e6b2c027e` |
| Probe with exit timestamps | `73557062ee8cbab6b5f04a2035cbcab906bbdbc4163f92d7fb7a49ef925150c4` |
| Saved stock world | `f10d3e67ea792b08636368d187bf999f77466ce3b0e28eb4587bf8301d4de4ef` |

The original architecture pass used two pairs per workload. Quit to the first title swap improved from 259 to 194 ms. The saved world's first terrain frame slowed by 2.27% and the fresh spawn frame by 4.79%. The four travel legs improved by 1.05% together, while the full session through the last settle slowed by 2%. These figures stayed separate from the later integration runs.

The integrated measurements used OpenJDK 17.0.21.1, four logical CPUs (0, 2, 4 and 6), the default tiered compiler, a 512 MiB initial heap and a 2 GiB maximum. RD4 at 854 × 480, AMD Radeon Graphics with Mesa 26.3.1, no VSync or FPS cap, hidden GLFW swaps, null OpenAL output and independent network namespaces. A is the frozen starting build, B is the integrated mod. Each pair used new JVMs and newly copied inputs. Warm fixtures contained one atlas, two prepared effects and three menu images. The game's randomly chosen backgrounds still vary. First use includes all initialization and any compilation before or during that interval. The seed was 12345. Newly created worlds retained their native spawn. For the live route and the saved replay the fixture placed the player at the same surface coordinate for both builds.

[Measurements](lifecycle-runs.csv) include individual runs in launch order, with the first twelve characters of both artifact hashes. The table shows each build's median. Paired changes use the median of the individual B/A ratios, with the entire observed range. They can have a different sign from the ratio of medians. Three pairs per workload do not establish statistical significance.

| Workload and metric | A | B | Paired change and range |
|---|---:|---:|---:|
| Cold title, ms | 6,037 | 5,824 | −5.43% [−7.32, +1.01] |
| Create to first world frame, ms | 2,091 | 1,901 | −8.98% [−9.97, +12.15] |
| Create to near coverage, ms | 3,037 | 2,977 | −7.16% [−9.41, +9.08] |
| Create through settle, ms | 8,512 | 8,152 | −2.03% [−9.31, +0.00] |
| Fresh streaming p99, ms | 13.88 | 14.04 | −4.04% [−13.97, +1.77] |
| Fresh final 180 frames, FPS | 694 | 540 | −22.14% [−22.21, −19.57] |
| Main thread after entry, allocated MB | 576 | 180 | −65.39% [−70.22, −60.62] |
| Cold start through process exit, s | 15.19 | 14.49 | −2.70% [−8.75, −1.34] |
| After creation, 4,096 frames, FPS | 886 | 935 | +1.39% [−1.86, +11.81] |
| After creation, 4,096 frames, p99 ms | 3.34 | 3.15 | −2.53% [−9.84, −0.15] |
| Warm title in travel runs, ms | 5,622 | 5,156 | −7.97% [−10.97, −4.77] |
| Four travel legs, ms | 6,775 | 6,513 | −11.55% [−12.62, +5.40] |
| Travel streaming p99, ms | 10.87 | 11.00 | −1.41% [−7.60, +22.10] |
| Start through last travel settle, ms | 15,222 | 14,604 | −7.35% [−8.90, +5.73] |
| Warm title in saved runs, ms | 5,560 | 5,278 | −5.14% [−10.44, −5.07] |
| Saved first world frame, ms | 1,071 | 1,031 | +2.00% [−17.72, +4.40] |
| Saved near coverage, ms | 1,299 | 1,241 | −4.04% [−22.56, +4.35] |
| Saved replay through last settle, ms | 10,884 | 10,886 | +0.99% [−3.76, +1.71] |
| Saved replay, FPS | 876 | 888 | +1.31% [−0.30, +1.68] |
| Saved replay p99, ms | 3.56 | 3.46 | −2.89% [−8.49, −2.54] |
| Warm title in quit runs, ms | 6,175 | 6,274 | +0.46% [−13.30, +7.06] |
| Flat first world frame, ms | 1,006 | 1,007 | +0.11% [−12.28, +24.03] |
| Flat settle, ms | 4,709 | 4,803 | +1.99% [−18.48, +9.54] |
| Pause open to menu, ms | 341 | 255 | −25.21% [−42.21, −14.22] |
| Click to handler return, ms | 194 | 94 | −48.72% [−61.04, −44.71] |
| Click to last region timestamp, ms | 122 | 95 | −16.48% [−35.14, −6.94] |
| Click to first menu swap, ms | 283 | 199 | −29.95% [−51.49, −18.11] |
| StartWorld to 81 checked edits, ms | 232 | 133 | −45.59% [−51.54, −25.24] |
| Click through immediate reopen, ms | 512 | 323 | −36.92% [−51.50, −21.49] |
| Click to first menu swap in exit runs, ms | 306 | 168 | −39.38% [−45.72, −33.66] |
| Menu swap through process exit, ms | 384 | 359 | −6.00% [−13.35, −3.64] |
| Click through process exit, ms | 690 | 519 | −18.25% [−27.40, −18.01] |

The first batch's 180-frame regression prompted a second cold batch with an additional 4,096 frames and a final drain. In that batch the initial 180 frames went from 630 to 737 FPS, a +15.12% paired change. Near coverage slowed from 2,599 to 2,851 ms (+9.66%) and the full interval including the extra frames took 4.21% longer. Across all six cold pairs the median paired change was −4.72% for title, −1.42% for first frame and +5.96% for near coverage. The short FPS sample was unstable. First-frame and near-coverage improvements were inconsistent.

The four travel legs moved three chunks west, south, east and north. Each stop verified all 121 resident coordinates in an 11 × 11 square. The first leg had a +53.66% outlier even though the remaining three legs improved in all pairs. Across 69,689 observed world swaps in the 18 integrated launches for the six main workloads, the probe counted zero missing terrain submissions and zero incomplete 3 × 3 neighbourhoods. This covers overlapping views and turns. It cannot establish behaviour under arbitrary teleports or certify every pixel.

In saved replay, one pair entered much sooner and two entered slightly later. Changing a temporary reporting script during the first replay batch prevented the ordinary validation and summary step. The complete batch was rerun from scratch. Only the independently validated rerun is in the table and CSV.

The save handler returned before publication finished on some runs. Every immediate reopen went straight through the normal entry point after the menu swap, without waiting in the probe. A successful timestamp means the pinned region writer returned from its final write. It does not measure durable media flush. Every click reached a menu without another terrain draw. The handler's 94 ms median is still a 199 ms wait for a presented menu. Sub-100 ms interaction and instantaneous world entry remain unmet.

The separate exit runs requested shutdown on the first rendered menu swap. On Linux the probe's `System.nanoTime` and the driver's `monotonic_ns` share the monotonic clock. The driver waited for process exit on a kernel process descriptor to avoid the polling delay of a timed subprocess wait. A separate stock JVM recovered every marker after each of the six exits. That verification process is outside the exit interval. The ordinary whole-process timings use the existing timed wait and can include up to about 50 ms of polling delay.

## HotSpot findings

We used separate launches with JFR, compilation XML, GC logging and method-specific inlining output. The only deliberate HotSpot preparation in the integrated path is feeding the first two large cache inputs to the digest in 256-byte slices. It processes each input once inside the launch interval. No compilation commands, heap changes, recording or forced warming carried into timed runs.

- The first Neon implementation added several thread-local lookups to block reads. Its diagnostic generation run recorded 16 samples in `ThreadLocalMap.getEntryAfterMiss`. The reviewed version uses an owner-local key table, narrow primitive queries, slow virtual fallbacks and separate preview dispatch. Matched diagnostic replays had zero samples at that site. Zero samples cannot exclude short visits.
- Compared with the first lifecycle pass, `World.opt$lookup` decreased from 131 to 83 bytecodes. In the sampled C2 compilations the instruction span of `getChunkFromChunkCoords` decreased from 4,032 to 704 bytes and `isChunkLoaded(int,int)` from 992 to 768. The targeted log showed three refusals to inline the former due to previous compiled size and none in the integrated run. `Cells.blockLocal` was inlined at hot sites. XML spans use the difference between stub and instruction offsets. Not every method received its own C2 compilation.
- In the two matched diagnostic replays, session deoptimizations fell from 180 to 162. Session GC pauses rose from 16.25 to 22.89 ms and sampled allocation weights from 268,251 to 315,256 KiB. Startup allocation weights fell from 1,015,014 to 863,795 KiB. The first quarter of the integrated replay overlapped 740 ms of compiler activity, 10 deoptimizations and an 18.1 ms GC pause. The last quarter saw 541 ms, one deoptimization and no GC pause. Multiple compiler threads can overlap one another and gameplay. These sums cannot be subtracted from wall time.
- In separate native spawn recordings, the starting build requested three full collections during teardown (37.0, 28.0 and 31.3 ms). The integrated build requested none. After title, sampled allocation weights fell from 941,293 to 457,690 KiB, GC pauses from 135.8 to 33.0 ms and deoptimizations from 194 to 154. Recorded compilation time rose from 10.4 to 12.7 seconds. Both final 180-frame intervals still overlapped compilation (456 and 401 ms) and neither contained a GC pause. A single diagnostic pair cannot establish steady speed.
- Fresh generation still recorded six unstable branch deoptimizations in the key lookup. Expensive compilations included the Dragonfly model renderer, mob spawning and dungeon placement. Perlin, chunk provision and the stone selection loop remained prominent CPU samples. The preview spawn search still had substantial allocations before C2 in some runs.
- A separate preview experiment reused mutable coordinates for the duration of the original spawn search. Sampled allocations under the preview fell from 170,809 to 511 KiB in the two flat diagnostic launches. In two unprofiled saved pairs, entry took 5.00% longer and full settle took 6.38% longer [+0.74, +12.01]. The experiment is excluded from production. Its rows use the integrated mod as A.
- Against the first lifecycle pass, two 4,096-frame pairs gave +6.01% paired FPS and +0.89% p99 time. Two 16,384-frame pairs gave −5.34% FPS [−11.23, +0.54] and +3.64% p99 [−1.58, +8.86]. First-quarter mean frame time changed by −0.04% and last-quarter mean by +8.91% [−7.49, +25.31]. The last quarter was still sensitive to process variation.

## Fidelity and storage checks

The build ran 28 Python checks and the Java suite. Production contents are 236 class files and three mod resources. The 180 class pins are checked against the local game. The exit probe changes only the shutdown marker in `fixture/QuitTrial.class`. The 1,065 supported images in the pinned JAR matched ImageIO on 19,346,572 pixels, including all 33 backgrounds. Unsupported or damaged PNGs, subimage offsets, heap and direct buffers, cache corruption, signed coordinates, Perlin edge cases, interrupted waits, queue saturation, oversized pages and latched publication failure have dedicated checks.

There were 131 matching records across four pairs. The LegacyUI pair contributed 43, including the three HUD checks. The clean stock comparison covered 72 flat-world records with pack changes and eight camera angles. They include 11,664 world-coordinate cases, a live display-block sentinel, 18,079,744 bytes of decoded sound, 1,294 item cases and 49 rendered frames. Two generation comparisons passed eight records each. All 50 decompressed chunk NBT payloads matched byte for byte, including the short-world run with 32 shared base hits and four item draws. Both stock and mod preserved a marker through a Nether round trip. Three close and reopen cycles also completed. The stock client opened a mod save and the mod opened a stock save. Both reached the complete footprint and drained. The injected timestamp failure blocked both reopen and deletion and left the save directory present. Fault injection does not exercise an actual full disk or sudden power loss.

## Reproduction

The commands below use Bash on the test host. They require the local agent-gui utility, Sway, Xwayland, xauth, mcookie and glxinfo. The bundled GLFW needs X11. The [isolated display helper](../tools/isolated-gl.sh) starts a private GPU-backed headless Sway and a private Xwayland inside agent-gui, where the host desktop is unavailable. It checks for direct acceleration before running the driver. The launcher checks fixture ownership and refuses linked save paths. All timed runs use the shared machine lock.

Keep a frozen build of `ee777bb` in a directory named by `REFERENCE_DIR`. Use a fresh scratch directory under the disk-backed cache. Run the commands in one shell to retain the fixtures until the reports are produced. The exit trap removes that scratch directory. Save reports separately if needed.

```sh
set -eu
export PRISM="${PRISM:-$HOME/.local/share/PrismLauncher}"
export BTA_BUILD_DIR=$(mktemp -d "$HOME/.cache/bta-lifecycle.XXXXXXXX")
trap 'rm -rf -- "$BTA_BUILD_DIR"' EXIT
baseline="${REFERENCE_DIR:?}/bta-optimisations-0.1.0.jar"
python3 build.py
python3 build.py probe
client() {
    flock /tmp/bta-opt-bench-20261220.lock agent-gui env PRISM="$PRISM" \
        BTA_SOURCE="${BTA_SOURCE:-BTA-Legacy-Reborn}" BTA_BUILD_DIR="$BTA_BUILD_DIR" \
        XDG_CACHE_HOME="$BTA_BUILD_DIR/shader-cache" \
        bash tools/isolated-gl.sh env "${diagnostics[@]}" taskset -c 0,2,4,6 python3 run.py --rd 4 "$@"
}
diagnostics=()
client --order A --lifecycle --overworld >"$BTA_BUILD_DIR/stock.log"
client --order B --lifecycle --quit-trial >"$BTA_BUILD_DIR/seed.log"
saved=$(head -1 "$BTA_BUILD_DIR/stock.log")
cache=$(head -1 "$BTA_BUILD_DIR/seed.log")
client --order ABBAAB --baseline "$baseline" --lifecycle --atlas-source "$cache" --quit-trial >"$BTA_BUILD_DIR/quit.log"
client --order ABBAAB --baseline "$baseline" --lifecycle --overworld --native-spawn >"$BTA_BUILD_DIR/create.log"
client --order BAABBA --baseline "$baseline" --lifecycle --atlas-source "$cache" --overworld --steady "$saved" >"$BTA_BUILD_DIR/replay.log"
client --order BAABBA --baseline "$baseline" --lifecycle --atlas-source "$cache" --overworld --travel >"$BTA_BUILD_DIR/travel.log"
python3 report.py --quits "$BTA_BUILD_DIR/quit.log"
for name in create replay travel; do python3 report.py "$BTA_BUILD_DIR/$name.log"; done
client --order B --lifecycle --quit-trial --write-fault
client --order BAABBA --baseline "$baseline" --lifecycle --quit-trial --exit-at-menu --atlas-source "$cache" >"$BTA_BUILD_DIR/exit.log"
python3 report.py --exits "$BTA_BUILD_DIR/exit.log"
client --order BAABBA --baseline "$baseline" --lifecycle --overworld --native-spawn --after-create >"$BTA_BUILD_DIR/after.log"
python3 report.py "$BTA_BUILD_DIR/after.log"
client --order BA --dimensions
client --order AB --lifecycle --atlas-source "$cache" --verify --angles --packs >"$BTA_BUILD_DIR/visual.log"
client --order BA --overworld --verify --population >"$BTA_BUILD_DIR/terrain.log"
python3 report.py --exact "$BTA_BUILD_DIR/visual.log"
python3 report.py --exact "$BTA_BUILD_DIR/terrain.log"
client --order AB --overworld --verify --population --terrain-cache --short-world --seed -39153 >"$BTA_BUILD_DIR/short.log"
python3 report.py --exact "$BTA_BUILD_DIR/short.log"
client --order AB --overworld --cross >"$BTA_BUILD_DIR/interchange.log"
python3 report.py --cross "$BTA_BUILD_DIR/interchange.log"
client --order B --close-trial >"$BTA_BUILD_DIR/repeat.log"
python3 report.py --closes "$BTA_BUILD_DIR/repeat.log"
client --order BA --legacy --verify --ordered >"$BTA_BUILD_DIR/legacy.log"
python3 report.py --exact "$BTA_BUILD_DIR/legacy.log"
```

For separate diagnostics set `JAVA_TOOL_OPTIONS` for one launch only. Use absolute output paths for JFR, compiler XML and GC logging. The phase reader reports sampled allocation weights in KiB, compiler elapsed time in ms and GC pause time in µs. Compilation runs concurrently with the application. Durations can overlap and do not measure stall attribution.

```sh
d=$BTA_BUILD_DIR
diagnostics=(JAVA_TOOL_OPTIONS="-XX:StartFlightRecording=filename=$d/game.jfr,settings=profile,dumponexit=true -XX:+UnlockDiagnosticVMOptions -XX:+LogCompilation -XX:LogFile=$d/compiler.xml -XX:CompileCommand=PrintInlining,net.minecraft.core.world.World::getBlock* -XX:CompileCommand=PrintInlining,net.minecraft.core.world.World::opt\$lookup -XX:CompileCommand=PrintInlining,dev.kxnar.bta.Cells::* -XX:CompileCommand=PrintInlining,net.minecraft.core.world.SpawnerMobs::performSpawning -Xlog:gc:file=$d/game.gc:uptime")
client --order B --lifecycle --overworld --steady "$saved" --atlas-source "$cache" >"$d/diagnostic.log"
diagnostics=()
game=$(head -1 "$d/diagnostic.log")
java tools/PhaseProfile.java "$d/game.jfr" "$game/game.log" "$game/frames.txt"
```
