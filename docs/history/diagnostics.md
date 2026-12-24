# Fresh-world stalls and component trials

The comparison at `ade41c4` saw lower short-window FPS in four of five fresh worlds. One modded run reached empty queues 127 times before a clear period lasted 180 frames. The original driver recorded counts without callers. Later instrumentation can identify the cause of recurrences, but cannot reconstruct the old call stacks.

## What makes the queue busy again

[Fourteen fresh JVMs](ablations.csv) used the preceding production JAR with SHA-256 `a9bad52c9cea312ba8b858d9259b0fe205b34d350e99c7d7f639d08160d68c01` and the first trace probe `f2fccc231d26728a96eb611801db9f17947ab2d4e6c798ecd611de7468becf05`. All ran seed 12345 at RD 8 under the same four-CPU affinity. The order was stock, full, then five builds with one group disabled, followed by the reverse order. Group names in the CSV identify the omitted code. See `GROUPS` in [the driver](../run.py). The earlier build predates the block cache reset change.

The trace begins at the first clear sample. It records the first renderer invalidation on each subsequent clear-to-busy transition. It stops after at least 4,096 intervals and a final stretch of 180 clear samples. The first 179 intervals and the first 179 *uninterrupted clean* intervals are separate columns. The two quiet windows can select different points in world simulation. Capturing stacks on changes adds work, so these are diagnostic runs.

| First caller observed on return to busy | Transitions |
|---|---:|
| Grass | 1,128 |
| Fire | 141 |
| Flowing fluids | 117 |
| Moss | 44 |
| Falling blocks | 19 |
| Unattributed | 0 |

The unmodified control had 181 and 70 interruptions. The full mod had 100 and 75. Removing simulation changes produced 113 and 257. This is normal repeated terrain invalidation, particularly from grass spread. The test does not imply generation stalls are impossible or every dirty cell shares the first caller. The full build's short quiet-window FPS was 395 versus 401 for the first control and 566 versus 541 for the last. The previous slowdown did not consistently reproduce. Disabling renderer or generation work did not isolate one cause. Removing upload caching raised the two quiet-window samples to 591 and 577. The machine was also running hot, up to 100 °C in ACPI spot checks. Compilation overlapped one startup-group run. The component screen alone cannot support a causal FPS claim.

## Controlled tests

The focused tests used intermediate mod `8545dbfef2e983c4916eee05439b64067397b66a34ab6d9fd6d7968529ae30c7`. Each warms up with AB, then alternates AB, BA, AB, BA, AB. GPU completion is required at the boundaries. All individual observations are retained.

- [Texture uploads](upload-trial.csv) used the same saved overworld in one JVM and 768 live intervals per window. A submitted all transfers, B used the byte comparison. Both ran animation and mip updates. The first call after switching discarded cached content. Paired FPS changed by a median +6.40% with range −4.99% to +55.88%. This did not confirm a sustained penalty from the cache. Live ticks and the number of transfers varied across windows.
- [Mesh work](mesh-trial.csv) used 192 rebuilds per window over eight fixed, supported solid and cavity patterns with varied lighting. A bypassed the new path, B allowed it. Both uploaded 53,351,424 bytes per window. Paired elapsed time fell by a median 85.99%, with reductions from 82.66% to 86.27%. This compares the complete specialised path, including its face rejection and snapshots, with the previous renderer. It cannot isolate the worker thread's contribution or predict gains on unsupported models.
- [Save and reopen](close-trial.csv) used intermediate mod `3d3160ed189bc99ee9dc05ded24f610f3ae9257dc406d1bba3e97bc89f557111`. Three serial close and reopen cycles per build checked a changing sentinel in one disposable flat world per JVM. The mod with pipelined compression took longer to close on all three cycles. This is a single BA screening pair. Pipelined compression remains off by default.

## Reproduction

The latest probe includes every mode. From `036f0e0` onward, the second and third close cycles deliberately add remote terrain requests. Use matching driver revisions when comparing close results. Keep stdout from each command in a separate log, except for the matrix which appends the complete sequence. The same-save commands require a disposable RD 8 overworld created by [run.py](../run.py). No client files, diagnostic mods, worlds or raw traces are included in this repository.

```sh
python3 build.py
python3 build.py probe
(
  for group in stock full render generation simulation uploads startup startup uploads simulation generation render full stock
  do
    case "$group" in
      stock) set -- --order A ;;
      full) set -- --order B ;;
      *) set -- --order B --ablate "$group" ;;
    esac
    taskset -c 0,2,4,6 python3 run.py --rd 8 --overworld --trace "$@" || exit 1
  done
) > build/trace.log
python3 report.py --trace build/trace.log
saved=$(grep '^/' build/trace.log | head -1)
taskset -c 0,2,4,6 python3 run.py --rd 8 --overworld --steady "$saved" --order B --upload-trial > build/uploads.log
python3 report.py --uploads build/uploads.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --mesh --mesh-trial --order B > build/mesh.log
python3 report.py --meshes build/mesh.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --close-trial --pipeline --order BA > build/close.log
python3 report.py --closes build/close.log
```
