package btaoptimisations.texture;

import btaoptimisations.cache.CacheFile;
import btaoptimisations.startup.Audit;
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
 * Keeps the decoded images of blocks and items for the next session. BTA puts them together to an atlas at startup and when
 * the texture pack changes. There are about two thousand, and BTA opens and decodes most of them twice.
 *
 * <p>An image is found by the content of its PNG file. So if a file changes, it is decoded again.
 */
public final class AtlasPixelCache {
    /** Larger images are decoded each time. There are only a few, and they would fill the cache. */
    private static final int MAX_PNG_BYTES = 128 << 10, MAX_PIXELS = 256 * 1024;
    /** What {@link CacheFile.Kind#ATLAS} allows for all of them together. */
    private static final int MAX_CACHE_BYTES = 16 << 20;

    /** Set while this thread reads the images for an atlas. */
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
    /** What was in the file, and what was needed since {@link #begin}. */
    private final Map<Source, Picture> saved = new HashMap<>(), used = new LinkedHashMap<>();

    private final Map<String, Picture> byPath = new HashMap<>();
    /** How large the file with {@link #used} will be. It begins with the number of images, which is an int. */
    private int usedBytes = Integer.BYTES;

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

    /** Returns the cache for making an atlas, or null if a mod decodes images in its own way. */
    public static AtlasPixelCache begin() {
        var ready = preloaded;
        preloaded = null;
        if (!PngDecoder.onlyJavaDecodes()) return null;
        return ready != null
                ? ready.join()
                : new AtlasPixelCache(FabricLoader.getInstance().getGameDir());
    }

    /** Runs something that reads images, and has it use this cache. */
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
        boolean isFromDefaultPack = pack.getClass() == TexturePackDefault.class && path.startsWith("/");
        if (isFromDefaultPack) {
            if (cache.byPath.containsKey(path)) return new ImageStream(InputStream.nullInputStream(), path);
            // Most blocks only have a few of the images that BTA looks for, and hasFile is faster than an exception.
            if (!pack.hasFile(path)) return null;
        }
        var stream = pack.getResourceAsStream(path);
        // Only for streams of Java itself. That of a mod may do more than read a file.
        boolean isPlain = stream != null && stream.getClass().getClassLoader() == null;
        return isPlain ? new ImageStream(stream, isFromDefaultPack ? path : null) : stream;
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
        if (Audit.ON && picture != null) compare(picture, original.read(new ByteArrayInputStream(png)));
        if (picture == null && useStb) picture = PngDecoder.decode(png);
        if (picture == null) {
            var image = original.read(new ByteArrayInputStream(png));
            if (image == null) return null;
            picture = Picture.copyOf(image);
        }
        if (png.length <= MAX_PNG_BYTES && picture.argb().length <= MAX_PIXELS) {
            if (path != null) byPath.put(path, picture);
            remember(source, picture);
        }
        return picture.toImage();
    }

    private void remember(Source source, Picture picture) {
        int sizes = 3 * Integer.BYTES;
        int bytes = sizes + source.png.length + picture.argb().length * 4;
        if (usedBytes + bytes > MAX_CACHE_BYTES) return;
        if (used.putIfAbsent(source, picture) == null) usedBytes += bytes;
    }

    private static void compare(Picture picture, BufferedImage image) {
        Audit.check(
                "saved pictures",
                Arrays.equals(picture.argb(), Picture.copyOf(image).argb()));
    }

    // ---- The format of the file: the number of images, and for each the length of the PNG file, the width, the
    // height, the PNG file itself and the pixels.

    /** To be called when the atlas is done. Writes the file, unless something went wrong or nothing is new. */
    public void finish(boolean success) {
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
