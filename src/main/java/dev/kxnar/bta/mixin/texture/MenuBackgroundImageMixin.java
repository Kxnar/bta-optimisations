package dev.kxnar.bta.mixin.texture;

import dev.kxnar.bta.cache.CacheFile;
import dev.kxnar.bta.texture.AtlasPixelCache;
import dev.kxnar.bta.texture.MenuBackgroundPixels;
import dev.kxnar.bta.texture.PixelCopy;
import dev.kxnar.bta.texture.PngDecoder;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import net.fabricmc.loader.api.FabricLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(targets = "net.minecraft.client.gui.MainMenuBackground$BackgroundListEntry", remap = false)
abstract class MenuBackgroundImageMixin {
    @Unique
    private static final Map<CacheFile.SourceKey, int[]> opt$mem =
            Collections.synchronizedMap(new LinkedHashMap<>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<CacheFile.SourceKey, int[]> entry) {
                    return size() > 6;
                }
            });

    // RNG, pack selection, texture allocation, GL lifetime and fade timer remain in the menu.
    @Redirect(
            method = "loadBackgroundImage",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Ljavax/imageio/ImageIO;read(Ljava/io/InputStream;)Ljava/awt/image/BufferedImage;"),
            allow = 1)
    private BufferedImage opt$image(InputStream stream) throws IOException {
        if (stream == null || stream.getClass().getClassLoader() != null || !AtlasPixelCache.supported())
            return ImageIO.read(stream);
        var in = new BufferedInputStream(stream);
        in.mark(1048577);
        byte[] source = in.readNBytes(1048577);
        in.reset();
        var header = ByteBuffer.wrap(source);
        if (source.length < 24
                || source.length > 1048576
                || header.getLong() != 0x89504e470d0a1a0aL
                || header.getInt(16) != 1024
                || header.getInt(20) != 512) return ImageIO.read(in);
        var memKey = new CacheFile.SourceKey(source);
        if (MenuBackgroundPixels.active()) {
            byte[] cachedRgba = MenuBackgroundPixels.getMem(memKey);
            if (cachedRgba != null) {
                MenuBackgroundPixels.setCached(cachedRgba, source);
                return MenuBackgroundPixels.SENTINEL;
            }
            var cache = new CacheFile(FabricLoader.getInstance().getGameDir(), false, "rgba1024x512", source);
            byte[] diskRgba = cache.read();
            if (diskRgba != null && diskRgba.length == MenuBackgroundPixels.BYTES) {
                MenuBackgroundPixels.putMem(memKey, diskRgba);
                MenuBackgroundPixels.setCached(diskRgba, source);
                return MenuBackgroundPixels.SENTINEL;
            }
            if (PngDecoder.defaultPack()) {
                int[] wh = new int[2];
                ByteBuffer direct = PngDecoder.decodeDirectRgba(source, wh);
                if (direct != null) {
                    if (wh[0] == MenuBackgroundPixels.WIDTH && wh[1] == MenuBackgroundPixels.HEIGHT) {
                        MenuBackgroundPixels.setDirect(direct, source, memKey, cache);
                        return MenuBackgroundPixels.SENTINEL;
                    }
                    PngDecoder.freeRgba(direct);
                }
            }
            var decoded = ImageIO.read(in);
            if (decoded == null
                    || decoded.getWidth() != MenuBackgroundPixels.WIDTH
                    || decoded.getHeight() != MenuBackgroundPixels.HEIGHT) return decoded;
            ByteBuffer raw = ByteBuffer.allocate(MenuBackgroundPixels.BYTES);
            PixelCopy.write(decoded, raw);
            byte[] rgba = raw.array();
            MenuBackgroundPixels.putMem(memKey, rgba);
            cache.writeAsync(rgba);
            MenuBackgroundPixels.setCached(rgba, source);
            return MenuBackgroundPixels.SENTINEL;
        }
        boolean audit = Boolean.getBoolean("btaopt.audit");
        int[] cached = opt$mem.get(memKey);
        var image = new BufferedImage(1024, 512, BufferedImage.TYPE_INT_ARGB);
        int[] argb = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        if (cached != null) {
            System.arraycopy(cached, 0, argb, 0, argb.length);
        } else {
            var cache = new CacheFile(FabricLoader.getInstance().getGameDir(), false, "argb1024x512", source);
            byte[] bytes = cache.read();
            if (bytes != null && bytes.length == 2097152) {
                ByteBuffer.wrap(bytes).asIntBuffer().get(argb);
            } else {
                PngDecoder.Image fast = PngDecoder.defaultPack() ? PngDecoder.decode(source) : null;
                if (fast != null) System.arraycopy(fast.argb(), 0, argb, 0, argb.length);
                else {
                    var decoded = ImageIO.read(in);
                    if (decoded == null || decoded.getWidth() != 1024 || decoded.getHeight() != 512) return decoded;
                    decoded.getRGB(0, 0, 1024, 512, argb, 0, 1024);
                }
                var raw = ByteBuffer.allocate(2097152);
                raw.asIntBuffer().put(argb);
                cache.writeAsync(raw.array());
            }
            opt$mem.put(memKey, argb.clone());
        }
        if (audit) {
            var decoded = ImageIO.read(new ByteArrayInputStream(source));
            if (decoded == null || !Arrays.equals(argb, decoded.getRGB(0, 0, 1024, 512, null, 0, 1024)))
                throw new AssertionError("menu pixel mismatch");
            System.out.println("AUDIT prepared background");
        }
        return image;
    }
}
