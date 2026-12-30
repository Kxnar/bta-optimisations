package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.need;

/**
 * An OpenGL vertex array object, which says where a shader finds its inputs.
 *
 * <p>The locations that a shader uses are an int with one bit per location, so 0b1010 means locations 1 and 3. To visit
 * them, take the lowest set bit with numberOfTrailingZeros, and clear it with {@code remaining &= remaining - 1}.
 * Subtracting 1 only changes that bit and the zeros below it: 0b1010 & 0b1001 = 0b1000.
 */
final class VertexArray {
    final VertexAttribute[] attributes = new VertexAttribute[MAX_ATTRIBUTES];

    /** What OpenGL promises at least. BTA's shaders use the first eight. */
    static final int MAX_ATTRIBUTES = 16;

    VertexArray() {
        for (int i = 0; i < attributes.length; i++) attributes[i] = new VertexAttribute();
    }

    /** Moves vertices to the GPU that wait for a draw to tell how long they are. */
    void storeStaticVertices(int locations) {
        for (int remaining = locations; remaining != 0; remaining &= remaining - 1) {
            var attribute = attributes[Integer.numberOfTrailingZeros(remaining)];
            if (attribute.enabled && attribute.buffer.awaitsLayout) attribute.buffer.store(attribute.stride);
        }
    }

    /** How much of the upload buffer a draw with these locations can need. */
    int uploadSize(int locations) {
        int size = 0;
        OpenGlBuffer previousBuffer = null;
        for (int remaining = locations; remaining != 0; remaining &= remaining - 1) {
            var attribute = attributes[Integer.numberOfTrailingZeros(remaining)];
            if (!attribute.enabled) size += 16;
            else if (attribute.buffer != previousBuffer) {
                previousBuffer = attribute.buffer;
                size += previousBuffer.uploadSize(attribute.stride);
            }
        }
        return size;
    }

    /**
     * Bind each stream at the start of a vertex. If a binding starts at e.g. the bone number, only four
     * bytes of the last 28-byte vertex remain in that binding. A fetch that checks whole strides can then
     * return zero for that corner. Keep the field offset in the pipeline and whole-vertex skips in the binding.
     */
    PipelineState.VertexLayout layout(int locations) {
        long formats = 0, strides = 0, offsets = 0;
        for (int remaining = locations; remaining != 0; remaining &= remaining - 1) {
            int location = Integer.numberOfTrailingZeros(remaining);
            var attribute = attributes[location];
            formats |= (long) PipelineBuilder.vertexFormat(attribute) << location * 8;
            if (!attribute.enabled) continue;
            int stride = attribute.buffer.strideOnGpu(attribute.stride);
            need(stride > 0 && stride < PipelineState.PER_INSTANCE && attribute.divisor <= 1, "vertex layout");
            int offset = attribute.gpuOffset();
            if (offset >= stride) offset %= stride;
            offsets |= (long) offset << location * 8;
            if (attribute.divisor == 1) stride |= PipelineState.PER_INSTANCE;
            strides |= (long) stride << location * 8;
        }
        return new PipelineState.VertexLayout(formats, strides, offsets);
    }
}
