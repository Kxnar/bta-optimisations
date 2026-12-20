# Local client lifecycle

The comparison build is `ee777bb`. The tests use BTA 8.0.1, Fabric 0.18.4-bta.11 and the existing OpenJDK 17 tiered compiler. All runs use disposable directories. Nothing here changes an installed profile.

## Ownership and order

- The Rust asset version in `bta-assets/src/paths.rs` identifies a prepared representation. The Java mod already has registry objects and an atlas cache. Two additional caches store the raw bytes of long preloaded effects and 1024 × 512 menu images. The input digest includes the source bytes, runtime and format. Audio includes both codec limits. Each entry has a version, bounded length, checksum and exact end check. A miss decodes normally. The limit is eight PCM slots of 12 MiB and 32 image slots of 2 MiB each, plus headers. The files stay local. Pack selection, random draws, sound initialization and cleanup, stream decoding, mixer buffers and GL uploads still belong to BTA.
- Rust `sim.rs` ensures the spawn and restored player columns. Java uses the current forced area, player visibility and finding-spawn flag to decide which of 289 requests actually load. The ordinary threaded provider admits a forced 5 × 5 area even before it has a player. Removing outer probes can change a dimension transition. Reordering the inner ones can change decoration. All progress callbacks, loads, lighting and the post-load tick remain in order.
- For saved entry, the next Z sector can be read and inflated ahead during `prepareLevel`. The speculative scope is local to that world and thread and closes even on exceptions. Compressed bytes must still match the live sector. The normal loader owns NBT, entity activation and publication. No missing sector becomes a cached miss. The existing generation worker, resident index, six-result drain, cancellation and optional live forecasts cover the roles of Rust `streaming.rs` and `world/residency.rs`. The Rust 1.5 ms limit and nearest-first reordering would change Java's initial tick and population sequence. Repeated local world queries now reuse up to 1,024 private coordinate keys. They still call the same provider on every hit and miss.
- In Rust `0b7245b`, pause input is consumed before world work. In BTA the actual button handler already enters `changeWorld(null)` before the next world draw. Java still performs the pause checkpoint, player and level metadata, eligibility, FIFO admission, serialization, unload callbacks and generation join. Clean local menu exits can detach sealed NBT. Two workers compress the bytes. One FIFO publishes through the pinned region writer and applies size deltas. At most 64 frames plus the producer are outstanding. Raw pages larger than 256 KiB drain older jobs and finish synchronously. Transitions through a portal and active-world shutdown retain the ordinary save path.
- Rust `live/session.rs` joins a closing session on conflicting access. Its `storage.rs` retains pending data and counts in-flight work. BTA shares one region cache across worlds, so the Java barrier covers every pending publication, including aliases and writes already removed from a queue. It joins before a new session lock, read, cache flush through the save format, rename, deletion, world open, portal or process shutdown. Interrupts do not abandon the wait. The writer rechecks the storage token and requires successful completion of the timestamp write. BTA otherwise catches IOExceptions inside region publication. Failure is logged and latched. Conflicting operations fail until restart. This is not a journal or a power-loss guarantee.
- Routine open, change, provider unload and exit no longer request redundant full collections on the local path. Java retains emergency recovery, the user's heap sizes, JIT policy and GC selection.

## Measurements

The lifecycle observer starts the world action after a rendered title swap. Title uses JVM uptime. Entry starts at the driver action before creating the configuration or calling `startWorld`. It includes the first swap with terrain submission, an alive player, no covering screen and all nine surrounding columns resident. Near coverage additionally requires a completed build at the actual 3 × 3 section origins one block below player Y and an empty light queue. Each observed missing column neighbourhood, incomplete section neighbourhood and frame without a terrain draw has a separate count. These checks cannot certify pixel coverage. The camera and pack comparisons use full framebuffer and vertex oracles separately.

Settle includes 180 consecutive clear frames, worker sleep, empty queues and save idleness. Travel includes four moves, every stop and the last settle. Steady replay includes a 4,096-frame interval and a second settle. The frame p99 in a steady replay describes that interval. The ordinary stream p99 excludes the first 120 and final 180 frames. The pause trial edits 81 chunks, opens the real pause screen, clicks the button after a swap, observes the menu swap and immediately reopens. Timestamp completion is measured separately from handler return. The reopened time includes the marker checks. Whole process time includes teardown. These are local hidden-window GL swaps with null audio output, not physical display or speaker measurements. Cold means an empty application cache. Warm means identical seeded application caches in new JVMs. No OS caches were cleared.

## Reproduction

Use a unique output directory and the immutable baseline JAR with the ordinary filename. The launcher checks fixture ownership and refuses linked save paths. All timed runs use the shared machine lock.

```sh
export BTA_BUILD_DIR="$PWD/build/lifecycle"
python3 build.py
python3 build.py probe
baseline="$BTA_BUILD_DIR/ee777bb/bta-optimisations-0.1.0.jar"
client() {
    flock /tmp/bta-opt-bench-20261220.lock taskset -c 0,2,4,6 python3 run.py --rd 4 "$@"
}
client --order A --lifecycle --overworld >"$BTA_BUILD_DIR/stock.log"
client --order B --lifecycle --quit-trial >"$BTA_BUILD_DIR/seed.log"
saved=$(head -1 "$BTA_BUILD_DIR/stock.log")
cache=$(head -1 "$BTA_BUILD_DIR/seed.log")
client --order ABBA --baseline "$baseline" --lifecycle --atlas-source "$cache" --quit-trial >"$BTA_BUILD_DIR/quit.log"
client --order BAAB --baseline "$baseline" --lifecycle --overworld --native-spawn >"$BTA_BUILD_DIR/create.log"
client --order ABBA --baseline "$baseline" --lifecycle --atlas-source "$cache" --overworld --steady "$saved" >"$BTA_BUILD_DIR/replay.log"
client --order ABBA --baseline "$baseline" --lifecycle --atlas-source "$cache" --overworld --travel >"$BTA_BUILD_DIR/travel.log"
python3 report.py --quits "$BTA_BUILD_DIR/quit.log"
for name in create replay travel; do python3 report.py "$BTA_BUILD_DIR/$name.log"; done
client --order B --lifecycle --quit-trial --write-fault
client --order B --lifecycle --quit-trial --exit-at-menu
client --order BA --dimensions
client --order AB --lifecycle --atlas-source "$cache" --verify --angles --packs >"$BTA_BUILD_DIR/visual.log"
client --order BA --overworld --verify --population >"$BTA_BUILD_DIR/terrain.log"
python3 report.py --exact "$BTA_BUILD_DIR/visual.log"
python3 report.py --exact "$BTA_BUILD_DIR/terrain.log"
```

For separate diagnostics set `JAVA_TOOL_OPTIONS` for one launch only. Use absolute output paths for JFR, compiler XML and GC logging. The phase reader reports sampled allocation weights in KiB, compiler elapsed time in ms and GC pause time in µs. Compilation runs concurrently with the application. Durations can overlap and do not measure stall attribution.

```sh
d=$BTA_BUILD_DIR
JAVA_TOOL_OPTIONS="-XX:StartFlightRecording=filename=$d/game.jfr,settings=profile,dumponexit=true -XX:+UnlockDiagnosticVMOptions -XX:+LogCompilation -XX:LogFile=$d/compiler.xml -XX:CompileCommand=PrintInlining,net.minecraft.core.world.chunk.provider.ChunkProviderThreaded::provideChunk -XX:CompileCommand=PrintInlining,dev.kxnar.bta.PcmPages::* -Xlog:gc:file=$d/game.gc:uptime" client --order B --lifecycle --overworld >"$d/diagnostic.log"
java tools/PhaseProfile.java "$d/game.jfr" "$(head -1 "$d/diagnostic.log")/game.log"
```
