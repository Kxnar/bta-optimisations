package dev.kxnar.bta.vulkan;

import dev.kxnar.bta.cache.CacheFile;
import dev.kxnar.bta.startup.StartupCacheLoader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Which pipelines earlier sessions drew with. A driver takes milliseconds to
 * make one, so the first name tag or bow in view used to hold up a frame. What
 * is known here is made while the world opens instead.
 *
 * Programs are told apart by their source, as handles and numbers change.
 */
public final class PipelineHistory {
    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.recipes");
    /** The least recently needed ones are forgotten beyond this. */
    public static final int MOST = 192;

    /** Size of one entry on disk. */
    public static final int BYTES = 84;

    /** Bits of an entry on disk. */
    private static final int DEPTH_WRITE = 1,
            DEPTH_BIAS = 2,
            PULLS_VERTICES = 4,
            NEUTRAL_POST = 8,
            ONLY_BACKGROUND = 16;

    /** A pipeline of the program whose sources have this identity. */
    public record Recipe(long shader, PipelineState state) {
        static Recipe of(PipelineKey key) {
            return new Recipe(key.shader().identity, key.state());
        }
    }

    private PipelineHistory() {}

    private static final LinkedHashSet<Recipe> known = new LinkedHashSet<>();
    private static CacheFile file;
    private static boolean open;

    private static void open() {
        if (open) return;
        open = true;
        var dir = StartupCacheLoader.gameDirOrNull();
        if (OFF || dir == null) return;
        // A state may only be possible with what this device has.
        String device = VulkanDevice.gpu.name + "/" + VulkanDevice.gpu.local + VulkanDevice.gpu.bounds
                + VulkanDevice.gpu.probes + VulkanDevice.gpu.logic + Swapchain.DIRECT;
        file = new CacheFile(
                dir, "pipelines-", 0, 1, MOST * BYTES, "recipes-1", device.getBytes(StandardCharsets.UTF_8));
        byte[] page = file.read();
        if (page != null) known.addAll(read(page));
    }

    /** All that programs with this identity were drawn with. */
    static List<Recipe> of(long identity) {
        open();
        var found = new ArrayList<Recipe>();
        if (identity != 0) for (var r : known) if (r.shader == identity) found.add(r);
        return found;
    }

    /** This one was needed in the middle of a frame. */
    static void add(PipelineKey key) {
        if (key.shader().identity == 0) return;
        open();
        if (file == null) return;
        var r = Recipe.of(key);
        known.remove(r);
        known.add(r);
        while (known.size() > MOST) known.remove(known.iterator().next());
        file.writeAsync(write(known));
    }

    public static byte[] write(Collection<Recipe> all) {
        var out = ByteBuffer.allocate(all.size() * BYTES);
        for (var recipe : all) {
            var s = recipe.state;
            int flags = (s.depthWrite() ? DEPTH_WRITE : 0)
                    | (s.depthBias() ? DEPTH_BIAS : 0)
                    | (s.pullsVertices() ? PULLS_VERTICES : 0)
                    | (s.neutralPost() ? NEUTRAL_POST : 0)
                    | (s.onlyBackground() ? ONLY_BACKGROUND : 0);
            out.putLong(recipe.shader)
                    .putInt(s.colorFormat())
                    .putInt(s.depthFormat())
                    .putInt(s.topology())
                    .putInt(s.cullFace())
                    .putInt(s.frontFace())
                    .putInt(s.depthCompare())
                    .putInt(s.colorMask())
                    .putInt(s.blendSource())
                    .putInt(s.blendDestination())
                    .putInt(s.features())
                    .putLong(s.vertexFormats())
                    .putLong(s.vertexStrides())
                    .putLong(s.vertexOffsets())
                    .putInt(flags)
                    // Unused.
                    .putLong(0);
        }
        return out.array();
    }

    public static List<Recipe> read(byte[] page) {
        var all = new ArrayList<Recipe>();
        if (page.length % BYTES != 0) return all;
        for (var in = ByteBuffer.wrap(page); in.hasRemaining(); ) {
            long shader = in.getLong();
            int colorFormat = in.getInt(), depthFormat = in.getInt();
            int topology = in.getInt(), cullFace = in.getInt(), frontFace = in.getInt(), depthCompare = in.getInt();
            int colorMask = in.getInt(), blendSource = in.getInt(), blendDestination = in.getInt();
            int features = in.getInt();
            long formats = in.getLong(), strides = in.getLong(), offsets = in.getLong();
            int flags = in.getInt();
            in.getLong();
            var state = new PipelineState(
                    colorFormat,
                    depthFormat,
                    topology,
                    cullFace,
                    frontFace,
                    depthCompare,
                    (flags & DEPTH_WRITE) != 0,
                    colorMask,
                    blendSource,
                    blendDestination,
                    (flags & DEPTH_BIAS) != 0,
                    formats,
                    strides,
                    (flags & PULLS_VERTICES) != 0,
                    (flags & NEUTRAL_POST) != 0,
                    offsets,
                    features,
                    (flags & ONLY_BACKGROUND) != 0);
            all.add(new Recipe(shader, state));
        }
        return all;
    }
}
