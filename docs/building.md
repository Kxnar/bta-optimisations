# Building BTA Optimisations

You need a Prism Launcher instance with Better than Adventure! 8.0.1 and BTA Fabric Loader 0.18.4-bta.11 or newer. Run the commands below from the repository root.

The build uses the `BTA-Legacy-Reborn` instance by default. Set `BTA_SOURCE` to your instance’s folder name if it differs. Set `PRISM` if your Prism data directory is outside the default location.

## Linux

Install Python 3 and JDK 17. On Arch Linux, the default Prism directory is `~/.local/share/PrismLauncher`.

Download the four LWJGL dependencies once. [build.py](../build.py) checks their hashes.

```sh
mkdir -p build/vulkan
for file in lwjgl-vulkan-3.3.3 lwjgl-shaderc-3.3.3 lwjgl-shaderc-3.3.3-natives-linux lwjgl-shaderc-3.3.3-natives-windows; do
    curl --fail --location --output "build/vulkan/$file.jar" \
        "https://repo.maven.apache.org/maven2/org/lwjgl/${file%%-3*}/3.3.3/$file.jar"
done
python3 build.py
```

`python3 build.py` builds `build/libs/bta-optimisations-0.2.0.jar` and runs the Python and Java tests. Use `python3 build.py mod` to compile only the mod JAR. `python3 build.py install` builds and tests, and if all is well replaces the mod in every Prism instance that already has it. It keeps the JAR before it as `minecraft/bta-optimisations-previous.jar` and changes nothing else.

Copy `build/libs/bta-optimisations-0.2.0.jar` into an instance's `minecraft/mods/` folder, or run `python3 install.py` to create a separate `BTA-Optimisations` Prism instance.

To benchmark, run `python3 bench.py stock build/libs/bta-optimisations-0.2.0.jar` (see [Measuring](performance.md#measuring)).

## Windows x64

Windows testing is pending. Use Python 3.10+ and a 64-bit JDK 17 on `PATH`. The default `PRISM` path is `%APPDATA%\PrismLauncher`; set `PRISM` and `BTA_SOURCE` for a portable install or another instance.

Run these commands in PowerShell. The full test suite includes Linux-specific checks.

```powershell
New-Item -ItemType Directory -Force build/vulkan | Out-Null
foreach ($file in 'lwjgl-vulkan-3.3.3','lwjgl-shaderc-3.3.3','lwjgl-shaderc-3.3.3-natives-linux','lwjgl-shaderc-3.3.3-natives-windows') {
    $module = ($file -split '-3.3.3')[0]
    curl.exe -fL "https://repo.maven.apache.org/maven2/org/lwjgl/$module/3.3.3/$file.jar" -o "build/vulkan/$file.jar"
    if ($LASTEXITCODE) { throw "Download failed for $file" }
}
python build.py mod
```

The JAR is in `build/libs`. To benchmark it, run the following command.

```powershell
python bench.py stock build/libs/bta-optimisations-0.2.0.jar:vk --rd 12 --size 1920x1080 --still 10 --fly 10 --limit 120
```

The Windows benchmark runner (`winbench.py`) creates a private Win32 desktop and copies `minecraft/resources` into each disposable game directory. It does not disable networking. Check the renderer name for both clients and the Vulkan presentation mode in the log. A hidden desktop can affect driver frame pacing.

## Mod compatibility

The mod uses Vulkan 1.3 on supported Linux and Windows x64 systems and falls back to OpenGL. Both renderers support parallel chunk loading. The save format is unchanged.

If the mod detects a conflict, it disables the affected feature and names the other mod in the log. See [Settings](options.md) for troubleshooting.

Tested with HalpLibe 6.2.0+8.0.1, Legacy UI 2.1.0, Mod Menu 5.0.2 and [Better With Backpacks](https://modrinth.com/mod/better-with-backpacks) 1.2.0-8.0.

Better With Backpacks needs no fallback: Vulkan and parallel chunk work stay on. Version 1.2.0-8.0 has two bugs of its own, with or without this mod:

- Upgrading a backpack in the workbench deletes what is in it. Empty it first.
- On a server, moving an item in an open backpack disconnects the player.

See [how it was checked](verification.md#better-with-backpacks).
