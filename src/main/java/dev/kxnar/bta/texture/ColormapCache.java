package dev.kxnar.bta.texture;

import dev.kxnar.bta.cache.CacheFile;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import net.minecraft.client.render.colorizer.ColorMap;
import net.minecraft.client.render.texturepack.TexturePack;

/**
 * The colours of grass, leaves, water and sky by temperature and humidity. Each is an image that is stretched to
 * 256 x 256 pixels. BTA loads them all again whenever a world is opened, and up to 28 of them each time the
 * colours of the season change.
 *
 * <p>We remember them for the session. The few that {@link PngDecoder} cannot decode are also kept on disk.
 */
public final class ColormapCache {
    private static final int SIZE = 256, MOST = 64;

    /** By the content of the PNG file. The least recently used are forgotten. */
    private static final Map<ByteBuffer, int[]> TABLES = new LinkedHashMap<>(MOST, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<ByteBuffer, int[]> eldest) {
            return size() > MOST;
        }
    };

    private ColormapCache() {}

    /** In place of {@code Colorizers.loadColorData}. Null if the pack does not have it. */
    public static ColorMap load(TexturePack pack, String path) {
        try (var stream = pack.getResourceAsStream(path)) {
            if (stream == null) return null;
            byte[] png = stream.readAllBytes();
            int[] table;
            synchronized (TABLES) {
                table = TABLES.get(ByteBuffer.wrap(png));
                if (table == null) TABLES.put(ByteBuffer.wrap(png), table = prepare(png));
            }
            var result = new ColorMap();
            System.arraycopy(table, 0, result.buffer, 0, table.length);
            return result;
        } catch (Exception e) {
            throw new RuntimeException("Loading colormap: '" + path + "'", e);
        }
    }

    private static int[] prepare(byte[] png) throws IOException {
        int[] table = decodeQuickly(png);
        if (table != null) return table;
        var file = new CacheFile(CacheFile.Kind.COLOURS, "colours-1", png);
        byte[] saved = file.read();
        table = new int[SIZE * SIZE];
        if (saved != null) ByteBuffer.wrap(saved).asIntBuffer().get(table);
        else {
            table = decodeLikeBta(png);
            var bytes = ByteBuffer.allocate(table.length * 4);
            bytes.asIntBuffer().put(table);
            file.writeAsync(bytes.array());
        }
        return table;
    }

    /** Null if this is not simply a matter of repeating the pixels of an image that {@link PngDecoder} can decode. */
    static int[] decodeQuickly(byte[] png) {
        var picture = PngDecoder.decode(png);
        if (picture == null) return null;
        int width = picture.width(), height = picture.height();
        int[] argb = picture.argb(), table = new int[SIZE * SIZE];
        if (width == SIZE && height == SIZE) return argb;
        if (width == 1 && height == 1) {
            Arrays.fill(table, argb[0]);
            return table;
        }
        if (width > SIZE || height > SIZE || SIZE % width != 0 || SIZE % height != 0) return null;
        // Java draws it on a black image without alpha, which only leaves opaque pixels as they are.
        for (int pixel : argb) if (pixel >>> 24 != 0xFF) return null;
        for (int y = 0; y < SIZE; y++)
            for (int x = 0; x < SIZE; x++) table[y * SIZE + x] = argb[y * height / SIZE * width + x * width / SIZE];
        return table;
    }

    /** With the same calls as {@code Colorizers.loadColorData}. */
    static int[] decodeLikeBta(byte[] png) throws IOException {
        var image = ImageIO.read(new ByteArrayInputStream(png));
        int[] table = new int[SIZE * SIZE];
        if (image.getWidth() == 1 && image.getHeight() == 1) {
            Arrays.fill(table, image.getRGB(0, 0));
            return table;
        }
        if (image.getWidth() != SIZE || image.getHeight() != SIZE) {
            var stretched = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
            var graphics = stretched.getGraphics();
            graphics.drawImage(image, 0, 0, SIZE, SIZE, null);
            graphics.dispose();
            image = stretched;
        }
        return image.getRGB(0, 0, SIZE, SIZE, table, 0, SIZE);
    }
}
