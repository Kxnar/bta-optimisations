package dev.kxnar.bta.mixin;

import dev.kxnar.bta.AtlasPixels;
import java.awt.image.BufferedImage;
import java.io.*;
import net.minecraft.client.render.texturepack.*;
import net.minecraft.client.util.helper.Textures;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(targets = "net.minecraft.client.render.texture.stitcher.AtlasStitcher$Box", remap = false)
abstract class AtlasBoxMixin {
    @Unique
    private String opt$defaultPath;

    @Redirect(
            method = "<init>",
            at =
                    @At(
                            value = "INVOKE",
                            ordinal = 0,
                            target =
                                    "Lnet/minecraft/client/render/texturepack/TexturePack;getResourceAsStream(Ljava/lang/String;)Ljava/io/InputStream;"),
            allow = 1)
    private InputStream opt$open(TexturePack pack, String path) {
        if (pack.getClass() == TexturePackDefault.class && path != null && path.startsWith("/")) {
            opt$defaultPath = path;
        } else {
            opt$defaultPath = null;
        }
        return pack.getResourceAsStream(path);
    }

    @Redirect(
            method = "<init>",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/util/helper/Textures;readImageUnhandled(Ljava/io/InputStream;)Ljava/awt/image/BufferedImage;"),
            allow = 1)
    private BufferedImage opt$dimensions(InputStream stream) throws IOException {
        String path = opt$defaultPath;
        opt$defaultPath = null;
        return AtlasPixels.readPath(path, stream, Textures::readImageUnhandled);
    }
}
