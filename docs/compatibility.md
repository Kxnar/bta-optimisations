# Mod compatibility

In `auto` mode, BTA Optimisations checks other mods at startup. The log names any conflicting mods and lists the features that remain enabled.

| Conflict | Fallback |
|---|---|
| Chunk generation or storage | BTA's chunk pipeline |
| Terrain meshing | BTA's mesh builder and OpenGL |
| OpenGL calls unsupported by the Vulkan renderer | OpenGL |

Vulkan requires Vulkan 1.3 and the mod's mesh builder on Linux or Windows x64. Parallel chunk loading works with either renderer. The save format is unchanged.

See [Settings](options.md#troubleshooting) to isolate a conflict.

## Tested mods

| Mod | Version |
|---|---|
| HalpLibe | `6.2.0+8.0.1` |
| Legacy UI | `2.1.0` |
| Mod Menu | `5.0.2` |
| [Better With Backpacks](https://modrinth.com/mod/better-with-backpacks) | `1.2.0-8.0` |

### Better With Backpacks

Vulkan and parallel chunk processing stayed enabled in the [0.1.0 compatibility tests](history/verification.md#better-with-backpacks). Two issues reproduced with and without BTA Optimisations on version `1.2.0-8.0`.

- **Empty backpacks before upgrading them.** The workbench recipe deletes their contents.
- On a server, moving an item in an open backpack disconnects the player.
