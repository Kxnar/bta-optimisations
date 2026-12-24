package dev.kxnar.bta.mixin;

import dev.kxnar.bta.*;
import java.awt.image.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import javax.imageio.ImageIO;
import net.fabricmc.loader.api.FabricLoader;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(targets = "net.minecraft.client.gui.MainMenuBackground$BackgroundListEntry", remap = false)
abstract class BackgroundMixin {
    @Unique
    private static final Map<PreparedFile.SourceKey, int[]> opt$mem =
            Collections.synchronizedMap(new LinkedHashMap<>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<PreparedFile.SourceKey, int[]> e) {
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
        if (stream == null || stream.getClass().getClassLoader() != null || !AtlasPixels.supported())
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
        var memKey = new PreparedFile.SourceKey(source);
        if (MenuPixels.active()) {
            byte[] cachedRgba = MenuPixels.getMem(memKey);
            if (cachedRgba != null) {
                MenuPixels.setCached(cachedRgba, source);
                return MenuPixels.SENTINEL;
            }
            var cache = new PreparedFile(FabricLoader.getInstance().getGameDir(), false, "rgba1024x512", source);
            byte[] diskRgba = cache.read();
            if (diskRgba != null && diskRgba.length == MenuPixels.BYTES) {
                MenuPixels.putMem(memKey, diskRgba);
                MenuPixels.setCached(diskRgba, source);
                return MenuPixels.SENTINEL;
            }
            if (PngFast.defaultPack()) {
                int[] wh = new int[2];
                ByteBuffer direct = PngFast.decodeDirectRgba(source, wh);
                if (direct != null) {
                    if (wh[0] == MenuPixels.WIDTH && wh[1] == MenuPixels.HEIGHT) {
                        MenuPixels.setDirect(direct, source, memKey, cache);
                        return MenuPixels.SENTINEL;
                    }
                    PngFast.freeRgba(direct);
                }
            }
            var decoded = ImageIO.read(in);
            if (decoded == null || decoded.getWidth() != MenuPixels.WIDTH || decoded.getHeight() != MenuPixels.HEIGHT)
                return decoded;
            ByteBuffer raw = ByteBuffer.allocate(MenuPixels.BYTES);
            Pixels.write(decoded, raw);
            byte[] rgba = raw.array();
            MenuPixels.putMem(memKey, rgba);
            cache.writeAsync(rgba);
            MenuPixels.setCached(rgba, source);
            return MenuPixels.SENTINEL;
        }
        boolean audit = Boolean.getBoolean("btaopt.audit");
        int[] cached = opt$mem.get(memKey);
        var image = new BufferedImage(1024, 512, BufferedImage.TYPE_INT_ARGB);
        int[] argb = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        if (cached != null) {
            System.arraycopy(cached, 0, argb, 0, argb.length);
        } else {
            var cache = new PreparedFile(FabricLoader.getInstance().getGameDir(), false, "argb1024x512", source);
            byte[] bytes = cache.read();
            if (bytes != null && bytes.length == 2097152) {
                ByteBuffer.wrap(bytes).asIntBuffer().get(argb);
            } else {
                PngFast.Image fast = PngFast.defaultPack() ? PngFast.decode(source) : null;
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
