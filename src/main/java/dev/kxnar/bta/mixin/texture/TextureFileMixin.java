package dev.kxnar.bta.mixin.texture;

import dev.kxnar.bta.texture.PngDecoder;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.SequenceInputStream;
import net.minecraft.client.render.texture.TextureFile;
import net.minecraft.client.render.texturepack.TexturePack;
import net.minecraft.client.render.texturepack.TexturePackDefault;
import net.minecraft.client.util.helper.Textures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Accelerates TextureFile.initFileTex on the default texture pack via O(1) .mcmeta
 * existence checks and exact LWJGL STB PNG decoding (bit-identical to ImageIO for
 * verified 8-bit non-interlaced RGB/RGBA PNGs, falling back cleanly to Textures.readImage).
 */
@Mixin(value = TextureFile.class, remap = false)
abstract class TextureFileMixin {
    private static final int MAX_PNG = 1 << 20;

    @Redirect(
            method = "initFileTex",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/render/texturepack/TexturePack;getResourceAsStream(Ljava/lang/String;)Ljava/io/InputStream;"),
            require = 3,
            allow = 3)
    private InputStream opt$stream(TexturePack pack, String path) {
        if (pack.getClass() == TexturePackDefault.class
                && path != null
                && path.startsWith("/")
                && !pack.hasFile(path)) {
            return null;
        }
        return pack.getResourceAsStream(path);
    }

    @Redirect(
            method = "initFileTex",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/util/helper/Textures;readImage(Ljava/io/InputStream;)Ljava/awt/image/BufferedImage;"),
            allow = 1)
    private BufferedImage opt$decode(InputStream stream) {
        if (stream == null || !PngDecoder.defaultPack() || stream.getClass().getClassLoader() != null) {
            return Textures.readImage(stream);
        }
        try {
            byte[] raw = stream.readNBytes(MAX_PNG + 1);
            if (raw.length <= MAX_PNG) {
                PngDecoder.Image fast = PngDecoder.decode(raw);
                if (fast != null) {
                    try {
                        stream.close();
                    } catch (Exception ignored) {
                    }
                    return fast.toBufferedImage();
                }
                try {
                    stream.close();
                } catch (Exception ignored) {
                }
                return Textures.readImage(new ByteArrayInputStream(raw));
            }
            return Textures.readImage(new SequenceInputStream(new ByteArrayInputStream(raw), stream));
        } catch (Exception fallback) {
            try {
                stream.close();
            } catch (Exception ignored) {
            }
            return null;
        }
    }
}
