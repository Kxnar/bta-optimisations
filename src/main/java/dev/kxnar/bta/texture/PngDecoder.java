package dev.kxnar.bta.texture;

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
 * Decodes PNG images with the library STB, which comes with LWJGL and is several times faster than Java.
 *
 * <p>Java applies colour profiles and has its own rules for grey images and palettes, and it reports damaged
 * files. The pixels have to be the same as BTA's, so everything but plain images with 8 bits per colour is left
 * to Java: then {@link #decode} returns null.
 */
public final class PngDecoder {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static final int MAX_BYTES = 1 << 20, MAX_PIXELS = 1 << 19;

    private static final long SIGNATURE = 0x89504E470D0A1A0AL;
    private static final int RGB = 2, RGBA = 6;
    /** The parts of a PNG file have names of four letters. */
    private static final int HEADER = name("IHDR"), DATA = name("IDAT"), END = name("IEND");
    /** These do not change what Java makes of the image. */
    private static final int[] HARMLESS = {
        name("tEXt"), name("cHRM"), name("bKGD"), name("tIME"), name("pHYs"), name("sRGB"), name("gAMA")
    };

    private PngDecoder() {}

    private static int name(String letters) {
        return letters.charAt(0) << 24 | letters.charAt(1) << 16 | letters.charAt(2) << 8 | letters.charAt(3);
    }

    /** Whether only BTA's own textures are used. Those are known to give the same pixels. */
    public static boolean onlyDefaultPack() {
        var minecraft = Minecraft.getMinecraft();
        if (minecraft == null || minecraft.texturePackList == null) return false;
        var packs = minecraft.texturePackList;
        return packs.getHighestPriorityPack() == packs.getDefaultTexturePack();
    }

    /** Whether Java would decode PNG images itself, so that no mod has added a decoder of its own. */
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
            for (int i = 0; i < argb.length; i++) argb[i] = Integer.rotateRight(pixels.get(i), 8);
            var picture = new Picture(width.get(0), height.get(0), argb);
            if (AUDIT) compareWithJava(png, picture);
            return picture;
        } finally {
            if (rgba != null) STBImage.stbi_image_free(rgba);
            MemoryUtil.memFree(file);
        }
    }

    private static boolean isPlain(byte[] png) {
        if (png.length < 45 || png.length > MAX_BYTES) return false;
        var file = ByteBuffer.wrap(png);
        if (file.getLong(0) != SIGNATURE || file.getInt(8) != 13 || file.getInt(12) != HEADER) return false;
        int width = file.getInt(16), height = file.getInt(20), bits = file.get(24), colours = file.get(25);
        boolean usual = (file.get(26) | file.get(27) | file.get(28)) == 0;
        if (width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS) return false;
        if (bits != 8 || colours != RGB && colours != RGBA || !usual) return false;

        // Each part has its size, its name, its content and a checksum.
        var crc = new CRC32();
        boolean hasData = false;
        for (int at = 8; at + 12 <= png.length; ) {
            int size = file.getInt(at), name = file.getInt(at + 4);
            if (size < 0 || size > png.length - at - 12) return false;
            crc.reset();
            crc.update(png, at + 4, size + 4);
            if ((int) crc.getValue() != file.getInt(at + 8 + size)) return false;
            if (name == END) return hasData && size == 0 && at + 12 == png.length;
            if (name == DATA) hasData = true;
            else if (name == HEADER ? at != 8 : Arrays.stream(HARMLESS).noneMatch(known -> known == name)) return false;
            at += size + 12;
        }
        return false;
    }

    private static void compareWithJava(byte[] png, Picture picture) {
        try {
            var expected = Picture.copyOf(ImageIO.read(new ByteArrayInputStream(png)));
            if (picture.width() != expected.width() || !Arrays.equals(picture.argb(), expected.argb()))
                throw new AssertionError("STB decodes an image differently");
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
