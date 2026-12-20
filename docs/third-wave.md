# Atlas, terrain, region and mesh work

These are incremental comparisons between builds. The timings are from fresh Java 17 clients on Arch, pinned to CPUs 0, 2, 4 and 6, render distance 4. Each pair compares separate processes with identical inputs. For the four-pass tests the first pass is a warmup. Each JVM contributes the median of the other three passes. Percentages are medians of paired changes, with the smallest and largest change in brackets. A negative time means faster. No estimate of overall FPS follows from these tests.

## Revisions

| Revision | Production SHA-256 | Scope |
|---|---|---|
| 178d524 | `0eb21f6ce2e4a022d228aa12bcb655b84082b2011ebdc213ed2f6921af284c07` | Previous profile |
| d318198 | `5cd6013dfee9cce1752ac956cb69574af6fd21a92766eba6adebad2e74b49b70` | Atlas cache |
| 5db5182 | `a089f0f2a9a86b547c994550e5711015a77460ce30fac4bfa4df95e0e4a30b32` | Prepared terrain and first-wake lighting guard |
| 2fdd2aa | `74125b21ad6a6ebf2d5ea8a6c74480ddc3b8855bc0bd3b29861efd92389928cd` | Optional read-ahead |
| 8e29f28 | `674b844f4209cb9932519bd47f3e60ad0a0f7f8c22f615a52b678fce72fb601b` | Region array scratch |
| c789429 | `e937388bd6fdb5416dab85e203c30cb466be2aafccaeb70151f2845d26c7b80b` | Guarded floor RNG and optional grouped close |

## Atlas

The cache keeps the complete PNG input and the corresponding ARGB pixels for private atlas reads. Resources still resolve through the live pack stack. A runtime change, invalid checksum, missing image or different source bytes cannot produce a hit. Unrecognised readers, large inputs and unsupported mod stacks use the normal decoder. A successful refresh publishes the next file by atomic replacement. No cache file is part of the mod.

Two stock comparisons matched all 29 checks on cold and warm launches. The initial pass decoded 1,563 distinct inputs and served 1,762 repeated reads in memory. A warm pass used 1,563 disk hits and 1,762 memory hits. The file occupied about 5 MiB. The 36-check pack trial replaced a PNG without changing its timestamp, switched directory and ZIP precedence, removed packs and restored the original atlas. It includes hidden RGB under transparent pixels.

| Input | Title time | Reload time | Reload allocation |
|---|---|---|---|
| [Cold](atlas-cold.csv) | −3.55% [−9.18, −0.43] | −19.54% [−22.80, −18.63] | −22.56% |
| [Warm](atlas-warm.csv) | −9.90% [−13.22, −0.74] | −23.06% [−25.13, −17.93] | −22.59% |

A is 178d524 and B is d318198. The timing driver was `18f9c299c27bc2b9967b548f6bb5ad6c616a946c2bfa5e88f2e8b223627238da`. The first warm reload was mixed at +8.40% [−31.54, +12.83]. Reload still restitches textures and runs the animation, colour, font and UI callbacks.

## Generation

The owner populates climate first. One available worker can compute the density and interpolate independent base block arrays while Java assigns section biomes. The owner joins before surfaces, caves, ice and decoration. The test compares section counts, null sections and block IDs before transfer. Signed floor draws were compared with 8,388,608 calls to Java Random. The 96-chunk [trial](terrain.csv) against d318198 recorded −3.80% [−9.20, −2.92] with first pass −0.40% [−0.48, +1.12]. The [earlier approach](terrain-first.csv) used Java Random and gave −2.5% after warmup but +9.35% on the first pass. The final timing driver was `a56322feb227e810040f2043dde24f2c9b9af783b96a10326a590c3fb469dc2a`.

The 64-chunk reference test and 5×5 population sequence agreed with stock for the 256-high world at seed 12345 and 128-high world at seed −39153. The latter test records all 25 chunks after each of nine population calls, then checks settled lighting and the next world RNG draw.

Two concurrency failures affected earlier checks.

- The stock generation thread still advertises itself as sleeping while entering its first load. A lighting comparison failed even though Java caught the error and the final terrain digest matched. The light cursor now checks a separate parked flag revoked before queue admission. The fixture holds a generation request before its first lookup and checks that the cursor is unavailable. Caught assertions invalidate a run.
- A later audit found a mismatch between prepared and Java terrain. A direct test using one stock terrain generator from two threads reproduced different bedrock in 16 of 16 results in one stock process. Both priority and queued generation can reseed the same Random. The Java audit and fallback now share a monitor around that generator. The worker has its own random state. The new 32-chunk test compares paired calls on one generator with serial generation from the same positions, then compares their digest across clients. This is a comparison against the deterministic serial reference. Matching a particular race outcome is impossible.

## Region files

[Read-ahead](region-ahead.csv) compares 5db5182 with 2fdd2aa using `-Dbtaopt.readAhead=true`. The driver `6c260d9c38ed82f9595406207cf82fa805d55fa94b2eb2244c09a7d0118e590d` replayed 192 saved chunks four times per launch. It waited for the worker and compared every result, including original compressed bytes before accepting a forecast. The median was −3.65% [−9.58, +77.86]. Read-ahead stays off. The default build passed a disposable Prism launch, then the recorder verified stock to mod and mod to stock reopens.

[Array scratch](nbt-saves.csv) compares 2fdd2aa with 8e29f28. The driver `80b62b3202e85fe21a95d98c6c053b07892bccebe13bc1e0885e6eb1fa1ef1b9` wrote 96 generated chunks across four region files, changed unload time and population flags, drained each pass, flushed the cache, hashed every byte except the wall-clock timestamp table and reopened every chunk. All groups wrote 794,624 bytes. The synchronous writer allocated 14.23 MB before and 6.31 MB after, a paired −55.68%. Elapsed time was mixed at +2.21% [−25.04, +4.91]. The asynchronous path also matched stock sector bytes and loaded chunks in a separate pair. Reused byte storage belongs only to the private region stream. Each loaded tag owns its array. Compression level, NBT field ordering and callbacks remain Java's.

## Closing a world

The [grouped drain](grouped-saves.csv) compares 8e29f28 with c789429 using `-Dbtaopt.batch=true`. Both used driver `c62e7fbd9a854038c7270bf7ce9a2ba3f57c993e5a66864beceb4efd8fb705fa`. It queued the same 96 generated chunks under the existing lock, released the lock and waited for the actual save thread. The mod entered the same wait used by changeWorld. It grouped 95 chunks on the first pass and 96 on each later pass in all three processes. Files, reopened data and level size accounting matched. Four passes per process included three overwrites of the same slots. The median completion time changed by −41.71% [−42.99, −18.25]. Allocation on the save thread rose by 3.21%. This counter excludes compression workers.

The [same-process close test](grouped-close.csv) exercised three real transitions, one settled and two with 48 remote generation requests. All 18 edits survived reopening and every transition returned with the generation worker stopped and its queues empty. Grouping applied to 6/2/0, 32/10/0 and 27/0/0 chunks per cycle across the three modded launches. For each process we summed the three close durations and separately summed the three reopen durations. The paired medians were −13.62% [−23.89, +30.74] and −8.89% [−20.52, +5.60]. Grouping stays optional because whole-session results varied and the disk failure coverage is incomplete.

Only the final wait of an ordinary local session can group up to three consecutive chunks in one region with no tile or entity callbacks. The worker that already owns the save queues executes each Java serializer. Two workers can compress sealed pages. Each fits 288 KiB and larger inputs stream synchronously. The original owner publishes and accounts for each slot in order before releasing either lock. Tests cover failed compression, oversize, byte equality and delayed publication. RegionFile can still swallow I/O errors. This does not provide crash recovery, asynchronous session release or durable writes after a power failure.

## Compact terrain faces

The Java mesh worker can transfer an opaque cube face in eight bytes. One word stores a section-relative origin, palette index, face number, all four light bytes and all four exact shade codes. Adjacent matching flat faces along X can share one record. This reduces CPU scratch and transfer size only. The owner still emits six 28-byte vertices per face, including repeated corners and unmodified atlas coordinates. Unrepresentable faces, tiles, fluids and unsupported surroundings use the normal renderer. The existing stale-data checks precede publication.

The probe alternated the two worker formats within one JVM, including the real upload and GL completion. Each group rebuilt 192 sections and submitted 53,351,424 bytes. Three JVMs ran six pairs apiece. The first pair per JVM was warmup. The probe requires all 192 mode choices and records synchronous fallbacks in the timings. A preliminary check incorrectly required a free worker every time, which rejected a run with 190 worker completions.

- [Individual writes](compact-faces.csv) gave +2.40% [−13.30, +21.20] over the 15 measured pairs, using `6e1df62fc4721e86ef606b8b2e01de2d534eab1e8ef32277134f9c9377bfa90a`.
- [Native word writes](compact-words.csv) gave −7.00% [−20.37, −1.22], using `b1cf95c40429a305f0b35ba2d21d31a503249a90cb5ab30b4e3216d2ef983fdc`. Each pair improved. The three per-process medians were −7.54%, −4.66% and −7.00%. Both tests used driver `fc20210f4f98668a76d9310577bc926ddbc9c7f80f384c43ca7b5274cf8e6f0c`.
- The default-enabled build `08c252cae8a0726b9a35227f72135b2ad2490eaf8b5c2258c4a8cfb07e4679ad` passed the 36-check pack trial and the short-world generation, concurrency and population comparisons. The word writer also passed 29 checks with fixed JVM identity hashing. Unit tests cover raw heap and direct-buffer bytes at an unaligned offset, both ambient settings, mixed light and full runs of 16 faces. Disable packing with `-Dbtaopt.packed=false`.

## Reproduction

Build and archive the A artifact outside the output directory under its original filename, then build B and its driver. Set `old` to the corresponding saved A artifact for each comparison. Use a captured disposable default-pack run for `warm` and a disposable populated overworld from this harness with at least 192 saved chunks for `regions`.

```sh
python3 build.py
python3 build.py probe
taskset -c 0,2,4,6 python3 run.py --rd 4 --order AB --verify --packs > build/packs.log
python3 report.py --exact build/packs.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BA --overworld --verify --population > build/pop.log
python3 report.py --exact build/pop.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order AB --overworld --verify --population --short-world --seed -39153 > build/short.log
python3 report.py --exact build/short.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BAABBA --baseline "$old" --atlas-trial --atlas-source "$warm" > build/warm.log
python3 report.py --atlases build/warm.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BAABBA --baseline "$old" --overworld --terrain-trial > build/gen.log
python3 report.py --terrain build/gen.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BAABBA --baseline "$old" --overworld --region-trial "$regions" --read-ahead > build/read.log
python3 report.py --regions build/read.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order ABBAAB --baseline "$old" --overworld --save-trial sync > build/write.log
python3 report.py --saves build/write.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BAABBA --baseline "$old" --overworld --save-trial async --batch > build/group.log
python3 report.py --saves build/group.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order ABBAAB --baseline "$old" --close-trial --batch > build/close.log
python3 report.py --closes build/close.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order B --packed-trial > build/faces.log
python3 report.py --meshes build/faces.log
```
