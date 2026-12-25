package btaoptimisations.mixin.texture;

import btaoptimisations.texture.AtlasPixelCache;
import btaoptimisations.texture.Picture;
import btaoptimisations.texture.TexturePackArchive;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.util.Arrays;
import net.minecraft.client.render.texture.stitcher.AtlasStitcher;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import net.minecraft.client.render.texture.stitcher.TextureRegistry;
import net.minecraft.client.render.texturepack.TexturePack;
import net.minecraft.client.util.helper.Textures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Puts the images of blocks and items together to an atlas, once for each layer: colours, light and so on. BTA
 * reads all images again for that, and copies them pixel by pixel.
 */
@Mixin(value = AtlasStitcher.class, remap = false)
abstract class AtlasStitchMixin {
    @Shadow
    public Object2IntMap<String> layerDefaultColorMap;

    // ---- Reading an image.

    @Redirect(
            method = "getImage",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/render/texturepack/TexturePack;getResourceAsStream(Ljava/lang/String;)Ljava/io/InputStream;"),
            allow = 1)
    private InputStream opt$open(TexturePack pack, String path) {
        return AtlasPixelCache.open(pack, path);
    }

    @Redirect(
            method = "getImage",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/util/helper/Textures;readImageUnhandled(Ljava/io/InputStream;)Ljava/awt/image/BufferedImage;"),
            allow = 1)
    private BufferedImage opt$read(InputStream stream) throws IOException {
        return AtlasPixelCache.read(stream, Textures::readImageUnhandled);
    }

    /**
     * If there is no image for a layer, BTA makes one that has the same colour everywhere. We fill it at once,
     * and the width of 0 ends BTA's loop over its columns.
     */
    @Redirect(
            method = "getImage",
            at = @At(value = "INVOKE", target = "Ljava/awt/image/BufferedImage;getWidth()I"),
            allow = 1)
    private int opt$fill(BufferedImage image, String layer, IconCoordinate coordinate) {
        int[] pixels = Picture.pixelsOf(image);
        if (pixels == null) return image.getWidth();
        Arrays.fill(pixels, layerDefaultColorMap.getOrDefault((Object) layer, 0xFFFF00FF));
        return 0;
    }

    // ---- Copying it: BTA reads the pixels from the image and puts them into another one of the same size.

    @Redirect(
            method = "init",
            at = @At(value = "INVOKE", target = "Ljava/awt/image/BufferedImage;getRGB(IIII[III)[I"),
            allow = 1)
    private int[] opt$getPixels(
            BufferedImage image, int x, int y, int width, int height, int[] out, int offset, int stride) {
        int[] pixels = Picture.pixelsOf(image);
        if (pixels == null || image.getWidth() != width || image.getHeight() != height)
            return image.getRGB(x, y, width, height, out, offset, stride);
        System.arraycopy(pixels, 0, out, 0, pixels.length);
        return out;
    }

    @Redirect(
            method = "init",
            at = @At(value = "INVOKE", target = "Ljava/awt/image/BufferedImage;setRGB(IIII[III)V"),
            allow = 1)
    private void opt$setPixels(
            BufferedImage image, int x, int y, int width, int height, int[] from, int offset, int stride) {
        int[] pixels = Picture.pixelsOf(image);
        if (pixels == null) image.setRGB(x, y, width, height, from, offset, stride);
        else System.arraycopy(from, 0, pixels, 0, pixels.length);
    }

    // ---- Finding the images.

    /** Opens BTA's archive once for all folders. */
    @Redirect(
            method = "initializeAll",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/render/texture/stitcher/TextureRegistry;getFilesAndSubFiles(Ljava/lang/String;Z)[Ljava/lang/String;"),
            allow = 1)
    private String[] opt$list(String folder, boolean recurse) throws IOException, URISyntaxException {
        try (var archive = TexturePackArchive.begin()) {
            return TextureRegistry.getFilesAndSubFiles(folder, recurse);
        }
    }
}
