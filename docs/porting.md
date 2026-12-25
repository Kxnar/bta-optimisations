# A new version of BTA

The mod changes exact places in BTA's code, so it only runs with the version that it was written for. `ClientCheck` compares the classes in `targets.properties` with their hashes at startup. If one differs, the mod switches itself off. This page says how to move on to a new version.

1. **Install the new version** in Prism, next to the old one.
2. **Change the version** in these places. `./gradlew checkGame` tells you if a file is missing or has another hash. `sha256sum` gives you the new one.
   - `build.gradle`: the paths and `expectedHashes`
   - `src/main/resources/fabric.mod.json`: `depends`
   - `PatchSelector`: the message for players with another version
3. **Run `./gradlew hashClient`**, then `git diff src/main/resources/btaoptimisations/startup/targets.properties`. It lists the classes of BTA that have changed, among those that the mod depends on.
4. **Compare each of them** with its old version. In IntelliJ IDEA, select both client JARs and choose *Compare With*. For each class, search the `mixin` folder for `ClassName.class`, and the rest of the mod for its name:
   - Does an injection still find its place? If not, the game stops at startup and names the mixin.
   - **Does our code still do what BTA does now?** Nothing can find that out for you. If BTA has changed a method of which we have a faster version, ours needs the same change.
5. **Run `./gradlew build testGame`.** The tests and the audit compare our results with those of the new version.
6. **Play for a while** with `./gradlew runGame -Dbtaopt.audit=true`, in all three dimensions.

If a class is hard to bring up to date, leave its mixin out of `btaopt.mixins.json` at first. Nearly all patches work without the others. `PatchGroups` lists those that do not.
