package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static dev.kxnar.bta.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.opengl.GL11.GL_FLOAT;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * An OpenGL buffer object. Data that the game replaces all the time stays in {@link #contents} and is copied to the
 * GPU for each submission that draws with it. Data that stays the same has a buffer of its own on the GPU.
 */
final class OpenGlBuffer {
    static final UploadPool pool = new UploadPool();

    /** Bytes that the game has put into it. */
    int size;
    /** The buffer on the GPU, or null. */
    GpuBuffer storage;
    /** What the game has put into it, or null if only {@link #storage} has it. */
    ByteBuffer contents;

    private boolean isFromPool;

    /** Vertices for GL_STATIC_DRAW, which wait here until a draw tells how long one of them is. */
    boolean awaitsLayout;
    /** Bytes from one vertex to the next in {@link #storage}, or 0 if that is up to the attributes. */
    int storedStride;

    /** Where the last upload went, and what it was. Draws of one submission share it. */
    private int uploadOffset, uploadedFrom, uploadedLength, uploadedStride;

    private long uploadedIn = NEVER;
    private static final long NEVER = -1;

    /**
     * Rounds up to a multiple of four bytes, as Vulkan can only fetch vertices from there. Adding 3 gets past the next
     * multiple unless it is one already, and {@code & ~3} clears the two lowest bits: 17 + 3 = 20, 16 + 3 = 19 gives 16.
     */
    static int align(int stride) {
        return stride + 3 & ~3;
    }

    void changed() {
        uploadedIn = NEVER;
    }

    void useOwnMemory(int bytes) {
        dropContents();
        contents = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
    }

    void usePooledMemory(int bytes) {
        dropContents();
        contents = pool.take(bytes);
        isFromPool = true;
    }

    /** Leaves the memory to whoever has a reference to it now. */
    void keepFromPool() {
        isFromPool = false;
    }

    private void dropContents() {
        if (isFromPool && contents != null) pool.give(contents);
        contents = null;
        isFromPool = false;
        changed();
    }

    void free() {
        if (storage != null) submissions.whenDone(storage::free);
        storage = null;
        storedStride = 0;
        awaitsLayout = false;
        dropContents();
    }

    /**
     * Copies part of the contents to where this submission's draws can read them.
     * @param stride bytes from one vertex to the next, or 0 for uniforms
     * @return the offset in the upload buffer
     */
    int upload(int from, int length, int stride) {
        if (uploadedIn == submissions.number()
                && uploadedStride == stride
                && uploadedFrom == from
                && uploadedLength == length) return uploadOffset;
        int aligned = align(stride);
        if (stride == aligned) {
            uploadOffset = submissions.reserve(length, stride == 0 ? gpu.uniformAlignment : 16);
            submissions.data().put(uploadOffset, contents, from, length);
        } else {
            if (length % stride != 0) throw new IllegalStateException("partial vertex " + stride + "/" + length);
            uploadOffset = submissions.reserve(length / stride * aligned, 16);
            for (int source = from, to = uploadOffset; source < from + length; source += stride, to += aligned) {
                copyVertex(source, to, stride);
            }
        }
        uploadedIn = submissions.number();
        uploadedStride = stride;
        uploadedFrom = from;
        uploadedLength = length;
        return uploadOffset;
    }

    private void copyVertex(int from, int to, int stride) {
        ByteBuffer out = submissions.data();
        int i = 0;
        for (; i + Long.BYTES <= stride; i += Long.BYTES) out.putLong(to + i, contents.getLong(from + i));
        for (; i < stride; i++) out.put(to + i, contents.get(from + i));
        // The loop has put the bone at 23 as well. Nothing reads it there, and this only overwrites its end.
        if (stride == ENTITY_STRIDE) out.putInt(to + ENTITY_BONE_ALIGNED, contents.getInt(from + ENTITY_BONE));
    }

    /** BTA's vertices of an entity end with three bytes for the normal and then a float, the number of the bone. */
    private static final int ENTITY_STRIDE = 27, ENTITY_BONE = 23, ENTITY_BONE_ALIGNED = 24;
    /** One glyph of BTA's fonts. */
    private static final int GLYPH_STRIDE = 17;

    /** Where an attribute that the game has put at this offset is after {@link #copyVertex}. */
    static int alignedOffset(int offset, int stride, int type) {
        if (stride == ENTITY_STRIDE) {
            int skipped = offset / stride, field = offset % stride;
            if (field == ENTITY_BONE && type == GL_FLOAT) field = ENTITY_BONE_ALIGNED;
            return skipped * align(stride) + field;
        }
        // BTA starts in the middle of a text by adding whole glyphs to the offset.
        if (stride == GLYPH_STRIDE) return offset + offset / stride * (align(stride) - stride);
        return offset;
    }

    /** Moves vertices that stay the same to a buffer on the GPU, now that it is known how long one is. */
    void store(int stride) {
        if (size <= 0 || size % stride != 0) {
            throw new IllegalStateException("partial static mesh " + size + "/" + stride);
        }
        int from = upload(0, size, stride), aligned = align(stride), length = size / stride * aligned;
        // PipelineBuilder reads a three-byte normal as four bytes. Leave room at the end of the last vertex.
        storage = gpu.memory.createLocal(Math.addExact(length, 4));
        BufferCopies.add(submissions.uploads().id, storage.id, from, 0, length);
        storedStride = aligned;
        awaitsLayout = false;
        dropContents();
    }

    /** Bytes from one vertex to the next, as the GPU sees them. */
    int strideOnGpu(int stride) {
        if (storedStride != 0) return storedStride;
        return contents != null ? align(stride) : stride;
    }

    /** How much of the upload buffer a draw with it can need. */
    int uploadSize(int stride) {
        return contents == null ? 0 : (size + stride - 1) / stride * align(stride) + 16;
    }
}
