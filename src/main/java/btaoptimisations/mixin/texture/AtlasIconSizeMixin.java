package btaoptimisations.mixin.texture;

import btaoptimisations.texture.AtlasPixelCache;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import net.minecraft.client.render.texturepack.TexturePack;
import net.minecraft.client.util.helper.Textures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The first time that BTA reads the images of the atlas: to see how large they are. */
@Mixin(targets = "net.minecraft.client.render.texture.stitcher.AtlasStitcher$Box", remap = false)
abstract class AtlasIconSizeMixin {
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
        return AtlasPixelCache.open(pack, path);
    }

    @Redirect(
            method = "<init>",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/util/helper/Textures;readImageUnhandled(Ljava/io/InputStream;)Ljava/awt/image/BufferedImage;"),
            allow = 1)
    private BufferedImage opt$read(InputStream stream) throws IOException {
        return AtlasPixelCache.read(stream, Textures::readImageUnhandled);
    }
}
