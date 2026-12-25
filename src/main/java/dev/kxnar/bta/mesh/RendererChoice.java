package dev.kxnar.bta.mesh;

/** What the startup code has decided. */
public final class RendererChoice {
    private RendererChoice() {}

    /** Whether the game draws with Vulkan. Otherwise it draws with OpenGL, as BTA does. */
    public static final boolean VULKAN = "vulkan".equals(System.getProperty("btaopt.renderer"));
}
