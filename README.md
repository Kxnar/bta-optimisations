# BTA Optimisations

A work-in-progress performance mod for Better than Adventure! 8.0.1. It speeds up startup, terrain rendering and single-player world processing.

Use Java 17 and BTA Fabric Loader 0.18.4-bta.11. Put the mod JAR in your instance's `minecraft/mods` folder. The server needs no changes. Unknown mod combinations currently disable the patches.

## Build on Arch Linux

Install Python 3 and JDK 17. The build uses the game and libraries from an existing Prism installation. Set `PRISM` to its data directory and `BTA_SOURCE` to the source instance ID if they differ from the defaults in [build.py](build.py).

```sh
python3 build.py
```

The JAR goes in `build/libs`. Run `python3 install.py` to create a clean Prism instance using the source instance's loader, component patches and resources. Existing instances are never replaced.

[Options](docs/options.md) · [Client timings](docs/lifecycle.md) · [GPU checks](docs/client-phase.md) · [Component tests](docs/client-checks.md) · [Port status](docs/port.md)
