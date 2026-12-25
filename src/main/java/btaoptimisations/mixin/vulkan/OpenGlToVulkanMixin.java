package btaoptimisations.mixin.vulkan;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * Marks LWJGL's OpenGL classes, so that {@link btaoptimisations.startup.OpenGlCallRewriter} can send every call from
 * BTA and from other mods to {@code OpenGlOnVulkan}.
 */
@Pseudo
@Mixin(
        remap = false,
        targets = {
            "org.lwjgl.opengl.GL11", "org.lwjgl.opengl.GL11C",
            "org.lwjgl.opengl.GL12", "org.lwjgl.opengl.GL12C",
            "org.lwjgl.opengl.GL13", "org.lwjgl.opengl.GL13C",
            "org.lwjgl.opengl.GL14", "org.lwjgl.opengl.GL14C",
            "org.lwjgl.opengl.GL15", "org.lwjgl.opengl.GL15C",
            "org.lwjgl.opengl.GL20", "org.lwjgl.opengl.GL20C",
            "org.lwjgl.opengl.GL21", "org.lwjgl.opengl.GL21C",
            "org.lwjgl.opengl.GL30", "org.lwjgl.opengl.GL30C",
            "org.lwjgl.opengl.GL31", "org.lwjgl.opengl.GL31C",
            "org.lwjgl.opengl.GL32", "org.lwjgl.opengl.GL32C",
            "org.lwjgl.opengl.GL33", "org.lwjgl.opengl.GL33C",
            "org.lwjgl.opengl.GL40", "org.lwjgl.opengl.GL40C",
            "org.lwjgl.opengl.GL41", "org.lwjgl.opengl.GL41C",
            "org.lwjgl.opengl.GL42", "org.lwjgl.opengl.GL42C",
            "org.lwjgl.opengl.GL43", "org.lwjgl.opengl.GL43C",
            "org.lwjgl.opengl.GL44", "org.lwjgl.opengl.GL44C",
            "org.lwjgl.opengl.GL45", "org.lwjgl.opengl.GL45C",
            "org.lwjgl.opengl.GL46", "org.lwjgl.opengl.GL46C"
        })
abstract class OpenGlToVulkanMixin {}
