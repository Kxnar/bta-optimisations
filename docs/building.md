# Build from source

- Python 3.10+ and JDK 17 on `PATH`
- Prism Launcher with a BTA 8.0.1 instance and BTA Fabric Loader `0.18.4-bta.11`
- `curl` for the initial dependency download

[build.py](../build.py) checks the hashes of the client, loader and Mixin JARs. Use the exact loader version above for builds.

## Prism paths

Set these environment variables if your installation differs from the defaults.

| Variable | Default | Description |
|---|---|---|
| `PRISM` | `~/.local/share/PrismLauncher` on Linux, `%APPDATA%\PrismLauncher` on Windows | Prism data directory |
| `BTA_SOURCE` | Detected: an instance with the loader version above | Folder name under `instances/` |

## Build

Run the commands from the repository root. The mod bundles Shaderc natives for both platforms, so download all four LWJGL JARs once. Subsequent builds only need the final command.

### Linux

```sh
mkdir -p build/vulkan
for file in lwjgl-vulkan-3.3.3 lwjgl-shaderc-3.3.3 \
            lwjgl-shaderc-3.3.3-natives-linux lwjgl-shaderc-3.3.3-natives-windows; do
    curl -fL "https://repo.maven.apache.org/maven2/org/lwjgl/${file%%-3*}/3.3.3/$file.jar" \
        -o "build/vulkan/$file.jar" || break
done
python3 build.py mod
```

Run `python3 build.py` to build and run the Python and Java tests.

### Windows x64

Use PowerShell and a 64-bit JDK. The Windows build is unverified. Some tests require Linux.

```powershell
New-Item -ItemType Directory -Force build/vulkan | Out-Null
$files = @(
    'lwjgl-vulkan-3.3.3'
    'lwjgl-shaderc-3.3.3'
    'lwjgl-shaderc-3.3.3-natives-linux'
    'lwjgl-shaderc-3.3.3-natives-windows'
)
foreach ($file in $files) {
    $module = ($file -split '-3\.3\.3')[0]
    curl.exe -fL "https://repo.maven.apache.org/maven2/org/lwjgl/$module/3.3.3/$file.jar" -o "build/vulkan/$file.jar"
    if ($LASTEXITCODE) { throw "Download failed for $file" }
}
python build.py mod
```

## Install

Copy `build/libs/bta-optimisations-0.2.0.jar` into the instance's `minecraft/mods/` directory, or use one of these commands.

| Command | Effect |
|---|---|
| `python3 build.py install` | Build and test, then update every Prism instance that already has the mod. The previous JAR is kept as `minecraft/bta-optimisations-previous.jar`. |
| `python3 install.py` | Create a separate `BTA-Optimisations` instance from an existing build. |

[Run the benchmarks](performance.md#measuring)
