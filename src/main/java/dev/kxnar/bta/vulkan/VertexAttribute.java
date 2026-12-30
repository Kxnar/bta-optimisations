package dev.kxnar.bta.vulkan;

import static org.lwjgl.opengl.GL11.GL_FLOAT;

/** Where a shader finds one of its inputs, as set by glVertexAttribPointer. */
final class VertexAttribute {
    OpenGlBuffer buffer;
    /** Number of components. */
    int width = 4;
    /** GL_FLOAT, GL_UNSIGNED_BYTE and so on. */
    int type = GL_FLOAT;
    /** Bytes from one vertex to the next, as the game has laid them out. */
    int stride;
    /** Bytes before the first one, as the game has laid them out. */
    int offset;
    /** 0 if it changes with every vertex, 1 if it changes with every instance. */
    int divisor;

    boolean normalized;
    /** Otherwise all vertices get the value from glVertexAttrib. */
    boolean enabled;

    /** Address relative to the uploaded buffer, including any vertices skipped by the pointer. */
    int gpuOffset() {
        return OpenGlBuffer.alignedOffset(offset, stride, type);
    }

    int bindingOffset(long fieldOffsets, int location) {
        return gpuOffset() - PipelineState.byteOf(fieldOffsets, location);
    }
}
