package btaoptimisations.startup;

/** Which renderer the game uses. {@link PatchSelector} decides before the first class of the game is loaded. */
public final class RendererChoice {
    private RendererChoice() {}

    /** Whether the game draws with Vulkan. Otherwise it draws with OpenGL, as BTA does. */
    public static final boolean VULKAN = "vulkan".equals(System.getProperty("btaopt.renderer"));
}
