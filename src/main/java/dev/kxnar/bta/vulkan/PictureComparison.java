package dev.kxnar.bta.vulkan;

/**
 * Lets the benchmark option --pairs take two pictures of the same moment, one drawn with our shortcuts and one
 * without them. They have to be the same.
 */
public final class PictureComparison {
    private PictureComparison() {}

    private static final boolean possible = Boolean.getBoolean("btaopt.audit") || Boolean.getBoolean("btaopt.pairs");

    /** Whether to draw this frame with BTA's shaders, passes and order. */
    public static boolean withoutShortcuts() {
        return possible && Boolean.getBoolean("btaopt.passes");
    }
}
