# Compressed terrain uploads

Experimental, disabled by default. Use `-Dbtaopt.gpuUpload=true` with the existing CPU cube mesher and an OpenGL 4.3 context. The client keeps Java terrain generation, geometry selection, textures, shading, buffer allocation, draw order and the original depth pipeline.

The CPU mesh worker sends one 64-bit face record per distinct face or horizontal run. The upload packet adds one destination index per record and a table of six faces for each supported cube. Each template has four exact UV pairs, unit-corner bits and packed normals. A compute invocation writes its own range of the existing VBO. It emits the same six 28-byte vertices per quad, including both duplicate corners. Position math uses exact small integers. UVs, normals, colours and lights are written as bits.

Only private CPU meshes of at least 32 KiB are considered. A packet must fit 512 KiB and be smaller than the original vertex data. The output range is limited to 2 MiB. The existing CPU path handles other geometry, unsupported contexts, failed shader compilation, occupied storage bindings and reentrant builds. The first three successful dispatches per context receive full CPU comparisons. An initial mismatch disables the path and uploads CPU bytes. Audit mode checks every dispatch. Memory barriers cover vertex fetch, copies and subsequent shader writes. The program and temporary buffer are released before context destruction.

## Evidence

- The real 4.3-capable driver matched all 45 stock checks with `--angles --gpu-upload`. All 36 dispatched outputs, totalling 28,891,464 bytes, matched CPU data byte for byte. Their packet inputs totalled 2,099,076 bytes. Four deliberately occupied shader storage bindings preserved the caller's buffer and used CPU transfer. Both the first-person view and the ordered mesh tests still passed.
- With Mesa limited to OpenGL 4.1 in both disposable clients the same 45 checks passed. The feature was requested and all transfers took the CPU path. No program or storage buffer was allocated.
- In the [controlled rebuild test](gpu-expansion.csv) each window rebuilds 192 solid or perforated sections with identical ordered output sizes of 53,351,424 bytes. A expands on the CPU. B can use the GPU. Each of three clients discards the first AB pair and times five alternating pairs, with GPU completion at both ends. The median paired change was −21.27% [−47.39, −7.52%]. Across the three launches the 3,444 dispatched meshes sent 68,087,292 bytes for 956,645,088 bytes of VBO content. Other transfers still used CPU vertices.
- In [six fresh overworlds](gpu-world.csv) at render distance 8 the same JAR ran with the flag off and on in ABBAAB order. The three B clients made 258, 270 and 262 dispatches. Median paired streaming p99 fell 8.40% [7.63 to 11.22%] and main thread allocation fell 19.10% [12.40 to 25.08%]. The short final quiet interval gained 11.56% FPS [1.52 to 15.23%]. Time to sustained drain changed by +1.23% [−4.74, +7.27%] and process time by −0.18% [−3.46, +5.14%]. This single integrated GPU does not establish a consistent overall win.

Production SHA-256 was `6d07ff5bb743275a76d0a6249934f8e8125eb7ffb82b2fbf8d20bb5ce4de1770`. The initial audit and rebuild driver was `9bf9549f93d85b4e1d60707be0bbda48ec49dcd4094bda0829d32551b8683ef8`. The 4.1 and overworld driver was `da6fdf9db8c6f96f6bfd5a42aac40ca8d3923e37a39d5dbb742f3d1ac25ae5c4`. See [client checks](client-checks.md) for CPU affinity and drain criteria.

```sh
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BA --angles --gpu-upload > build/gpu.log
python3 report.py --exact build/gpu.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order BA --angles --gl41 > build/fallback.log
python3 report.py --exact build/fallback.log
taskset -c 0,2,4,6 python3 run.py --rd 4 --order B --transfer-trial > build/transfer.log
python3 report.py --meshes build/transfer.log
mkdir -p build/reference
cp build/libs/bta-optimisations-0.2.0.jar build/reference/
taskset -c 0,2,4,6 python3 run.py --rd 8 --overworld --order ABBAAB --gpu-upload --baseline build/reference/bta-optimisations-0.2.0.jar > build/world-upload.log
python3 report.py build/world-upload.log
```
