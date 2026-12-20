package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Neighbourhood;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.lighting.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

// The protected nested LightUpdate is accessible from this lexical scope. The enclosing
// class is never instantiated. Only the nested static mixin gets applied to the engine.
abstract class Lights extends LightingEngineLegacy {
    private Lights(World world) { super(world); }

    @Mixin(value=LightUpdate.class, remap=false)
    static abstract class Cursor {
        @Unique private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");
        @Unique private static int opt$reads;

        @Redirect(method="performLightUpdate", at=@At(value="INVOKE", target=
            "Lnet/minecraft/core/world/World;getSavedLightValue(Lnet/minecraft/core/enums/LightLayer;III)I"),
            require=7, allow=7)
        private int opt$read(World world, LightLayer layer, int x, int y, int z) {
            if (world.getClass() == WorldClient.class && layer != null && y >= 0 && y < 256
                    && x >= -32000000 && x <= 32000000 && z >= -32000000 && z <= 32000000
                    && y < world.getHeightBlocks() && world.getChunkProvider() instanceof Neighbourhood provider) {
                Chunk chunk = provider.btaopt$current(x >> 4, z >> 4);
                if (chunk != null && chunk.getClass() == Chunk.class) {
                    ChunkSection section = chunk.getSection(y >> 4);
                    if (section.getClass() == ChunkSection.class) {
                        byte[] values = section.lightData;
                        byte pair = values == null ? 0 : values[(y & 15) << 8 | (z & 15) << 4 | (x & 15)];
                        int value = layer == LightLayer.Sky ? LightIndexHelper.skyLightFromIndex(pair)
                                                          : LightIndexHelper.blockLightFromIndex(pair);
                        if (opt$audit) {
                            if (world.getSavedLightValue(layer, x, y, z) != value)
                                throw new AssertionError("light cursor drift");
                            if (++opt$reads == 10000) System.out.println("AUDIT exact light reads=10000");
                        }
                        return value;
                    }
                }
            }
            return world.getSavedLightValue(layer, x, y, z);
        }
    }

    @Mixin(value=LightingEngineLegacy.class, remap=false)
    static abstract class Recycle {
        @Unique private final Thread opt$ownerThread = Thread.currentThread();
        @Unique private final LightUpdate[][] opt$spares = new LightUpdate[2][256];
        @Unique private final int[] opt$counts = new int[2];

        @Redirect(method="scheduleLightingUpdate", at=@At(value="NEW",
            target="net/minecraft/core/world/lighting/LightingEngineLegacy$LightUpdate"), allow=1)
        private LightUpdate opt$allocate(LightLayer layer, int x, int y, int z, int endX, int endY, int endZ) {
            if (Thread.currentThread() != opt$ownerThread || layer == null || opt$counts[layer.ordinal()] == 0)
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

        @Redirect(method="updatingLighting", at=@At(value="INVOKE", target=
            "Lnet/minecraft/core/world/lighting/LightingEngineLegacy$LightUpdate;performLightUpdate(Lnet/minecraft/core/world/lighting/LightingEngine;Lnet/minecraft/core/world/World;)V"), allow=1)
        private void opt$process(LightUpdate update, LightingEngine engine, World world) {
            // The stack has already popped this box. Inner updates can run recursively.
            // Never recycle a live, foreign or partially processed update.
            update.performLightUpdate(engine, world);
            if (Thread.currentThread() != opt$ownerThread || update.getClass() != LightUpdate.class || update.layer == null) return;
            int slot = update.layer.ordinal();
            if (opt$counts[slot] < opt$spares[slot].length)
                opt$spares[slot][opt$counts[slot]++] = update;
        }
    }
}
