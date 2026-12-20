package dev.kxnar.bta.mixin;

import dev.kxnar.bta.ArchiveWalk;
import java.io.IOException;
import java.net.URISyntaxException;
import net.minecraft.client.render.texture.stitcher.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=AtlasStitcher.class, remap=false)
abstract class AtlasMixin {
    @Redirect(method="initializeAll", at=@At(value="INVOKE", target=
        "Lnet/minecraft/client/render/texture/stitcher/TextureRegistry;getFilesAndSubFiles(Ljava/lang/String;Z)[Ljava/lang/String;"), allow=1)
    private String[] opt$walk(String folder, boolean recurse) throws IOException, URISyntaxException {
        try (ArchiveWalk ignored = new ArchiveWalk()) {
            return TextureRegistry.getFilesAndSubFiles(folder, recurse);
        }
    }
}
