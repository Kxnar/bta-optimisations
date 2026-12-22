# BTA Optimisations

A performance mod for Better than Adventure! 8.0.1. On the test laptop it triples the frame rate with Vulkan and fills the view with chunks more than ten times faster than the original game. It keeps the original distance, detail, tick rate, world generation and save format.

See [the measurements and how it works](docs/performance.md).

## Install

You need Java 17 and BTA Fabric Loader 0.18.4-bta.11, which BTA Prism instances already have.

Put `bta-optimisations-0.1.0.jar` into the instance's `minecraft/mods` folder. That is all. Existing worlds work, and worlds played with the mod open without it.

The mod renders with Vulkan 1.3 where the graphics driver has it, and with OpenGL everywhere else. The jar includes the Vulkan shader compiler for Linux x64 and Windows x64. Windows testing is pending. Chunks appear as fast with both, but the higher frame rate needs Vulkan.

## Other mods

At startup it looks at which game classes the other mods change. If one of them touches world generation, chunk storage, meshes or rendering, only the matching part turns itself off, and the log names the mod. It runs fully with HalpLibe, Legacy UI and Mod Menu. Any other version of the game than 8.0.1 turns off every patch that does not match.

You can also choose by hand in `config/btaoptimisations.properties`. See [Settings](docs/options.md), which also explains how to find the cause of a problem.

## Build on Arch Linux

Install Python 3 and JDK 17. The build uses the game and libraries of an existing Prism installation. Set `PRISM` to its data directory and `BTA_SOURCE` to the source instance ID if they differ from the defaults in [build.py](build.py).

Download the four LWJGL files once. The build checks their hashes.

```sh
mkdir -p build/vulkan
for file in lwjgl-vulkan-3.3.3 lwjgl-shaderc-3.3.3 lwjgl-shaderc-3.3.3-natives-linux lwjgl-shaderc-3.3.3-natives-windows; do
    curl --fail --location --output "build/vulkan/$file.jar" \
        "https://repo.maven.apache.org/maven2/org/lwjgl/${file%%-3*}/3.3.3/$file.jar"
done
python3 build.py
```

This also runs the tests. The jar goes in `build/libs`. `python3 install.py` creates a new Prism instance with it. It never replaces an existing instance.

To measure, run `python3 bench.py stock build/libs/bta-optimisations-0.1.0.jar`. See [Measuring](docs/performance.md#measuring).

## Windows x64

Use Python 3.10+ and a 64-bit JDK 17 on PATH. The default Prism directory is `%APPDATA%\PrismLauncher`. Set `PRISM` and `BTA_SOURCE` as above for a portable installation or another instance.

From PowerShell, download the same dependencies and build the mod. The full test suite includes Linux-specific checks.

```powershell
New-Item -ItemType Directory -Force build/vulkan | Out-Null
foreach ($file in 'lwjgl-vulkan-3.3.3','lwjgl-shaderc-3.3.3','lwjgl-shaderc-3.3.3-natives-linux','lwjgl-shaderc-3.3.3-natives-windows') {
    $module = ($file -split '-3.3.3')[0]
    curl.exe -fL "https://repo.maven.apache.org/maven2/org/lwjgl/$module/3.3.3/$file.jar" -o "build/vulkan/$file.jar"
    if ($LASTEXITCODE) { throw "Download failed for $file" }
}
python build.py mod
python bench.py stock build/libs/bta-optimisations-0.1.0.jar:vk --rd 12 --size 1920x1080 --still 10 --fly 10 --limit 120
```

The Windows launcher creates a private desktop and copies resources into each disposable game directory. It does not disable networking. Check the renderer name for both clients and the Vulkan presentation mode in the log. A hidden desktop can affect driver frame pacing.

## Older reports

Every other file in `docs` describes an earlier version, including experiments that are gone. They are kept as a record. `run.py`, `report.py`, `observe.py` and `readbench.py` belong to them.
