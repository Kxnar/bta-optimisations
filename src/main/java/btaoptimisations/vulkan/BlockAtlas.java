package btaoptimisations.vulkan;

import btaoptimisations.mesh.AtlasTransparency;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.texture.stitcher.TextureRegistry;

/** What is known about BTA's texture with the pictures of all blocks, so that shaders can leave out work. */
final class BlockAtlas {
    /** What the current meshes were made with, or null. */
    private AtlasTransparency transparency;

    /** Looks at the textures again, before new meshes are made. */
    AtlasTransparency update() {
        transparency = null;
        var colour = layer("color");
        if (colour == null || colour.opacity == null) return null;
        var glow = layer("emissive");
        var mask = layer("maskColor");
        transparency = TextureOpacity.ofAtlas(
                colour.opacity, glow == null ? null : glow.opacity, mask == null ? null : mask.opacity);
        for (var animated :
                Minecraft.getMinecraft().textureManager.dynamicTextures.values()) {
            var icon = animated.targetTexture;
            if (icon.parentAtlas == TextureRegistry.worldAtlas) {
                transparency.addAnimatedTexture(icon.iconX, icon.iconY, icon.width, icon.height);
            }
        }
        return transparency;
    }

    private static VulkanTexture layer(String name) {
        var texture = TextureRegistry.worldAtlas.layerTextureMap.get(name);
        return texture == null ? null : OpenGlState.textures.get(texture.id());
    }

    /** Whether what the meshes say about their quads is still true. */
    boolean meshesAreUpToDate() {
        return transparency != null && !transparency.outdated;
    }
}
