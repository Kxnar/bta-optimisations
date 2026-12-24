package dev.kxnar.bta.mixin.save;

import com.mojang.nbt.tags.CompoundTag;
import com.mojang.nbt.tags.ListTag;
import com.mojang.nbt.tags.Tag;
import net.minecraft.core.world.chunk.reader.ChunkReaderVersion2;
import net.minecraft.core.world.chunk.reader.ChunkReaderVersion3;
import net.minecraft.core.world.chunk.writer.ChunkWriter;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * BTA goes through the list of sections each time it needs one, about 80 times for a chunk. We put them in an
 * array first.
 */
final class ChunkSectionIndexMixin {
    private ChunkSectionIndexMixin() {}

    /** The sections by their height. If there are two of the same, the first counts. */
    static CompoundTag[] byHeight(ListTag sections) {
        var table = new CompoundTag[16];
        for (Tag<?> tag : sections)
            if (tag instanceof CompoundTag section) {
                int y = section.getInteger("yPos");
                if (y >= 0 && y < 16 && table[y] == null) table[y] = section;
            }
        return table;
    }

    @Mixin(value = ChunkWriter.class, remap = false)
    abstract static class Writer {
        @Shadow
        @Final
        private ListTag sectionsTag;

        @Unique
        private CompoundTag[] opt$sections;

        @Inject(method = "<init>", at = @At("RETURN"), allow = 1)
        private void opt$index(CallbackInfo ci) {
            if (((Object) this).getClass() != ChunkWriter.class) return;
            CompoundTag[] table = new CompoundTag[16];
            for (Tag<?> tag : sectionsTag) {
                if (tag instanceof CompoundTag cTag) {
                    int y = cTag.getInteger("yPos");
                    if (y >= 0 && y < 16 && table[y] == null) table[y] = cTag;
                }
            }
            opt$sections = table;
        }

        @Inject(method = "findSection", at = @At("HEAD"), cancellable = true, allow = 1)
        private void opt$find(int ySection, CallbackInfoReturnable<CompoundTag> cir) {
            if (opt$sections == null || ySection < 0 || ySection >= 16) return;
            CompoundTag existing = opt$sections[ySection];
            if (existing == null) {
                existing = new CompoundTag();
                existing.putInt("yPos", ySection);
                sectionsTag.addTag(existing);
                opt$sections[ySection] = existing;
            }
            cir.setReturnValue(existing);
        }
    }

    @Mixin(
            value = {ChunkReaderVersion2.class, ChunkReaderVersion3.class},
            remap = false)
    abstract static class Reader {
        @Shadow(remap = false)
        @Final
        private ListTag sectionsTag;

        @Unique
        private CompoundTag[] opt$sections;

        @Inject(method = "<init>", at = @At("RETURN"), allow = 1)
        private void opt$index(CallbackInfo ci) {
            CompoundTag[] table = new CompoundTag[16];
            for (Tag<?> tag : sectionsTag) {
                if (tag instanceof CompoundTag cTag) {
                    int y = cTag.getInteger("yPos");
                    if (y >= 0 && y < 16 && table[y] == null) table[y] = cTag;
                }
            }
            opt$sections = table;
        }

        @Inject(method = "findSection", at = @At("HEAD"), cancellable = true, allow = 1)
        private void opt$find(int y, CallbackInfoReturnable<CompoundTag> cir) {
            if (opt$sections == null || y < 0 || y >= 16) return;
            cir.setReturnValue(opt$sections[y]);
        }
    }
}
