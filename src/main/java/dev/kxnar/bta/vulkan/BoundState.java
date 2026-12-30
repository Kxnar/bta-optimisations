package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.OpenGlState.*;
import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static dev.kxnar.bta.vulkan.VulkanRenderer.recorder;
import static dev.kxnar.bta.vulkan.VulkanRenderer.submissions;
import static dev.kxnar.bta.vulkan.VulkanRenderer.white;
import static org.lwjgl.vulkan.VK13.*;

import dev.kxnar.bta.vulkan.SceneRecorder.Binding;
import dev.kxnar.bta.vulkan.SceneRecorder.BufferBinding;
import dev.kxnar.bta.vulkan.SceneRecorder.ImageBinding;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.lwjgl.vulkan.VkRect2D;

/**
 * What the last draw has left bound. The next one only records what it changes. A new submission starts without
 * any of it.
 */
final class BoundState {
    private static final int LOCATIONS = 8, BLOCKS = ShaderProgram.BLOCKS.length;
    private static final int UNKNOWN = -1;

    private long submission = UNKNOWN;
    private long pipeline;

    private final long[] vertexBuffers = new long[LOCATIONS], vertexOffsets = new long[LOCATIONS];
    /** Offsets in the upload buffer of the last {@link OpenGlState#attributeValues}, or {@link #UNKNOWN}. */
    private final int[] constantOffsets = new int[LOCATIONS];

    private final float[][] constantValues = new float[LOCATIONS][4];

    private final int[] boundUniformOffsets = new int[1 + BLOCKS], boundUniformLengths = new int[1 + BLOCKS];
    private final long[] textureViews = new long[ShaderBindings.MAX_TEXTURES];
    private final long[] samplers = new long[ShaderBindings.MAX_TEXTURES];
    private final List<VulkanTexture> texturesToTransition = new ArrayList<>(ShaderBindings.MAX_TEXTURES);
    private long vertexStorage, imageBelow;
    private boolean quadIndices;

    private final int[] viewport = new int[4];
    private int flippedHeight;
    private int scissorX, scissorY, scissorWidth, scissorHeight;
    private float offsetUnits, offsetSlope;
    private int gradeVersion, gammaVersion;

    /** Has to come before the first of the other methods for each draw. */
    void startDraw() {
        if (submission != submissions.number()) forget();
    }

    void forget() {
        submission = submissions.number();
        pipeline = 0;
        Arrays.fill(vertexBuffers, 0);
        Arrays.fill(constantOffsets, UNKNOWN);
        Arrays.fill(boundUniformOffsets, UNKNOWN);
        Arrays.fill(textureViews, 0);
        vertexStorage = imageBelow = 0;
        quadIndices = false;
        flippedHeight = UNKNOWN;
        scissorWidth = UNKNOWN;
        offsetUnits = Float.NaN;
        gradeVersion = gammaVersion = UNKNOWN;
    }

    void pipeline(long next) {
        if (pipeline == next) return;
        pipeline = next;
        recorder.pipeline(next);
    }

    /**
     * Copies the vertices for this submission, and binds them.
     * @param locations see {@link VertexArray} for these sets of bits
     */
    void vertices(VertexArray array, int locations, long fieldOffsets) {
        int changedLocations = 0;
        for (int remaining = locations; remaining != 0; remaining &= remaining - 1) {
            int location = Integer.numberOfTrailingZeros(remaining);
            var attribute = array.attributes[location];
            long buffer = submissions.uploads().id, offset;
            if (!attribute.enabled) offset = uploadConstant(location);
            else {
                offset = attribute.bindingOffset(fieldOffsets, location);
                if (attribute.buffer.contents != null) {
                    offset += attribute.buffer.upload(0, attribute.buffer.size, attribute.stride);
                } else buffer = attribute.buffer.storage.id;
            }
            if (vertexBuffers[location] == buffer && vertexOffsets[location] == offset) continue;
            vertexBuffers[location] = buffer;
            vertexOffsets[location] = offset;
            changedLocations |= 1 << location;
        }
        // One command can bind neighbouring locations, so this takes each run of set bits at once. Shifted down by
        // first, the run starts at bit 0, and the lowest zero above it is where it ends. 0b0110 gives first 1, end 3.
        while (changedLocations != 0) {
            int first = Integer.numberOfTrailingZeros(changedLocations);
            int end = first + Integer.numberOfTrailingZeros(~(changedLocations >>> first));
            recorder.vertexBuffers(
                    first,
                    Arrays.copyOfRange(vertexBuffers, first, end),
                    Arrays.copyOfRange(vertexOffsets, first, end));
            changedLocations &= -1 << end;
        }
    }

    /** The value of a disabled attribute, which is the same for all vertices. Returns its offset. */
    private int uploadConstant(int location) {
        float[] value = attributeValues[location];
        if (constantOffsets[location] == UNKNOWN || !Arrays.equals(constantValues[location], value)) {
            constantOffsets[location] = submissions.reserve(4 * Float.BYTES, 4 * Float.BYTES);
            for (int i = 0; i < 4; i++) {
                constantValues[location][i] = value[i];
                submissions.data().putFloat(constantOffsets[location] + i * Float.BYTES, value[i]);
            }
        }
        return constantOffsets[location];
    }

    /**
     * Binds uniforms, textures and storage.
     * @param storage a buffer for {@link ShaderBindings#VERTEX_STORAGE}, or 0
     */
    void bindings(ShaderProgram program, RenderTarget target, long storage) {
        ArrayList<Binding> changed = null;
        int uniformOffset = program.uploadUniforms();
        if (boundUniformOffsets[ShaderBindings.UNIFORMS] != uniformOffset
                || boundUniformLengths[ShaderBindings.UNIFORMS] != program.uniformBytes) {
            changed = new ArrayList<>(4);
            uniforms(changed, ShaderBindings.UNIFORMS, uniformOffset, program.uniformBytes);
        }
        for (int i = 0; i < BLOCKS; i++) {
            if (!program.usesBlock[i]) continue;
            int slot = program.blockSlots[i], size = uniformSizes[slot];
            var buffer = uniformBuffers[slot];
            if (buffer == null || buffer.contents == null) {
                throw new IllegalStateException("no " + ShaderProgram.BLOCKS[i]);
            }
            int offset = buffer.upload(uniformOffsets[slot], size, 0);
            int number = ShaderBindings.BLOCKS + i;
            if (boundUniformOffsets[number] != offset || boundUniformLengths[number] != size) {
                if (changed == null) changed = new ArrayList<>(4);
                uniforms(changed, number, offset, size);
            }
        }
        texturesToTransition.clear();
        for (int i = 0; i < program.textureCount; i++) {
            changed = texture(changed, i, program.textureUnits[i], target);
        }
        if (!texturesToTransition.isEmpty()) {
            Barriers.forShaders(texturesToTransition);
            texturesToTransition.clear();
        }
        if (storage != 0 && vertexStorage != storage) {
            vertexStorage = storage;
            if (changed == null) changed = new ArrayList<>(1);
            changed.add(new BufferBinding(
                    ShaderBindings.VERTEX_STORAGE, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, storage, 0, VK_WHOLE_SIZE));
        }
        if (changed != null) recorder.bindings(changed);
    }

    private void uniforms(List<Binding> changed, int number, int offset, int size) {
        boundUniformOffsets[number] = offset;
        boundUniformLengths[number] = size;
        changed.add(
                new BufferBinding(number, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, submissions.uploads().id, offset, size));
    }

    private ArrayList<Binding> texture(ArrayList<Binding> changed, int number, int unit, RenderTarget target) {
        var texture = textureOfUnit(unit);
        boolean isUsable = texture != null && texture.id != 0 && texture != target.color && texture != target.depth;
        if (!isUsable) texture = white;
        if (texture.layout != VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL && !texturesToTransition.contains(texture)) {
            texturesToTransition.add(texture);
        }
        long sampler = texture.sampler();
        if (textureViews[number] == texture.view && samplers[number] == sampler) return changed;
        textureViews[number] = texture.view;
        samplers[number] = sampler;
        if (changed == null) changed = new ArrayList<>(4);
        changed.add(new ImageBinding(
                ShaderBindings.TEXTURES + number,
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                texture.view,
                sampler,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
        return changed;
    }

    void quadIndices(long buffer) {
        if (quadIndices) return;
        quadIndices = true;
        recorder.indexBuffer(buffer);
    }

    void viewport(int[] next, int nextFlippedHeight) {
        if (flippedHeight == nextFlippedHeight && Arrays.equals(viewport, next)) return;
        if (flippedHeight != nextFlippedHeight) {
            recorder.constants(ShaderBindings.FLIPPED_HEIGHT, nextFlippedHeight);
        }
        flippedHeight = nextFlippedHeight;
        System.arraycopy(next, 0, viewport, 0, 4);
        recorder.viewport(next[0], next[1], next[2], next[3], nextFlippedHeight);
    }

    void scissor(VkRect2D area) {
        int x = area.offset().x(), y = area.offset().y();
        int width = area.extent().width(), height = area.extent().height();
        if (scissorWidth == width && scissorHeight == height && scissorX == x && scissorY == y) return;
        scissorX = x;
        scissorY = y;
        scissorWidth = width;
        scissorHeight = height;
        recorder.scissor(x, y, width, height);
    }

    void polygonOffset(float units, float slope) {
        if (offsetUnits == units && offsetSlope == slope) return;
        offsetUnits = units;
        offsetSlope = slope;
        recorder.depthBias(units, slope);
    }

    void colourGrade() {
        if (gradeVersion == ColourGrade.version) return;
        gradeVersion = ColourGrade.version;
        recorder.constants(ShaderBindings.COLOUR_GRADE, ColourGrade.rows.clone());
    }

    void gamma() {
        if (gammaVersion == GammaCurve.version) return;
        gammaVersion = GammaCurve.version;
        recorder.constants(ShaderBindings.GAMMA, GammaCurve.power, 1 / GammaCurve.power);
    }

    /** Lets the next draw read the image that it draws to, with all that earlier draws have done to it. */
    void imageBelow(VulkanTexture image) {
        if (imageBelow != image.target) {
            imageBelow = image.target;
            recorder.bindings(List.of(new ImageBinding(
                    ShaderBindings.IMAGE_BELOW,
                    VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT,
                    image.target,
                    0,
                    GammaCurve.LAYOUT)));
        }
        recorder.waitForImageBelow();
    }
}
