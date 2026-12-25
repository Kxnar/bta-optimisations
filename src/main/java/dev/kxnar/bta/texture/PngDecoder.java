package dev.kxnar.bta.texture;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;

/**
 * Exact LWJGL STBImage PNG decoder for standard non-interlaced 8-bit RGB, RGBA
 * PNGs. Grayscale and unusual headers fall back to ImageIO so gamma
 * and color-space transforms stay bit-identical to Java.
 */
public final class PngDecoder {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private static final int MAX_DIRECT = 1 << 20;
    private static final int MAX_PIXELS = 1 << 19;
    private static final ThreadLocal<ByteBuffer> SCRATCH = new ThreadLocal<>();

    public record Image(int width, int height, int[] argb) {
        public BufferedImage toBufferedImage() {
            var out = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            System.arraycopy(argb, 0, ((DataBufferInt) out.getRaster().getDataBuffer()).getData(), 0, argb.length);
            return out;
        }
    }

    private PngDecoder() {}

    public static boolean defaultPack() {
        var minecraft = Minecraft.getMinecraft();
        return minecraft != null
                && minecraft.texturePackList != null
                && minecraft.texturePackList.getHighestPriorityPack()
                        == minecraft.texturePackList.getDefaultTexturePack();
    }

    /** Restrict the native path to ordinary built-in textures. Preserve ImageIO error
     * handling on damaged input, unknown chunk types, nonstandard metadata or palettes. */
    static boolean supported(byte[] png) {
        if (png == null
                || png.length < 45
                || png.length > MAX_DIRECT
                || beInt(png, 0) != 0x89504e47
                || beInt(png, 4) != 0x0d0a1a0a
                || beInt(png, 8) != 13
                || beInt(png, 12) != 0x49484452) return false;
        int width = beInt(png, 16), height = beInt(png, 20);
        if (width <= 0
                || height <= 0
                || (long) width * height > MAX_PIXELS
                || png[24] != 8
                || (png[25] != 2 && png[25] != 6)
                || (png[26] | png[27] | png[28]) != 0) return false;
        CRC32 crc = new CRC32();
        boolean data = false;
        for (int pos = 8; pos + 12 <= png.length; ) {
            int size = beInt(png, pos);
            if (size < 0 || size > png.length - pos - 12) return false;
            crc.reset();
            crc.update(png, pos + 4, size + 4);
            if ((int) crc.getValue() != beInt(png, pos + 8 + size)) return false;
            switch (beInt(png, pos + 4)) {
                case 0x49484452 -> {
                    if (pos != 8) return false;
                } // IHDR
                case 0x49444154 -> data = true; // IDAT
                case 0x49454e44 -> {
                    return data && size == 0 && pos + 12 == png.length;
                } // IEND
                case 0x74455874, 0x6348524d, 0x624b4744, 0x74494d45, 0x70485973, 0x73524742, 0x67414d41 -> {}
                default -> {
                    return false;
                }
            }
            pos += size + 12;
        }
        return false;
    }

    private static int beInt(byte[] bytes, int o) {
        return ((bytes[o] & 255) << 24)
                | ((bytes[o + 1] & 255) << 16)
                | ((bytes[o + 2] & 255) << 8)
                | (bytes[o + 3] & 255);
    }

    private static ByteBuffer direct(int needed) {
        ByteBuffer buf = SCRATCH.get();
        if (buf == null || buf.capacity() < needed) {
            int cap = Math.min(MAX_DIRECT, Math.max(needed, 65536));
            buf = ByteBuffer.allocateDirect(cap);
            SCRATCH.set(buf);
        }
        buf.clear();
        return buf;
    }

    /** Decode verified PNG bytes directly into an STB-owned RGBA ByteBuffer (caller MUST call freeRgba). */
    public static ByteBuffer decodeDirectRgba(byte[] png, int[] wh) {
        if (!supported(png)) return null;
        int expectedW = beInt(png, 16), expectedH = beInt(png, 20);
        ByteBuffer input = direct(png.length);
        input.put(png).flip();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pw = stack.mallocInt(1), ph = stack.mallocInt(1), pc = stack.mallocInt(1);
            ByteBuffer rgba = STBImage.stbi_load_from_memory(input, pw, ph, pc, 4);
            if (rgba == null) return null;
            int width = pw.get(0), height = ph.get(0);
            if (width != expectedW || height != expectedH) {
                STBImage.stbi_image_free(rgba);
                return null;
            }
            wh[0] = width;
            wh[1] = height;
            return rgba;
        } catch (RuntimeException | UnsatisfiedLinkError fallback) {
            return null;
        }
    }

    public static void freeRgba(ByteBuffer rgba) {
        if (rgba != null) {
            rgba.clear();
            STBImage.stbi_image_free(rgba);
        }
    }

    /** Decode verified PNG bytes into ARGB pixels, or return null to fall back to ImageIO. */
    public static Image decode(byte[] png) {
        if (!supported(png)) return null;
        int expectedW = beInt(png, 16), expectedH = beInt(png, 20);
        ByteBuffer input = direct(png.length);
        input.put(png).flip();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pw = stack.mallocInt(1), ph = stack.mallocInt(1), pc = stack.mallocInt(1);
            ByteBuffer rgba = STBImage.stbi_load_from_memory(input, pw, ph, pc, 4);
            if (rgba == null) return null;
            try {
                int width = pw.get(0), height = ph.get(0);
                if (width != expectedW || height != expectedH) return null;
                int count = width * height;
                int[] argb = new int[count];
                // STB outputs bytes [R, G, B, A]; reading BIG_ENDIAN int gives 0xRRGGBBAA -> rotateRight(8) =
                // 0xAARRGGBB.
                IntBuffer ints = rgba.order(ByteOrder.BIG_ENDIAN).asIntBuffer();
                for (int i = 0; i < count; i++) argb[i] = Integer.rotateRight(ints.get(i), 8);
                if (AUDIT) {
                    var ref = ImageIO.read(new ByteArrayInputStream(png));
                    if (ref == null
                            || ref.getWidth() != width
                            || ref.getHeight() != height
                            || !Arrays.equals(argb, ref.getRGB(0, 0, width, height, null, 0, width)))
                        throw new AssertionError("PngFast pixel mismatch " + width + "x" + height);
                }
                return new Image(width, height, argb);
            } finally {
                STBImage.stbi_image_free(rgba);
            }
        } catch (IOException | RuntimeException | UnsatisfiedLinkError fallback) {
            return null;
        }
    }
}
