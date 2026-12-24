package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.need;

/** An OpenGL vertex array object, which says where a shader finds its inputs. */
final class VertexArray {
    final VertexAttribute[] attributes = new VertexAttribute[MOST_ATTRIBUTES];

    /** What OpenGL promises at least. BTA's shaders use the first eight. */
    static final int MOST_ATTRIBUTES = 16;

    VertexArray() {
        for (int i = 0; i < attributes.length; i++) attributes[i] = new VertexAttribute();
    }

    /** Moves vertices to the GPU that wait for a draw to tell how long they are. */
    void storeStaticVertices(int locations) {
        for (int rest = locations; rest != 0; rest &= rest - 1) {
            var attribute = attributes[Integer.numberOfTrailingZeros(rest)];
            if (attribute.enabled && attribute.buffer.awaitsLayout) attribute.buffer.store(attribute.stride);
        }
    }

    /** How much of the upload buffer a draw with these locations can need. */
    int uploadSize(int locations) {
        int size = 0;
        OpenGlBuffer last = null;
        for (int rest = locations; rest != 0; rest &= rest - 1) {
            var attribute = attributes[Integer.numberOfTrailingZeros(rest)];
            if (!attribute.enabled) size += 16;
            else if (attribute.buffer != last) {
                last = attribute.buffer;
                size += last.uploadSize(attribute.stride);
            }
        }
        return size;
    }

    /** For {@link PipelineState#vertexFormats}. */
    long formats(int locations) {
        long formats = 0;
        for (int rest = locations; rest != 0; rest &= rest - 1) {
            int location = Integer.numberOfTrailingZeros(rest);
            formats |= (long) PipelineBuilder.vertexFormat(attributes[location]) << location * 8;
        }
        return formats;
    }

    /** For {@link PipelineState#vertexStrides}. An attribute that is the same for all vertices has a stride of 0. */
    long strides(int locations) {
        long strides = 0;
        for (int rest = locations; rest != 0; rest &= rest - 1) {
            int location = Integer.numberOfTrailingZeros(rest);
            var attribute = attributes[location];
            if (!attribute.enabled) continue;
            int stride = attribute.buffer.strideOnGpu(attribute.stride);
            need(stride < PipelineState.PER_INSTANCE && attribute.divisor <= 1, "vertex layout");
            if (attribute.divisor == 1) stride |= PipelineState.PER_INSTANCE;
            strides |= (long) stride << location * 8;
        }
        return strides;
    }
}
