package dev.kxnar.bta.mesh;

public final class RendererChoice {
    private RendererChoice() {}

    public static final String REQUEST = System.getProperty("btaopt.renderer", "stock");
    public static final boolean DIRECT = REQUEST.equals("vulkan") || REQUEST.equals("direct");
    /** Depth pyramid rejection in the compute cull. Slower than frustum rejection on integrated GPUs, so opt in. */
    public static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
}
