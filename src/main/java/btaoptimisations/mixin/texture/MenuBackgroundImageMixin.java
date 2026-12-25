package btaoptimisations.mixin.texture;

import btaoptimisations.texture.PngDecoder;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import javax.imageio.ImageIO;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The main menu loads another background every few seconds, which made it stutter. */
@Mixin(targets = "net.minecraft.client.gui.MainMenuBackground$BackgroundListEntry", remap = false)
abstract class MenuBackgroundImageMixin {
    @Redirect(
            method = "loadBackgroundImage",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Ljavax/imageio/ImageIO;read(Ljava/io/InputStream;)Ljava/awt/image/BufferedImage;"),
            allow = 1)
    private BufferedImage opt$read(InputStream stream) throws IOException {
        if (stream == null || !PngDecoder.onlyJavaDecodes()) return ImageIO.read(stream);
        byte[] file = stream.readAllBytes();
        var picture = PngDecoder.decode(file);
        return picture != null ? picture.toImage() : ImageIO.read(new ByteArrayInputStream(file));
    }
}
