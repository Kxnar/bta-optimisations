package dev.kxnar.bta.mixin.lighting;

import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.world.LoadedChunkLookup;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.lighting.LightingEngine;
import net.minecraft.core.world.lighting.LightingEngineLegacy;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// The protected nested LightUpdate is accessible from this lexical scope. The enclosing
// class is never instantiated. Only the nested static mixin gets applied to the engine.
abstract class Lights extends LightingEngineLegacy {
    private Lights(World world) {
        super(world);
    }

    @Mixin(value = LightUpdate.class, remap = false)
    abstract static class Cursor {
        @Unique
        private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");

        @Unique
        private static int opt$reads;

        @Unique
        private static int opt$stencils;

        @Unique
        private ChunkSection opt$interior;

        @Unique
        private boolean opt$sky;

        @Unique
        private int opt$sectionY;

        // The first read precedes the block and sky tests. The following six precede
        // the first mutation, listener or recursive schedule. Never cross a section
        // or carry this lookup to the next cell, even if the coordinates repeat.
        @Redirect(
                method = "performLightUpdate",
                at =
                        @At(
                                value = "INVOKE",
                                ordinal = 0,
                                target =
                                        "Lnet/minecraft/core/world/World;getSavedLightValue(Lnet/minecraft/core/enums/LightLayer;III)I"),
                allow = 1)
        private int opt$centre(World world, LightLayer layer, int x, int y, int z) {
            opt$interior = null;
            return opt$read(world, layer, x, y, z, true);
        }

        @Redirect(
                method = "performLightUpdate",
                slice =
                        @Slice(
                                from =
                                        @At(
                                                value = "INVOKE",
                                                target = "Lnet/minecraft/core/world/World;getBlockId(III)I")),
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/core/world/World;getSavedLightValue(Lnet/minecraft/core/enums/LightLayer;III)I"),
                require = 6,
                allow = 6)
        private int opt$adjacent(World world, LightLayer layer, int x, int y, int z) {
            ChunkSection section = opt$interior;
            if (section == null || opt$sectionY != (y >> 4)) return opt$read(world, layer, x, y, z, false);
            if (opt$audit && ++opt$stencils == 10000) System.out.println("AUDIT interior lighting=10000");
            return opt$packed(section, world, layer, x, y, z);
        }

        @Redirect(
                method = "performLightUpdate",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;getBlockId(III)I"),
                allow = 1)
        private int opt$id(World world, int x, int y, int z) {
            ChunkSection section = opt$interior;
            if (section == null) return world.getBlockId(x, y, z);
            int id = section.blocks == null ? 0 : section.blocks[(y & 15) << 8 | (z & 15) << 4 | (x & 15)] & 0x3fff;
            int value = Blocks.getBlock(id).id();
            if (opt$audit && value != world.getBlockId(x, y, z)) throw new AssertionError("interior block");
            return value;
        }

        @Redirect(
                method = "performLightUpdate",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/core/world/World;canExistingBlockSeeTheSky(III)Z"),
                allow = 1)
        private boolean opt$direct(World world, int x, int y, int z) {
            if (opt$interior == null) return world.canExistingBlockSeeTheSky(x, y, z);
            if (opt$audit && opt$sky != world.canExistingBlockSeeTheSky(x, y, z))
                throw new AssertionError("interior sky");
            return opt$sky;
        }

        @Inject(method = "performLightUpdate", at = @At("RETURN"), require = 2, allow = 2)
        private void opt$release(LightingEngine engine, World world, CallbackInfo ci) {
            opt$interior = null;
        }

        @Unique
        private int opt$read(World world, LightLayer layer, int x, int y, int z, boolean centre) {
            if (world.getClass() == WorldClient.class
                    && layer != null
                    && y >= 0
                    && y < 256
                    && x >= -32000000
                    && x <= 32000000
                    && z >= -32000000
                    && z <= 32000000
                    && y < world.getHeightBlocks()
                    && world.getChunkProvider() instanceof LoadedChunkLookup provider) {
                Chunk chunk = provider.btaopt$current(x >> 4, z >> 4);
                // Crossing a column changes Java's last-query cursor. Use its
                // ordinary positive probe first. A miss is zero for an in-bounds cell.
                if (chunk == null && !centre) {
                    if (!provider.btaopt$probe(x >> 4, z >> 4)) return 0;
                    chunk = provider.btaopt$current(x >> 4, z >> 4);
                }
                if (chunk != null && chunk.getClass() == Chunk.class) {
                    ChunkSection section = chunk.getSection(y >> 4);
                    if (section.getClass() == ChunkSection.class) {
                        if (centre && (x & 15) > 0 && (x & 15) < 15 && (z & 15) > 0 && (z & 15) < 15) {
                            opt$sectionY = y >> 4;
                            opt$interior = section;
                            opt$sky = layer == LightLayer.Sky && y >= chunk.heightMap[(z & 15) << 4 | (x & 15)];
                        }
                        return opt$packed(section, world, layer, x, y, z);
                    }
                }
            }
            return world.getSavedLightValue(layer, x, y, z);
        }

        @Unique
        private static int opt$packed(ChunkSection section, World world, LightLayer layer, int x, int y, int z) {
            byte[] values = section.lightData;
            byte pair = values == null ? 0 : values[(y & 15) << 8 | (z & 15) << 4 | (x & 15)];
            int value = layer == LightLayer.Sky
                    ? LightIndexHelper.skyLightFromIndex(pair)
                    : LightIndexHelper.blockLightFromIndex(pair);
            if (opt$audit) {
                if (world.getSavedLightValue(layer, x, y, z) != value) throw new AssertionError("light cursor drift");
                if (++opt$reads == 10000) System.out.println("AUDIT exact light reads=10000");
            }
            return value;
        }
    }

    // All neighbour tests for one relaxation see the same loaded-check, sky
    // visibility or emission and saved-light lookups. Fuse only when the pinned
    // provider would take its immediate hit for every one of them.
    @Mixin(value = LightUpdate.class, remap = false)
    abstract static class Neighbours {
        @Unique
        private static final boolean opt$check = Boolean.getBoolean("btaopt.audit");

        @Unique
        private static int opt$matches;

        @Shadow
        private static void neighborLightPropagationChanged(
                LightingEngine engine, World world, LightLayer layer, int x, int y, int z, int value) {
            throw new AssertionError();
        }

        @Redirect(
                method = "performLightUpdate",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/core/world/lighting/LightingEngineLegacy$LightUpdate;neighborLightPropagationChanged(Lnet/minecraft/core/world/lighting/LightingEngine;Lnet/minecraft/core/world/World;Lnet/minecraft/core/enums/LightLayer;IIII)V"),
                require = 6,
                allow = 6)
        private void opt$neighbour(
                LightingEngine engine, World world, LightLayer layer, int x, int y, int z, int value) {
            if (world.getClass() == WorldClient.class
                    && (layer == LightLayer.Sky || layer == LightLayer.Block)
                    && x >= -32000000
                    && x <= 32000000
                    && z >= -32000000
                    && z <= 32000000
                    && y >= 0
                    && y < 256
                    && y < world.getHeightBlocks()
                    && world.getChunkProvider() instanceof LoadedChunkLookup provider) {
                var chunk = provider.btaopt$current(x >> 4, z >> 4);
                if (chunk != null && chunk.getClass() == Chunk.class) {
                    if (world.getWorldType().hasCeiling() && layer == LightLayer.Sky) return;
                    ChunkSection section = chunk.getSection(y >> 4);
                    if (section.getClass() == ChunkSection.class) {
                        int pos = (y & 15) << 8 | (z & 15) << 4 | (x & 15);
                        byte light = section.lightData == null ? 0 : section.lightData[pos];
                        int actual, expected = value;
                        if (layer == LightLayer.Sky) {
                            if (y >= chunk.heightMap[(z & 15) << 4 | (x & 15)]) expected = 15;
                            actual = LightIndexHelper.skyLightFromIndex(light);
                        } else {
                            int id = section.blocks == null ? 0 : section.blocks[pos] & 0x3fff;
                            expected = Math.max(
                                    expected,
                                    Blocks.lightEmission[Blocks.getBlock(id).id()]);
                            actual = LightIndexHelper.blockLightFromIndex(light);
                        }
                        if (opt$check) {
                            int target = layer == LightLayer.Sky
                                    ? (world.canExistingBlockSeeTheSky(x, y, z) ? 15 : value)
                                    : Math.max(value, Blocks.lightEmission[world.getBlockId(x, y, z)]);
                            if (!world.isBlockLoaded(x, y, z)
                                    || expected != target
                                    || actual != world.getSavedLightValue(layer, x, y, z))
                                throw new AssertionError("neighbour light drift");
                            if (++opt$matches == 1000) System.out.println("AUDIT exact neighbour requests=1000");
                        }
                        if (actual != expected) engine.scheduleLightingUpdate(layer, x, y, z, x, y, z);
                        return;
                    }
                }
            }
            neighborLightPropagationChanged(engine, world, layer, x, y, z, value);
        }
    }

    @Mixin(value = LightingEngineLegacy.class, remap = false)
    abstract static class Recycle {
        @Unique
        private final Thread opt$ownerThread = Thread.currentThread();

        @Unique
        private final LightUpdate[][] opt$spares = new LightUpdate[2][256];

        @Unique
        private final int[] opt$counts = new int[2];

        @Redirect(
                method = "scheduleLightingUpdate",
                at = @At(value = "NEW", target = "net/minecraft/core/world/lighting/LightingEngineLegacy$LightUpdate"),
                allow = 1)
        private LightUpdate opt$allocate(LightLayer layer, int x, int y, int z, int endX, int endY, int endZ) {
            if (TickSlicer.self() != opt$ownerThread || layer == null || opt$counts[layer.ordinal()] == 0)
                return new LightUpdate(layer, x, y, z, endX, endY, endZ);
            int slot = layer.ordinal();
            int index = --opt$counts[slot];
            LightUpdate update = opt$spares[slot][index];
            opt$spares[slot][index] = null;
            update.minX = x;
            update.minY = y;
            update.minZ = z;
            update.maxX = endX;
            update.maxY = endY;
            update.maxZ = endZ;
            return update;
        }

        @Redirect(
                method = "updatingLighting",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/core/world/lighting/LightingEngineLegacy$LightUpdate;performLightUpdate(Lnet/minecraft/core/world/lighting/LightingEngine;Lnet/minecraft/core/world/World;)V"),
                allow = 1)
        private void opt$process(LightUpdate update, LightingEngine engine, World world) {
            // The stack has already popped this box. Inner updates can run recursively.
            // Never recycle a live, foreign or partially processed update.
            update.performLightUpdate(engine, world);
            if (TickSlicer.self() != opt$ownerThread || update.getClass() != LightUpdate.class || update.layer == null)
                return;
            int slot = update.layer.ordinal();
            if (opt$counts[slot] < opt$spares[slot].length) opt$spares[slot][opt$counts[slot]++] = update;
        }
    }
}
