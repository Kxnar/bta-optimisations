package dev.kxnar.bta.mixin.save;

import com.mojang.nbt.tags.CompoundTag;
import it.unimi.dsi.fastutil.ints.Int2ObjectArrayMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.world.chunk.reader.ChunkReaderVersion2;
import net.minecraft.core.world.chunk.reader.ChunkReaderVersion3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A saved chunk has its own numbers for biomes, which have to be translated for each block. BTA looks up the name
 * of each. Neighbours mostly have the same biome, so we remember the last one.
 */
@Mixin(
        value = {ChunkReaderVersion2.class, ChunkReaderVersion3.class},
        remap = false)
abstract class SavedBiomesMixin {
    @Shadow(remap = false)
    private CompoundTag findSection(int y) {
        throw new AssertionError();
    }

    @Inject(method = "getBiomeMap", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$remap(int y, Int2ObjectMap<String> names, CallbackInfoReturnable<byte[]> cir) {
        if (names == null || names.getClass() != Int2ObjectArrayMap.class) return;
        CompoundTag section = findSection(y);
        if (section == null || section.getClass() != CompoundTag.class) return;
        byte[] map = section.getByteArrayOrDefault("BiomeMap", null);
        if (map == null) return;
        // As in BTA, the array is changed in place.
        int previous = -1;
        byte id = -1;
        for (int i = 0; i < map.length; i++) {
            int old = map[i];
            if (old < 0) continue;
            if (old != previous) {
                String name = names.get(old);
                var biome = name == null ? null : Registries.BIOMES.getItem(name);
                id = biome == null ? -1 : (byte) Registries.BIOMES.getNumericIdOfItem(biome);
                previous = old;
            }
            map[i] = id;
        }
        cir.setReturnValue(map);
    }
}
