package btaoptimisations.texture;

import btaoptimisations.cache.CacheFile;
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
 * Keeps the images that say which colour grass, leaves, water and sky have at each temperature and humidity, stretched to
 * 256x256 pixels. BTA loads them again whenever a world is opened, and up to 28 of them when the season changes.
 *
 * <p>Those that {@link PngDecoder} cannot decode are slow, so they are also kept for the next session. Any thread may use
 * this.
 */
public final class ColormapCache {
    private static final int SIZE = 256, MAX_TABLES = 64;

    /** By the content of the PNG file. Throws out the one that was not used for the longest time. */
    private static final Map<ByteBuffer, int[]> TABLES = new LinkedHashMap<>(MAX_TABLES, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<ByteBuffer, int[]> eldest) {
            return size() > MAX_TABLES;
        }
    };

    private ColormapCache() {}

    /** Does the same as {@code Colorizers.loadColorData}. Returns null if the pack does not have this image. */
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

    /**
     * Returns null if this has to be done in BTA's way: if {@link PngDecoder} cannot decode the image, or if stretching it
     * is more than repeating each pixel.
     */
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
        // BTA stretches the image by drawing it on a black one, so anything transparent would get darker.
        for (int pixel : argb) if (pixel >>> 24 != 0xFF) return null;
        for (int y = 0; y < SIZE; y++)
            for (int x = 0; x < SIZE; x++) table[y * SIZE + x] = argb[y * height / SIZE * width + x * width / SIZE];
        return table;
    }

    /** Has to make the same calls as {@code Colorizers.loadColorData}. */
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
