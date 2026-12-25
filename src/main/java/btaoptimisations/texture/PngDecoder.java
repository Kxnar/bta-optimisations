package btaoptimisations.texture;

import btaoptimisations.startup.Audit;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * Decodes PNG images with STB, which comes with LWJGL and is several times faster than Java.
 *
 * <p>The pixels have to be the same as in BTA, and that uses Java. Java applies colour profiles, has its own rules for grey
 * images and palettes, and reports damaged files. So this only decodes ordinary images with 8 bits per colour. For
 * everything else {@link #decode} returns null, and Java has to do it.
 *
 * <p>The format of the file is explained at https://www.w3.org/TR/png/.
 */
public final class PngDecoder {
    private static final int MAX_BYTES = 1 << 20, MAX_PIXELS = 1 << 19;

    /** The first eight bytes of every PNG file. */
    private static final long SIGNATURE = 0x89504E470D0A1A0AL;

    private static final int HEADER_LENGTH = 13;
    /** The signature, the header and an end, without any data. */
    private static final int SMALLEST_FILE = 8 + 12 + HEADER_LENGTH + 12;
    /** Values for the type of colours. */
    private static final int RGB = 2, RGBA = 6;
    /** After the signature, a file consists of chunks, and each has a name of four letters. */
    private static final int HEADER = name("IHDR"), DATA = name("IDAT"), END = name("IEND");
    /** Java does not change the pixels because of these. */
    private static final int[] HARMLESS = {
        name("tEXt"), name("cHRM"), name("bKGD"), name("tIME"), name("pHYs"), name("sRGB"), name("gAMA")
    };

    private PngDecoder() {}

    /** Four letters as the int that one gets by reading these four bytes at once. */
    private static int name(String letters) {
        return letters.charAt(0) << 24 | letters.charAt(1) << 16 | letters.charAt(2) << 8 | letters.charAt(3);
    }

    /** Whether only BTA's own textures are used. For all of those we know that the pixels are the same. */
    public static boolean onlyDefaultPack() {
        var minecraft = Minecraft.getMinecraft();
        if (minecraft == null || minecraft.texturePackList == null) return false;
        var packs = minecraft.texturePackList;
        return packs.getHighestPriorityPack() == packs.getDefaultTexturePack();
    }

    /** Whether Java's own decoder is the only one, so that no mod has added another. */
    public static boolean onlyJavaDecodes() {
        var decoders = ImageIO.getImageReadersByFormatName("PNG");
        if (!decoders.hasNext()) return false;
        var first = decoders.next();
        try {
            return first.getClass().getName().equals("com.sun.imageio.plugins.png.PNGImageReader")
                    && !decoders.hasNext();
        } finally {
            first.dispose();
        }
    }

    /** The image, or null if Java has to decode it. */
    public static Picture decode(byte[] png) {
        if (!isPlain(png)) return null;
        ByteBuffer file = MemoryUtil.memAlloc(png.length);
        ByteBuffer rgba = null;
        try (var stack = MemoryStack.stackPush()) {
            var width = stack.mallocInt(1);
            var height = stack.mallocInt(1);
            rgba = STBImage.stbi_load_from_memory(file.put(png).flip(), width, height, stack.mallocInt(1), 4);
            if (rgba == null) return null;
            int[] argb = new int[width.get(0) * height.get(0)];
            var pixels = rgba.order(ByteOrder.BIG_ENDIAN).asIntBuffer();
            // 0xRRGGBBAA to 0xAARRGGBB, the opposite of Picture.writeRgba.
            for (int i = 0; i < argb.length; i++) argb[i] = Integer.rotateRight(pixels.get(i), 8);
            var picture = new Picture(width.get(0), height.get(0), argb);
            if (Audit.ON) compareWithJava(png, picture);
            return picture;
        } finally {
            if (rgba != null) STBImage.stbi_image_free(rgba);
            MemoryUtil.memFree(file);
        }
    }

    private static boolean isPlain(byte[] png) {
        if (png.length < SMALLEST_FILE || png.length > MAX_BYTES) return false;
        var file = ByteBuffer.wrap(png);
        if (file.getLong(0) != SIGNATURE || file.getInt(8) != HEADER_LENGTH || file.getInt(12) != HEADER) return false;
        int width = file.getInt(16), height = file.getInt(20), bits = file.get(24), colours = file.get(25);
        boolean isUsualMethod = (file.get(26) | file.get(27) | file.get(28)) == 0;
        if (width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS) return false;
        if (bits != 8 || colours != RGB && colours != RGBA || !isUsualMethod) return false;

        // Each chunk has its length, its name, its content and a checksum. The other three have four bytes each.
        var crc = new CRC32();
        boolean hasData = false;
        for (int chunk = 8; chunk + 12 <= png.length; ) {
            int length = file.getInt(chunk), name = file.getInt(chunk + 4);
            if (length < 0 || length > png.length - chunk - 12) return false;
            crc.reset();
            crc.update(png, chunk + 4, length + 4);
            if ((int) crc.getValue() != file.getInt(chunk + 8 + length)) return false;
            if (name == END) return hasData && length == 0 && chunk + 12 == png.length;
            if (name == DATA) hasData = true;
            else if (name == HEADER ? chunk != 8 : Arrays.stream(HARMLESS).noneMatch(known -> known == name))
                return false;
            chunk += length + 12;
        }
        return false;
    }

    private static void compareWithJava(byte[] png, Picture picture) {
        try {
            var expected = Picture.copyOf(ImageIO.read(new ByteArrayInputStream(png)));
            Audit.check(
                    "decoded pictures",
                    picture.width() == expected.width() && Arrays.equals(picture.argb(), expected.argb()));
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
