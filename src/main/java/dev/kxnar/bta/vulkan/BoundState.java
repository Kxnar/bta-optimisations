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
    /** Where this submission has each of {@link OpenGlState#attributeValues}, and what they were. */
    private final int[] valuesAt = new int[LOCATIONS];

    private final float[][] values = new float[LOCATIONS][4];

    private final int[] uniformsAt = new int[1 + BLOCKS], uniformLengths = new int[1 + BLOCKS];
    private final long[] textureViews = new long[ShaderBindings.MOST_TEXTURES];
    private final long[] samplers = new long[ShaderBindings.MOST_TEXTURES];
    private long vertexStorage, imageBelow;
    private boolean quadIndices;

    private final int[] viewport = new int[4];
    private int flippedHeight;
    private int left, top, width, height;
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
        Arrays.fill(valuesAt, UNKNOWN);
        Arrays.fill(uniformsAt, UNKNOWN);
        Arrays.fill(textureViews, 0);
        vertexStorage = imageBelow = 0;
        quadIndices = false;
        flippedHeight = UNKNOWN;
        width = UNKNOWN;
        offsetUnits = Float.NaN;
        gradeVersion = gammaVersion = UNKNOWN;
    }

    void pipeline(long next) {
        if (pipeline == next) return;
        pipeline = next;
        recorder.pipeline(next);
    }

    /** Copies the vertices for this submission, and binds them. */
    void vertices(VertexArray array, int locations) {
        int changed = 0;
        for (int rest = locations; rest != 0; rest &= rest - 1) {
            int location = Integer.numberOfTrailingZeros(rest);
            var attribute = array.attributes[location];
            long buffer = submissions.uploads().id, offset;
            if (!attribute.enabled) offset = value(location);
            else {
                offset = OpenGlBuffer.alignedOffset(attribute.offset, attribute.stride, attribute.type);
                if (attribute.buffer.contents != null) {
                    offset += attribute.buffer.upload(0, attribute.buffer.size, attribute.stride);
                } else buffer = attribute.buffer.storage.id;
            }
            if (vertexBuffers[location] == buffer && vertexOffsets[location] == offset) continue;
            vertexBuffers[location] = buffer;
            vertexOffsets[location] = offset;
            changed |= 1 << location;
        }
        // Neighbours can be bound together.
        while (changed != 0) {
            int first = Integer.numberOfTrailingZeros(changed);
            int end = first + Integer.numberOfTrailingZeros(~(changed >>> first));
            recorder.vertexBuffers(
                    first,
                    Arrays.copyOfRange(vertexBuffers, first, end),
                    Arrays.copyOfRange(vertexOffsets, first, end));
            changed &= -1 << end;
        }
    }

    /** Where the value of a disabled attribute is in the upload buffer. */
    private int value(int location) {
        float[] value = attributeValues[location];
        if (valuesAt[location] == UNKNOWN || !Arrays.equals(values[location], value)) {
            valuesAt[location] = submissions.reserve(16, 16);
            for (int i = 0; i < 4; i++) {
                values[location][i] = value[i];
                submissions.data().putFloat(valuesAt[location] + i * Float.BYTES, value[i]);
            }
        }
        return valuesAt[location];
    }

    /**
     * Binds uniforms, textures and storage.
     * @param storage a buffer for {@link ShaderBindings#VERTEX_STORAGE}, or 0
     */
    void bindings(ShaderProgram program, RenderTarget target, long storage) {
        var changed = new ArrayList<Binding>();
        uniforms(changed, ShaderBindings.UNIFORMS, program.uploadUniforms(), program.uniformBytes);
        for (int i = 0; i < BLOCKS; i++) {
            if (!program.usesBlock[i]) continue;
            int slot = program.blockSlots[i], size = uniformSizes[slot];
            var buffer = uniformBuffers[slot];
            need(buffer != null && buffer.contents != null, "no " + ShaderProgram.BLOCKS[i]);
            uniforms(changed, ShaderBindings.BLOCKS + i, buffer.upload(uniformOffsets[slot], size, 0), size);
        }
        for (int i = 0; i < program.textureCount; i++) texture(changed, i, program.textureUnits[i], target);
        if (storage != 0 && vertexStorage != storage) {
            vertexStorage = storage;
            changed.add(new BufferBinding(
                    ShaderBindings.VERTEX_STORAGE, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, storage, 0, VK_WHOLE_SIZE));
        }
        if (!changed.isEmpty()) recorder.bindings(changed);
    }

    private void uniforms(List<Binding> changed, int number, int at, int size) {
        if (uniformsAt[number] == at && uniformLengths[number] == size) return;
        uniformsAt[number] = at;
        uniformLengths[number] = size;
        changed.add(new BufferBinding(number, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, submissions.uploads().id, at, size));
    }

    private void texture(List<Binding> changed, int number, int unit, RenderTarget target) {
        var texture = textureOfUnit(unit);
        boolean usable = texture != null && texture.id != 0 && texture != target.color && texture != target.depth;
        if (!usable) texture = white;
        texture.layout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        long sampler = texture.sampler();
        if (textureViews[number] == texture.view && samplers[number] == sampler) return;
        textureViews[number] = texture.view;
        samplers[number] = sampler;
        changed.add(new ImageBinding(
                ShaderBindings.TEXTURES + number,
                VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                texture.view,
                sampler,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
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
        int w = area.extent().width(), h = area.extent().height();
        if (width == w && height == h && left == x && top == y) return;
        left = x;
        top = y;
        width = w;
        height = h;
        recorder.scissor(x, y, w, h);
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
