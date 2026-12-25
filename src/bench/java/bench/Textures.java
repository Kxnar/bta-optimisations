package bench;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.texture.Texture;
import net.minecraft.client.render.texture.stitcher.TextureRegistry;
import org.lwjgl.opengl.GL41;
import org.lwjgl.system.MemoryUtil;

/**
 * Prints a checksum of every texture on the graphics card, to compare clients that should have the same. Leaves out
 * the parts of the atlas that are animated. Only works with OpenGL.
 */
final class Textures {
    private Textures() {}

    static void print(Minecraft minecraft) {
        Map<String, Texture> textures = new TreeMap<>(minecraft.textureManager.textureMap);
        for (int i = 0; i < TextureRegistry.atlases.size(); i++)
            for (var layer : TextureRegistry.atlases.get(i).layerTextureMap.entrySet())
                textures.put("atlas " + i + " " + layer.getKey(), layer.getValue());
        int before = GL41.glGetInteger(GL41.GL_TEXTURE_BINDING_2D);
        for (var entry : textures.entrySet()) {
            if (!entry.getValue().isGenerated()) continue;
            var line = new StringBuilder("BENCH texture ").append(entry.getKey());
            entry.getValue().bind();
            for (int level = 0; level <= GameSettings.MIPMAP_LEVELS.value; level++) {
                int width = GL41.glGetTexLevelParameteri(GL41.GL_TEXTURE_2D, level, GL41.GL_TEXTURE_WIDTH);
                int height = GL41.glGetTexLevelParameteri(GL41.GL_TEXTURE_2D, level, GL41.GL_TEXTURE_HEIGHT);
                if (width == 0 || height == 0) break;
                line.append(' ').append(checksum(minecraft, entry.getValue(), level, width, height));
            }
            System.out.println(line);
        }
        GL41.glBindTexture(GL41.GL_TEXTURE_2D, before);
    }

    private static String checksum(Minecraft minecraft, Texture texture, int level, int width, int height) {
        ByteBuffer pixels = MemoryUtil.memAlloc(width * height * 4);
        try {
            GL41.glGetTexImage(GL41.GL_TEXTURE_2D, level, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels);
            for (var animation : minecraft.textureManager.dynamicTextures.values()) {
                var icon = animation.targetTexture;
                if (!icon.parentAtlas.layerTextureMap.containsValue(texture)) continue;
                for (int y = icon.iconY >> level; y < icon.iconY + icon.height >> level; y++)
                    for (int x = icon.iconX >> level; x < icon.iconX + icon.width >> level; x++)
                        pixels.putInt((y * width + x) * 4, 0);
            }
            var crc = new CRC32();
            crc.update(pixels);
            return width + "x" + height + ":" + Long.toHexString(crc.getValue());
        } finally {
            MemoryUtil.memFree(pixels);
        }
    }
}
