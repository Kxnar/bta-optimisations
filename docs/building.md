# Build from source

You need three things.

- **JDK 17.** Gradle runs on it, and compiles the mod with it.
- **Prism Launcher** with an instance of BTA 8.0.1 and BTA Fabric Loader `0.18.4-bta.11`. The game cannot be downloaded separately, so the build takes it from there. Start the instance once.
- **Python 3.10** or newer, for the scripts in [tools](../tools).

```sh
./gradlew build        # gradlew.bat on Windows
```

The mod is then in `build/libs`. Gradle downloads itself and all libraries the first time.

| Command | Effect |
|---|---|
| `./gradlew build` | Compile, check the format, run the unit tests, make the JAR |
| `./gradlew test --tests '*PerlinNoise*'` | Run the tests of one class |
| `./gradlew testGame` | Let the game play by itself for about three minutes and [compare it with BTA](../CONTRIBUTING.md#checks) |
| `./gradlew runGame` | Play with the mod. The world and settings are in `run/`. |
| `./gradlew runGame --debug-jvm` | The same, but wait for a debugger on port 5005 |
| `./gradlew runGame -Dbtaopt.renderer=opengl` | The same, with a [setting](options.md) |
| `./gradlew spotlessApply` | Format the code |
| `./gradlew installMod` | Build, then replace the mod in each Prism instance that already has it. The JAR before it is kept as `minecraft/bta-optimisations-previous.jar`. |
| `python3 tools/install.py` | Make a new Prism instance called `BTA-Optimisations` with the mod |

## If Prism is not found

The build looks in `~/.local/share/PrismLauncher`, or `%APPDATA%\PrismLauncher` on Windows, and takes the first instance with the right loader. To choose another folder or instance, write this into `~/.gradle/gradle.properties`:

```properties
prismDirectory=/home/me/games/prism
prismInstance=My BTA
```

## In an IDE

Open the folder as a Gradle project. IntelliJ IDEA and Eclipse need nothing else.

**To read BTA's code**, go to one of its classes, for example with a click on a class name in a mixin. The IDE decompiles it. BTA is not obfuscated, so all names are the real ones. Variables and comments are missing.

**To step through the mod in the running game**, start `runGame` with the debugger. Break points in ordinary classes work as usual. The methods of a mixin are copied into BTA's class, so put break points into the class that the mixin calls.

## Windows

The build, the mod and the scripts are written for both systems, but only tried out on Linux.
