# Combined client, 21 December 2026

The comparison starts at `440d552`, the working merge of the lifecycle build `7d4663b` and Vulkan build `d1792df`. It measures the subsequent changes only. The [previous Vulkan report](direct-vulkan.md) compared a different base against stock.

## Integration

The first combined launch initialized OpenGL from the lifecycle mipmap uploader and crashed with the OpenGL library intentionally disabled. Both cached menu images and mipmaps now pass through the Vulkan call transformation. The client trace counted two and three sites respectively. The build audit checks the helper targets and backing method signatures. The lifecycle test's two GPU completion calls also need lowering when it observes Vulkan presentation.

## Source review and decisions

* Rust Edition's `bta-render/src/arena.rs` separates resident geometry from reusable frame streams. Its `cull.rs` avoids writing identical culling parameters, and `renderer/mod.rs` checks camera and visibility revisions before reusing occlusion results. Our direct backend already retains packed terrain and invalidates indirect lists on view or mesh changes. Java still receives repeated writes to the same program parameters during a submission.
* [Sodium's UniformBufferManager](https://github.com/CaffeineMC/sodium/blob/aa9d23a023b9d501198eae4eca17d676ad8d8e94/common/src/main/java/net/caffeinemc/mods/sodium/client/render/chunk/UniformBufferManager.java) updates terrain globals once per frame. [VulkanMod's DescriptorSets](https://github.com/xCollateral/VulkanMod/blob/087ef24e58e5522dec5ccb44f279768786bfb6da/src/main/java/net/vulkanmod/vulkan/shader/DescriptorSets.java) tracks offsets, buffer slices and image state. BTA changes some parameters between individual draws. The new cache checks dirty parameter bytes against a private CPU copy and reuses an immutable offset only inside one submission. A new submission always stages fresh bytes. A shader with changed data cannot overwrite an earlier draw.
* [Sodium's staging queue](https://github.com/CaffeineMC/sodium/blob/aa9d23a023b9d501198eae4eca17d676ad8d8e94/common/src/main/java/net/caffeinemc/mods/sodium/client/gpu/arena/staging/MappedStagingBuffer.java) groups transfers into mapped ranges with fenced lifetimes. BTA already uses fenced upload rings. The new draw path groups adjacent changed vertex bindings into one Vulkan call per contiguous range. Gaps and draw order are preserved. Resource lookups use primitive integer keys and build error messages only on misses.
* [Halite's section manager](https://github.com/VinTeRuS/halite/blob/c212dc33808199a88b1cdec68696f313fb0f9063/src/main/java/io/github/vinterus/halite/client/render/chunk/RenderSectionManager.java) schedules visible sections first, keeps workers fed and gathers visible animated sprites. The BTA renderer already bounds snapshot jobs and validates the halo before publication. Skipping invisible animations would also require restoring their correct frame on visibility changes, pack reloads and item draws. No animation work was dropped.
* Rust Edition's `bta-core/src/noise.rs` reuses four interpolated edges while the vertical lattice index is unchanged. The merged Java implementation already did this. The expensive part left was selecting two signed operands at each of eight corners for each new cell. The new Perlin path precomputes selectors for all 128 corner and gradient combinations, and updates signed coordinate values at the corresponding loop level. Each sampling thread has 12 scratch doubles. Legacy single-axis special cases, arithmetic order and octave order stay intact.

## Reproduction

Build both revisions with `python3 build.py vulkan` and use a single `python3 build.py probe` for the paired client runs. Use the [isolated desktop recipe](direct-vulkan.md#reproducing-the-checks) and the same disposable RD8 world for both revisions. Supply the selected JAR as the only mod build in the test output directory for each launch. Both revisions need the B launcher flags to actually select Vulkan.

```sh
trial python3 run.py --order B --rd 8 --renderer vulkan --vk-swap --vk-packets --vk-cull --render-route
trial python3 run.py --order B --rd 8 --renderer vulkan --vk-swap --vk-packets --vk-cull \
    --overworld --steady "$saved" --steady-frames 16384 --moving-replay --long-replay
```

For the isolated kernel use a fresh JVM for each JAR, the same CPU affinity, and the shared benchmark lock. The first iteration is warm-up. Each iteration evaluates 512 density grids at 16 frequencies, with a fixed permutation seed. The checksum catches accidental workload changes. The raw-double comparisons against the pinned client in the Java suite are the correctness test.

```sh
javac -cp "$jar" -d "$scratch" tools/NoiseBench.java
flock /tmp/bta-opt-bench-20261220.lock taskset -c 4 java -cp "$jar:$scratch" NoiseBench
```

## Verification and timing

The [noise runs](integration-noise.csv) gave per-process warm medians of 460.6 and 452.4 ms at the merge, and 128.0 and 95.2 ms after the selector change. Pooling the 16 timed samples on each side gave 456.1 and 113.0 ms. The roughly fourfold speedup applies only to the 3D density kernel. Lighting, population, loading, rendering and storage are outside this benchmark.

The pinned-client comparisons cover six scales, six origins, five dimensions and all legacy noise types, including extreme coordinates and wrapped lattice indices. The separate RD4 overworld run with `--order BA --overworld --verify --population` passed all eight comparisons, including generation, parallel sampling, reuse, rivers, boundaries, overlay writes, population and 25 saved chunk payloads.

In one Vulkan RD4 run with `--lifecycle --quit-trial`, all 81 edits survived immediate reopen. From the click the menu took 148 ms and reopening took 297 ms total. None of the 1,541 observed swaps lacked a terrain draw or a complete 3×3 neighborhood. This is one smoke test, not a measured speedup.

### RD8 results

Tests ran on Radeon Renoir with RADV, Java 17 and CPU affinity 0,2,4,6 at 854×480. Each row in the CSV files is a fresh JVM. A is the working merge and B includes the Vulkan optimizations. FPS and frame times below are arithmetic means of the per-launch measurements. The replay driver requires a full drain before the window and again afterward. Raw allocation and upload counters span a wider interval than the timed window.

[Survival replay](integration-travel.csv) used a single saved-world snapshot in ABBA order. Across 16,384 frames per launch, both pairs improved moving FPS and p99. Mean FPS went from 634.0 to 645.2 (+1.8%). Mean p99 went from 7.50 to 7.21 ms (−3.8%). Staged bytes per presentation fell from 31,025 to 26,218 (−15.5%). The ratio of measured main-thread allocation to total presentations fell 21.9%. Draw count per presentation fell 1.7%. Two pairs on one GPU are limited evidence of the size of a real-world improvement.

[Creative flat runs](integration-flat.csv) covered 1,024 stationary and 1,024 moving intervals each. The first ABBA series tested the Vulkan changes before the Perlin and lifecycle probe changes. The BAAB repeat tested the final artifact. The flat scene has different entity and draw counts between launches. Across all eight launches, stationary FPS rose from 837 to 893 (+6.7%) and stationary p99 fell from 3.88 to 3.85 ms. Moving FPS fell from 664 to 627 (−5.6%) and moving p99 rose from 4.47 to 4.87 ms (+8.8%). The first series included a 513 FPS moving run with the candidate. The repeat averaged 649 FPS at the merge and 656 FPS with the final build. All launches are included. These results do not establish a consistent moving improvement. Whole-process fence wait per presentation rose 21% in the flat runs even though staging declined. A useful follow-up is to separate queue waits from shader execution with timestamp queries on a fixed scene before changing buffering or frame latency.

### Visual checks

The final Vulkan and ordinary builds both passed the Java suite and 34 Python tests. The Vulkan run with `--rd 4 --all-effects --packs` completed 1,736 direct presentations with zero stale frames, no pending jobs and zero tracked device bytes after shutdown. The class initialization trace passed with OpenGL loading disabled. Vulkan synchronization validation layers were unavailable for this rerun.

Against the working Vulkan merge, 95 of 98 check records matched. All 48 pan frames matched. Only three weather captures differed in RGB, affecting 142, 155 and 88 of 409,920 pixels respectively in the top 71 rows. This is consistent with previous sky variation. Against stock, 50 of 98 records matched and all failures were image records. All 78 RGB captures differed from stock to some degree, including 16,687 pixels on the last pad view. Only one pixel in that view differed by more than 40 channel levels. The Vulkan build remains opt-in.

Final Vulkan JAR SHA-256 is `0c01dc037dd0d02629c513f5f2d16efef9cf84189bb9828f2f4b93060aa7f67c`. Ordinary JAR SHA-256 is `f2eb549d6c27c4a2862ca3582a7c437ef1c3515c4901309daf69947b59a2bd2b`. The probe was `e382977e75e9035e1ebeb78e5aaef44630c6d78bdf8310a0ab1a0f938775a0ec`.
