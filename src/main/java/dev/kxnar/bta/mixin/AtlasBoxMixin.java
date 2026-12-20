package dev.kxnar.bta.mixin;

import dev.kxnar.bta.AtlasPixels;
import java.awt.image.BufferedImage;
import java.io.*;
import net.minecraft.client.util.helper.Textures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(targets="net.minecraft.client.render.texture.stitcher.AtlasStitcher$Box", remap=false)
abstract class AtlasBoxMixin {
    @Redirect(method="<init>", at=@At(value="INVOKE", target=
            "Lnet/minecraft/client/util/helper/Textures;readImageUnhandled(Ljava/io/InputStream;)Ljava/awt/image/BufferedImage;"), allow=1)
    private BufferedImage opt$dimensions(InputStream stream) throws IOException {
        return AtlasPixels.read(stream, Textures::readImageUnhandled);
    }
}
