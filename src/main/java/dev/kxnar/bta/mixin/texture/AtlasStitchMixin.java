package dev.kxnar.bta.mixin.texture;

import dev.kxnar.bta.texture.AtlasPixelCache;
import dev.kxnar.bta.texture.TexturePackArchive;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.ImageObserver;
import java.awt.image.SinglePixelPackedSampleModel;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.util.Arrays;
import net.minecraft.client.render.texture.stitcher.AtlasStitcher;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import net.minecraft.client.render.texture.stitcher.TextureRegistry;
import net.minecraft.client.render.texturepack.TexturePack;
import net.minecraft.client.render.texturepack.TexturePackDefault;
import net.minecraft.client.util.helper.Textures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = AtlasStitcher.class, remap = false)
abstract class AtlasStitchMixin {
    @Shadow
    public Object2IntMap<String> layerDefaultColorMap;

    @Unique
    private static final InputStream OPT_SESSION_HIT = InputStream.nullInputStream();

    @Unique
    private String opt$defaultPath;

    @Unique
    private int[] opt$atlasPixels;

    @Unique
    private int opt$atlasWidth, opt$atlasHeight;

    @Unique
    private int[] opt$fastRgb;

    @Unique
    private int opt$fastW, opt$fastH;

    // Preserve the original pack and override lookups, including all three retries.
    // For a stock archive, a missing entry does not need a new ZipInputStream, and
    // icons already decoded in preinit() reuse the same session pixels without re-inflating.
    @Redirect(
            method = "getImage",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/render/texturepack/TexturePack;getResourceAsStream(Ljava/lang/String;)Ljava/io/InputStream;"),
            allow = 1)
    private InputStream opt$layer(TexturePack pack, String path) {
        if (pack.getClass() == TexturePackDefault.class && path != null && path.startsWith("/")) {
            if (AtlasPixelCache.hasSessionImage(path)) {
                opt$defaultPath = path;
                return OPT_SESSION_HIT;
            }
            if (!pack.hasFile(path)) {
                opt$defaultPath = null;
                return null;
            }
            opt$defaultPath = path;
            return pack.getResourceAsStream(path);
        }
        opt$defaultPath = null;
        return pack.getResourceAsStream(path);
    }

    @Redirect(
            method = "getImage",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/util/helper/Textures;readImageUnhandled(Ljava/io/InputStream;)Ljava/awt/image/BufferedImage;"),
            allow = 1)
    private BufferedImage opt$pixels(InputStream stream) throws IOException {
        String path = opt$defaultPath;
        opt$defaultPath = null;
        if (stream == OPT_SESSION_HIT && path != null) {
            BufferedImage hit = AtlasPixelCache.getSessionImage(path);
            if (hit != null) return hit;
        }
        return AtlasPixelCache.readPath(path, stream, Textures::readImageUnhandled);
    }

    // Fill fallback solid layer images via Arrays.fill instead of nested x/y setRGB loops.
    @Redirect(
            method = "getImage",
            at = @At(value = "INVOKE", target = "Ljava/awt/image/BufferedImage;getWidth()I"),
            allow = 1)
    private int opt$fillDefaultLayer(BufferedImage image, String layer, IconCoordinate coordinate) {
        if (image.getClass() == BufferedImage.class
                && image.getType() == BufferedImage.TYPE_INT_ARGB
                && image.getRaster().getDataBuffer() instanceof DataBufferInt db) {
            int defaultColor = this.layerDefaultColorMap.getOrDefault((Object) layer, -65281);
            Arrays.fill(db.getData(), defaultColor);
            return 0;
        }
        return image.getWidth();
    }

    @Redirect(
            method = "init",
            at = @At(value = "INVOKE", target = "Ljava/awt/image/BufferedImage;createGraphics()Ljava/awt/Graphics2D;"),
            allow = 1)
    private Graphics2D opt$beginLayer(BufferedImage atlas) {
        if (atlas.getClass() == BufferedImage.class
                && atlas.getType() == BufferedImage.TYPE_INT_ARGB
                && atlas.getRaster().getDataBuffer() instanceof DataBufferInt db) {
            opt$atlasPixels = db.getData();
            opt$atlasWidth = atlas.getWidth();
            opt$atlasHeight = atlas.getHeight();
        } else {
            opt$atlasPixels = null;
        }
        opt$fastRgb = null;
        return atlas.createGraphics();
    }

    @Redirect(method = "init", at = @At(value = "INVOKE", target = "Ljava/awt/Graphics2D;dispose()V"), allow = 1)
    private void opt$endLayer(Graphics2D graphics) {
        opt$atlasPixels = null;
        opt$fastRgb = null;
        graphics.dispose();
    }

    @Redirect(
            method = "init",
            at = @At(value = "INVOKE", target = "Ljava/awt/image/BufferedImage;getRGB(IIII[III)[I"),
            allow = 1)
    private int[] opt$readSub(
            BufferedImage image, int sx, int sy, int width, int height, int[] dst, int off, int scansize) {
        if (sx == 0
                && sy == 0
                && off == 0
                && scansize == width
                && image.getClass() == BufferedImage.class
                && image.getType() == BufferedImage.TYPE_INT_ARGB) {
            var raster = image.getRaster();
            if (raster.getDataBuffer() instanceof DataBufferInt db
                    && db.getNumBanks() == 1
                    && db.getOffset() == 0
                    && raster.getSampleModel() instanceof SinglePixelPackedSampleModel sp
                    && raster.getSampleModelTranslateX() == 0
                    && raster.getSampleModelTranslateY() == 0) {
                int stride = sp.getScanlineStride();
                int[] src = db.getData();
                if (stride == width && src.length >= width * height) {
                    System.arraycopy(src, 0, dst, 0, width * height);
                    return dst;
                }
                if (stride >= width && src.length >= (height - 1) * stride + width) {
                    for (int y = 0; y < height; y++) System.arraycopy(src, y * stride, dst, y * width, width);
                    return dst;
                }
            }
        }
        return image.getRGB(sx, sy, width, height, dst, off, scansize);
    }

    // For opaque/cutout icons (all alpha 0 or 255), SRC_OVER onto blank TYPE_INT_ARGB is
    // bit-identical to writing (px & 0xFF000000) == 0 ? 0 : px directly. Translucent icons
    // (0 < alpha < 255) fall back to Java2D drawImage to match premultiplied rounding exactly.
    @Redirect(
            method = "init",
            at = @At(value = "INVOKE", target = "Ljava/awt/image/BufferedImage;setRGB(IIII[III)V"),
            allow = 1)
    private void opt$stageSub(
            BufferedImage sub, int sx, int sy, int width, int height, int[] rgb, int off, int scansize) {
        if (opt$atlasPixels != null && sx == 0 && sy == 0 && off == 0 && scansize == width) {
            int n = width * height;
            boolean exactDirect = true;
            for (int i = 0; i < n; i++) {
                int a = rgb[i] & 0xFF000000;
                if (a != 0 && a != 0xFF000000) {
                    exactDirect = false;
                    break;
                }
            }
            if (exactDirect) {
                opt$fastRgb = rgb;
                opt$fastW = width;
                opt$fastH = height;
                return;
            }
        }
        opt$fastRgb = null;
        sub.setRGB(sx, sy, width, height, rgb, off, scansize);
    }

    @Redirect(
            method = "init",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Ljava/awt/Graphics2D;drawImage(Ljava/awt/Image;IILjava/awt/image/ImageObserver;)Z"),
            allow = 1)
    private boolean opt$blitSub(Graphics2D graphics, Image img, int x, int y, ImageObserver obs) {
        int[] src = opt$fastRgb;
        int[] dst = opt$atlasPixels;
        if (src != null
                && dst != null
                && x >= 0
                && y >= 0
                && x + opt$fastW <= opt$atlasWidth
                && y + opt$fastH <= opt$atlasHeight) {
            opt$fastRgb = null;
            int width = opt$fastW, height = opt$fastH, aw = opt$atlasWidth;
            for (int row = 0; row < height; row++) {
                int sOff = row * width;
                int dOff = (y + row) * aw + x;
                for (int col = 0; col < width; col++) {
                    int px = src[sOff + col];
                    if ((px >>> 24) != 0) dst[dOff + col] = px;
                }
            }
            return true;
        }
        if (src != null && img instanceof BufferedImage sub) sub.setRGB(0, 0, opt$fastW, opt$fastH, src, 0, opt$fastW);
        opt$fastRgb = null;
        return graphics.drawImage(img, x, y, obs);
    }

    @Redirect(
            method = "initializeAll",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/render/texture/stitcher/TextureRegistry;getFilesAndSubFiles(Ljava/lang/String;Z)[Ljava/lang/String;"),
            allow = 1)
    private String[] opt$walk(String folder, boolean recurse) throws IOException, URISyntaxException {
        try (AutoCloseable ignored = TexturePackArchive.join()) {
            return TextureRegistry.getFilesAndSubFiles(folder, recurse);
        } catch (IOException | URISyntaxException | RuntimeException e) {
            throw e;
        } catch (Exception impossible) {
            throw new IOException(impossible);
        }
    }
}
