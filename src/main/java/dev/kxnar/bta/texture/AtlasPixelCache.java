package dev.kxnar.bta.texture;

import dev.kxnar.bta.cache.CacheFile;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.render.texturepack.TexturePack;
import net.minecraft.client.render.texturepack.TexturePackDefault;

/**
 * The images of blocks and items, which BTA puts together to an atlas at startup and when the texture pack
 * changes. There are some two thousand, and BTA opens and decodes most of them twice. We do it once, and keep the
 * pixels for the next session.
 *
 * <p>They are found by the content of the PNG file. So a changed image is decoded again, wherever it comes from.
 */
public final class AtlasPixelCache {
    /** Larger ones are decoded each time. There are only a few, and they would fill the file. */
    private static final int MAX_FILE = 128 << 10, MAX_PIXELS = 256 * 1024;
    /** For all of them together, which is what {@link CacheFile.Kind#ATLAS} allows. */
    private static final int MAX_BYTES = 16 << 20;

    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");

    /** The cache for the reload that is going on. */
    private static final ThreadLocal<AtlasPixelCache> CURRENT = new ThreadLocal<>();

    private static CompletableFuture<AtlasPixelCache> preloaded;

    /** Decodes an image and closes the stream, like {@code Textures.readImageUnhandled}. */
    public interface Decoder {
        BufferedImage read(InputStream stream) throws IOException;
    }

    /** The content of a PNG file. */
    private record Source(byte[] png) {
        @Override
        public int hashCode() {
            return Arrays.hashCode(png);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Source source && Arrays.equals(png, source.png);
        }
    }

    /** A stream from {@link #open}. */
    private static final class ImageStream extends FilterInputStream {
        /** Where the image is in BTA's own textures, or null if it is from another pack. */
        final String path;

        ImageStream(InputStream stream, String path) {
            super(stream);
            this.path = path;
        }
    }

    private final CacheFile file;
    /** What the last session left, and what was needed in this reload. */
    private final Map<Source, Picture> saved = new HashMap<>(), used = new LinkedHashMap<>();

    private final Map<String, Picture> byPath = new HashMap<>();
    private int usedBytes = 4;

    public AtlasPixelCache(Path game) {
        file = new CacheFile(game, CacheFile.Kind.ATLAS, "atlas-2", new byte[0]);
        byte[] content = file.read();
        if (content != null) load(ByteBuffer.wrap(content));
    }

    /** Reads the file in the background while the game starts. */
    public static void preload() {
        Path game = FabricLoader.getInstance().getGameDir();
        preloaded = CompletableFuture.supplyAsync(() -> new AtlasPixelCache(game));
    }

    /** The cache for a reload, or null if there can be none. */
    public static AtlasPixelCache begin() {
        var ready = preloaded;
        preloaded = null;
        if (!PngDecoder.onlyJavaDecodes()) return null;
        return ready != null
                ? ready.join()
                : new AtlasPixelCache(FabricLoader.getInstance().getGameDir());
    }

    /** Uses this cache for all images that this part of the reload reads. */
    public void during(Runnable part) {
        CURRENT.set(this);
        try {
            part.run();
        } finally {
            CURRENT.remove();
        }
    }

    // ---- In place of BTA's calls.

    /** For {@code pack.getResourceAsStream}. */
    public static InputStream open(TexturePack pack, String path) {
        var cache = CURRENT.get();
        if (cache == null) return pack.getResourceAsStream(path);
        boolean ours = pack.getClass() == TexturePackDefault.class && path.startsWith("/");
        if (ours) {
            if (cache.byPath.containsKey(path)) return new ImageStream(InputStream.nullInputStream(), path);
            // Most blocks have no picture for the other layers of the atlas, and asking is faster than trying.
            if (!pack.hasFile(path)) return null;
        }
        var stream = pack.getResourceAsStream(path);
        // The stream of a mod may do more than give us the file.
        boolean plain = stream != null && stream.getClass().getClassLoader() == null;
        return plain ? new ImageStream(stream, ours ? path : null) : stream;
    }

    /** For {@code Textures.readImageUnhandled}. */
    public static BufferedImage read(InputStream stream, Decoder original) throws IOException {
        var cache = CURRENT.get();
        if (cache == null || !(stream instanceof ImageStream image)) return original.read(stream);
        return cache.read(stream, image.path, PngDecoder.onlyDefaultPack(), original);
    }

    BufferedImage read(InputStream stream, String path, boolean useStb, Decoder original) throws IOException {
        var known = path == null ? null : byPath.get(path);
        if (known != null) {
            stream.close();
            return known.toImage();
        }
        byte[] png;
        try (stream) {
            png = stream.readAllBytes();
        }
        var source = new Source(png);
        var picture = used.get(source);
        if (picture == null) picture = saved.get(source);
        if (AUDIT && picture != null) compare(picture, original.read(new ByteArrayInputStream(png)));
        if (picture == null && useStb) picture = PngDecoder.decode(png);
        if (picture == null) {
            var image = original.read(new ByteArrayInputStream(png));
            if (image == null) return null;
            picture = Picture.copyOf(image);
        }
        if (png.length <= MAX_FILE && picture.argb().length <= MAX_PIXELS) {
            if (path != null) byPath.put(path, picture);
            remember(source, picture);
        }
        return picture.toImage();
    }

    private void remember(Source source, Picture picture) {
        int bytes = 12 + source.png.length + picture.argb().length * 4;
        if (usedBytes + bytes > MAX_BYTES) return;
        if (used.putIfAbsent(source, picture) == null) usedBytes += bytes;
    }

    private static void compare(Picture picture, BufferedImage image) {
        if (!Arrays.equals(picture.argb(), Picture.copyOf(image).argb()))
            throw new AssertionError("cached image differs");
    }

    // ---- The file: how many there are, then for each the two sizes, the PNG file and the pixels.

    /** The reload is done. Keeps what it needed for the next session, unless something went wrong. */
    public void finish(boolean success) {
        if (AUDIT) System.out.println("AUDIT atlas images=" + used.size() + " from disk=" + saved.size());
        if (!success || used.keySet().equals(saved.keySet())) return;
        var out = ByteBuffer.allocate(usedBytes);
        out.putInt(used.size());
        used.forEach((source, picture) -> {
            out.putInt(source.png.length).putInt(picture.width()).putInt(picture.height());
            out.put(source.png);
            for (int pixel : picture.argb()) out.putInt(pixel);
        });
        file.writeAsync(out.array());
    }

    private void load(ByteBuffer in) {
        for (int count = in.getInt(); count > 0; count--) {
            byte[] png = new byte[in.getInt()];
            int width = in.getInt(), height = in.getInt();
            in.get(png);
            int[] argb = new int[width * height];
            in.asIntBuffer().get(argb);
            in.position(in.position() + argb.length * 4);
            saved.put(new Source(png), new Picture(width, height, argb));
        }
    }
}
