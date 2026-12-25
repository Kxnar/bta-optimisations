package btaoptimisations.mixin.texture;

import btaoptimisations.texture.PngDecoder;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import net.minecraft.client.render.texture.TextureFile;
import net.minecraft.client.render.texturepack.TexturePack;
import net.minecraft.client.render.texturepack.TexturePackDefault;
import net.minecraft.client.util.helper.Textures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Textures that have a file of their own, such as mobs and menus. There are several hundred. */
@Mixin(value = TextureFile.class, remap = false)
abstract class TextureFileMixin {
    /** Few textures have a second file with settings, and asking for it is faster than trying to open it. */
    @Redirect(
            method = "initFileTex",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/render/texturepack/TexturePack;getResourceAsStream(Ljava/lang/String;)Ljava/io/InputStream;"),
            require = 3,
            allow = 3)
    private InputStream opt$open(TexturePack pack, String path) {
        boolean missing = pack.getClass() == TexturePackDefault.class && path.startsWith("/") && !pack.hasFile(path);
        return missing ? null : pack.getResourceAsStream(path);
    }

    @Redirect(
            method = "initFileTex",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/util/helper/Textures;readImage(Ljava/io/InputStream;)Ljava/awt/image/BufferedImage;"),
            allow = 1)
    private BufferedImage opt$read(InputStream stream) {
        if (!PngDecoder.onlyDefaultPack()) return Textures.readImage(stream);
        byte[] file;
        try (stream) {
            file = stream.readAllBytes();
        } catch (IOException e) {
            // As Textures.readImage does.
            return null;
        }
        var picture = PngDecoder.decode(file);
        return picture != null ? picture.toImage() : Textures.readImage(new ByteArrayInputStream(file));
    }
}
