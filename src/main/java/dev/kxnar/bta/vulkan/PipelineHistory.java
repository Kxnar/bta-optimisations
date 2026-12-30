package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.gpu;

import dev.kxnar.bta.cache.CacheFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Which pipelines earlier sessions drew with. A driver takes milliseconds to make one, so the first name tag or bow in
 * view would hold up a frame. {@link PipelineLibrary} makes what is known here while the world opens instead.
 *
 * <p>Programs are told apart by a hash of their sources, because their numbers differ from session to session.
 */
public final class PipelineHistory {
    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.recipes");
    /** Beyond this, the ones that were not needed for the longest time are forgotten. */
    public static final int MAX_RECIPES = 192;

    /** Size of a recipe on disk. */
    public static final int BYTES_PER_RECIPE = 76;

    /** The bits of a recipe's last int on disk. */
    private static final int DEPTH_WRITE = 1, DEPTH_BIAS = 2, PULLS_VERTICES = 4, ONLY_BACKGROUND = 8;

    /** A pipeline of the program whose sources have this identity. */
    public record Recipe(long shader, PipelineState state) {
        static Recipe of(PipelineKey key) {
            return new Recipe(key.shader().identity, key.state());
        }
    }

    private PipelineHistory() {}

    private static final LinkedHashSet<Recipe> recipes = new LinkedHashSet<>();
    private static CacheFile file;
    private static boolean isOpen;

    private static void open() {
        if (isOpen) return;
        isOpen = true;
        if (OFF) return;
        // Another device may not be able to make the same pipelines.
        String device = gpu.name + "/" + gpu.canReadTarget + gpu.hasDepthBounds + gpu.fragmentsCanStore
                + gpu.hasLogicOperations;
        file = new CacheFile(CacheFile.Kind.PIPELINES, "recipes-4", device.getBytes(StandardCharsets.UTF_8));
        byte[] page = file.read();
        if (page != null) recipes.addAll(read(page));
    }

    /** All that programs with this identity were drawn with. */
    static List<Recipe> of(long identity) {
        open();
        if (identity == 0) return List.of();
        return recipes.stream().filter(recipe -> recipe.shader == identity).toList();
    }

    /** This one was needed in the middle of a frame. */
    static void add(PipelineKey key) {
        if (key.shader().identity == 0) return;
        open();
        if (file == null) return;
        // Removing it first puts it at the end, away from those that are forgotten.
        var recipe = Recipe.of(key);
        recipes.remove(recipe);
        recipes.add(recipe);
        while (recipes.size() > MAX_RECIPES) recipes.remove(recipes.iterator().next());
        file.writeAsync(write(recipes));
    }

    public static byte[] write(Collection<Recipe> all) {
        var out = ByteBuffer.allocate(all.size() * BYTES_PER_RECIPE);
        for (var recipe : all) {
            var state = recipe.state;
            int flags = (state.depthWrite() ? DEPTH_WRITE : 0)
                    | (state.depthBias() ? DEPTH_BIAS : 0)
                    | (state.pullsVertices() ? PULLS_VERTICES : 0)
                    | (state.onlyBackground() ? ONLY_BACKGROUND : 0);
            out.putLong(recipe.shader)
                    .putInt(state.colorFormat())
                    .putInt(state.depthFormat())
                    .putInt(state.topology())
                    .putInt(state.cullFace())
                    .putInt(state.frontFace())
                    .putInt(state.depthCompare())
                    .putInt(state.colorMask())
                    .putInt(state.blendSource())
                    .putInt(state.blendDestination())
                    .putInt(state.features())
                    .putLong(state.vertexFormats())
                    .putLong(state.vertexStrides())
                    .putLong(state.vertexOffsets())
                    .putInt(flags);
        }
        return out.array();
    }

    public static List<Recipe> read(byte[] page) {
        var all = new ArrayList<Recipe>();
        if (page.length % BYTES_PER_RECIPE != 0) return all;
        for (var in = ByteBuffer.wrap(page); in.hasRemaining(); ) {
            long shader = in.getLong();
            int colorFormat = in.getInt(), depthFormat = in.getInt();
            int topology = in.getInt(), cullFace = in.getInt(), frontFace = in.getInt(), depthCompare = in.getInt();
            int colorMask = in.getInt(), blendSource = in.getInt(), blendDestination = in.getInt();
            int features = in.getInt();
            long formats = in.getLong(), strides = in.getLong(), offsets = in.getLong();
            int flags = in.getInt();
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
                    offsets,
                    (flags & PULLS_VERTICES) != 0,
                    features,
                    (flags & ONLY_BACKGROUND) != 0);
            all.add(new Recipe(shader, state));
        }
        return all;
    }
}
