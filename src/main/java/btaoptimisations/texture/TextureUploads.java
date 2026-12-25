package btaoptimisations.texture;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.nio.ByteBuffer;
import org.lwjgl.opengl.GL41;

/** Uploads textures without asking OpenGL more than necessary. Only for the game thread. */
public final class TextureUploads {
    private static final int UNKNOWN = -1;
    /** By texture. Asking OpenGL for it can mean waiting for the graphics processor. */
    private static final Int2IntOpenHashMap highestLevels = new Int2IntOpenHashMap();

    /** The texture with the lightmap, and what was last uploaded to it. */
    private static int lightmap;

    private static ByteBuffer lightmapPixels;

    static {
        highestLevels.defaultReturnValue(UNKNOWN);
    }

    private TextureUploads() {}

    /** To be called after any texture has been set up or deleted. */
    public static void reset() {
        highestLevels.clear();
        lightmap = 0;
        lightmapPixels = null;
    }

    /**
     * The highest mipmap level of the texture that is bound.
     *
     * @param texture its number, or 0 if the caller does not know it
     */
    public static int highestLevel(int texture) {
        int level = texture == 0 ? UNKNOWN : highestLevels.get(texture);
        if (level != UNKNOWN) return level;
        level = GL41.glGetTexParameteri(GL41.GL_TEXTURE_2D, GL41.GL_TEXTURE_MAX_LEVEL);
        if (texture != 0 && level >= 0) highestLevels.put(texture, level);
        return level;
    }

    /** Replaces a part of the texture that is bound. */
    public static void upload(int level, int x, int y, int width, int height, ByteBuffer rgba) {
        GL41.glTexSubImage2D(GL41.GL_TEXTURE_2D, level, x, y, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, rgba);
    }

    /** Uploads the lightmap, unless it is still the same as in the last frame. That is usually the case. */
    public static void uploadLightmap(int texture, int width, int height, ByteBuffer rgba) {
        boolean isKnown = texture == lightmap && lightmapPixels != null;
        if (isKnown && lightmapPixels.mismatch(rgba) < 0) return;
        upload(0, 0, 0, width, height, rgba);
        int size = rgba.remaining();
        if (!isKnown || lightmapPixels.capacity() != size) lightmapPixels = ByteBuffer.allocate(size);
        lightmapPixels.put(0, rgba, rgba.position(), size);
        lightmap = texture;
    }
}
