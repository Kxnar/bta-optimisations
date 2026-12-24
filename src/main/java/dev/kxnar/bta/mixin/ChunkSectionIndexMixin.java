package dev.kxnar.bta.mixin;

import com.mojang.nbt.tags.*;
import net.minecraft.core.world.chunk.reader.*;
import net.minecraft.core.world.chunk.writer.ChunkWriter;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

/** O(1) section tag lookup instead of 80 linear scans over ListTag per chunk read/write. */
abstract class ChunkSectionIndexMixin {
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
