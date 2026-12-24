# Working on the mod

Read [how the mod works](docs/architecture.md) first. [Build from source](docs/building.md) says how to set up the project.

## The rules

1. **The result has to be the same as in BTA**, down to the block and the pixel. A faster way that changes anything has to be a setting that is off by default.
2. **Measure before you keep an optimisation.** Several clever caches have been removed again because nobody could tell the difference. If the numbers do not change, the simple code stays.
3. **Prefer a small injection** to a copy of BTA's method. A copy has to be compared again with each new version of BTA.

## Checks

| When | Command | Time |
|---|---|---|
| After each change | `./gradlew build` | seconds |
| Before a commit | `./gradlew testGame` | about 3 minutes |
| If it should be faster | [`tools/bench.py`](docs/performance.md#measuring) with the old and the new JAR | a few minutes |

`testGame` starts the real game several times, hidden, and plays by itself. In some runs the *audit* is on: whenever the mod has a result, it works it out in BTA's way too, and stops if the two differ. At the end it prints how often each kind was compared. A result that is not in that list was not tested.

A single check runs with `python3 tools/check.py vulkan`, for example. The log is in `build/check-vulkan.log`. The list of checks is at the top of [check.py](tools/check.py).

To play with the audit yourself: `./gradlew runGame -Dbtaopt.audit=true`

## Adding a patch

1. Find the slow method in BTA, with a profiler such as [async-profiler](https://github.com/async-profiler/async-profiler) or `tools/bench.py --jfr`.
2. Write the faster code in an ordinary class, in the folder for its topic. Write a unit test that compares it with BTA's class.
3. Write the mixin in the folder of the same name below `mixin`, and add it to `btaopt.mixins.json`. If it is only for Vulkan, add it to `PatchGroups.VULKAN` instead.
4. If it is useless without another patch, add both to a group in `PatchGroups.TOGETHER`.
5. Ask for the exact class of BTA (`getClass() == Some.class`) where another mod could have its own subclass.
6. Call `Audit.check` where the result can be compared with BTA's while playing.
7. Name each class of BTA that you copied something from in `targets.properties`, and run `./gradlew hashClient`.

If something breaks and you do not know why, switch patches off one by one with `-Dbtaopt.disable.NameOfTheMixin=true`.

## Style

- **Names instead of comments.** Before you write a comment, try a better name, a constant for the number, or a method for the condition.
- **A comment is for what the code cannot say**: what BTA does, why something odd is faster, how a trick with bits works, which lock is needed.
- Each class has a short comment that says what it is for.
- `opt$name` is a private member that a mixin adds to a class of BTA. `btaopt$name` can be called by the rest of the mod.
- `./gradlew spotlessApply` takes care of the format.

## A release

1. Change `version` in `gradle.properties`.
2. Run `./gradlew build testGame`.
3. Change the link in the [README](README.md).

[A new version of BTA](docs/porting.md) has its own page.
