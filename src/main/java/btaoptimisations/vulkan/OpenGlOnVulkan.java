package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.OpenGlState.*;
import static btaoptimisations.vulkan.VulkanDevice.gpu;
import static btaoptimisations.vulkan.VulkanDevice.need;
import static btaoptimisations.vulkan.VulkanRenderer.draws;
import static btaoptimisations.vulkan.VulkanRenderer.pipelines;
import static btaoptimisations.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.opengl.GL41.*;
import static org.lwjgl.vulkan.VK13.*;

import btaoptimisations.startup.OpenGlCallRewriter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkImageBlit;

/**
 * OpenGL's functions, without the gl in front of their names, for what BTA uses of them. {@link OpenGlCallRewriter}
 * sends all calls here. OpenGL's documentation describes what each one does.
 *
 * <p>Most only change {@link OpenGlState}. A few draw or copy something at once.
 */
public final class OpenGlOnVulkan {
    private OpenGlOnVulkan() {}

    // ---- Settings.

    public static void enable(int capability) {
        set(capability, true);
    }

    public static void disable(int capability) {
        set(capability, false);
    }

    private static void set(int capability, boolean on) {
        switch (capability) {
            case GL_DEPTH_TEST -> depthTest = on;
            case GL_CULL_FACE -> culling = on;
            case GL_BLEND -> blending = on;
            case GL_SCISSOR_TEST -> scissorTest = on;
            case GL_POLYGON_OFFSET_FILL -> polygonOffset = on;
            case GL_COLOR_LOGIC_OP -> logicOperation = on;
            default -> {}
        }
    }

    public static boolean isEnabled(int capability) {
        return switch (capability) {
            case GL_DEPTH_TEST -> depthTest;
            case GL_CULL_FACE -> culling;
            case GL_BLEND -> blending;
            case GL_SCISSOR_TEST -> scissorTest;
            case GL_POLYGON_OFFSET_FILL -> polygonOffset;
            case GL_COLOR_LOGIC_OP -> logicOperation;
            default -> false;
        };
    }

    public static void blendFunc(int source, int destination) {
        blendSource = source;
        blendDestination = destination;
    }

    public static void blendFuncSeparate(int source, int destination, int sourceAlpha, int destinationAlpha) {
        blendSource = PipelineState.blendFactors(source, sourceAlpha);
        blendDestination = PipelineState.blendFactors(destination, destinationAlpha);
    }

    public static void logicOp(int function) {
        logicFunction = function;
    }

    public static void depthFunc(int function) {
        depthFunction = function;
    }

    public static void depthMask(boolean write) {
        depthWrite = write;
    }

    public static void colorMask(boolean red, boolean green, boolean blue, boolean alpha) {
        colorMask = (red ? VK_COLOR_COMPONENT_R_BIT : 0)
                | (green ? VK_COLOR_COMPONENT_G_BIT : 0)
                | (blue ? VK_COLOR_COMPONENT_B_BIT : 0)
                | (alpha ? VK_COLOR_COMPONENT_A_BIT : 0);
    }

    public static void frontFace(int direction) {
        frontFace = direction;
    }

    public static void cullFace(int side) {
        culledFace = side;
    }

    public static void polygonOffset(float slope, float units) {
        offsetSlope = slope;
        offsetUnits = units;
    }

    public static void viewport(int x, int y, int width, int height) {
        put(viewport, x, y, width, height);
    }

    public static void scissor(int x, int y, int width, int height) {
        put(scissor, x, y, width, height);
    }

    private static void put(int[] area, int x, int y, int width, int height) {
        area[0] = x;
        area[1] = y;
        area[2] = width;
        area[3] = height;
    }

    public static void clearColor(float red, float green, float blue, float alpha) {
        clearRed = red;
        clearGreen = green;
        clearBlue = blue;
        clearAlpha = alpha;
    }

    public static void clearDepth(double depth) {
        clearDepth = (float) depth;
    }

    public static void pixelStorei(int parameter, int bytes) {
        // Pixels have four bytes, so rows never have gaps between them.
        boolean isAlignment = parameter == GL_PACK_ALIGNMENT || parameter == GL_UNPACK_ALIGNMENT;
        need(isAlignment && (bytes == 1 || bytes == 4), "glPixelStorei " + parameter + " " + bytes);
    }

    // ---- Questions.

    /** Everything is fine. Everything is always fucking fine. (Vulkan's errors are thrown where they happen.) */
    public static int getError() {
        return GL_NO_ERROR;
    }

    public static String getString(int parameter) {
        return switch (parameter) {
            case GL_VENDOR -> "Vulkan";
            case GL_RENDERER -> gpu.name;
            default -> "Vulkan 1.3";
        };
    }

    public static int getInteger(int parameter) {
        return switch (parameter) {
            case GL_MAJOR_VERSION -> 4;
            case GL_MINOR_VERSION -> 1;
            case GL_MAX_TEXTURE_SIZE -> gpu.maxImageSize;
            case GL_MAX_COLOR_ATTACHMENTS, GL_MAX_DRAW_BUFFERS -> 8;
            case GL_MAX_VERTEX_ATTRIBS -> VertexArray.MAX_ATTRIBUTES;
            case GL_MAX_TEXTURE_IMAGE_UNITS, GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS -> boundTextures.length;
            case GL_MAX_SAMPLES -> 1;
            case GL_UNIFORM_BUFFER_OFFSET_ALIGNMENT -> gpu.uniformAlignment;
            case GL_CURRENT_PROGRAM -> program;
            case GL_ARRAY_BUFFER_BINDING -> boundBuffers.get(GL_ARRAY_BUFFER);
            case GL_DRAW_FRAMEBUFFER_BINDING -> drawFramebuffer;
            case GL_READ_FRAMEBUFFER_BINDING -> readFramebuffer;
            case GL_ACTIVE_TEXTURE -> GL_TEXTURE0 + textureUnit;
            case GL_TEXTURE_BINDING_2D -> boundTextures[textureUnit];
            case GL_VIEWPORT -> viewport[0];
            case GL_SCISSOR_BOX -> scissor[0];
            case GL_BLEND_SRC, GL_BLEND_SRC_RGB -> PipelineState.colorFactor(blendSource);
            case GL_BLEND_DST, GL_BLEND_DST_RGB -> PipelineState.colorFactor(blendDestination);
            case GL_BLEND_SRC_ALPHA -> PipelineState.alphaFactor(blendSource);
            case GL_BLEND_DST_ALPHA -> PipelineState.alphaFactor(blendDestination);
            case GL_DEPTH_FUNC -> depthFunction;
            case GL_CULL_FACE_MODE -> culledFace;
            case GL_FRONT_FACE -> frontFace;
            default -> 0;
        };
    }

    public static void getIntegerv(int parameter, IntBuffer out) {
        int[] values = new int[parameter == GL_VIEWPORT || parameter == GL_SCISSOR_BOX ? 4 : 1];
        getIntegerv(parameter, values);
        out.put(out.position(), values);
    }

    public static void getIntegerv(int parameter, int[] out) {
        switch (parameter) {
            case GL_VIEWPORT -> System.arraycopy(viewport, 0, out, 0, 4);
            case GL_SCISSOR_BOX -> System.arraycopy(scissor, 0, out, 0, 4);
            default -> out[0] = getInteger(parameter);
        }
    }

    // ---- Waiting for the GPU.

    public static void finish() {
        submissions.finish();
    }

    public static long fenceSync(int condition, int flags) {
        return 1;
    }

    /** Whatever the game reads after this waits for the GPU by itself. */
    public static int clientWaitSync(long fence, int flags, long nanoseconds) {
        return GL_ALREADY_SIGNALED;
    }

    public static void deleteSync(long fence) {}

    // ---- Textures.

    public static int genTextures() {
        int id = newNumber();
        textures.put(id, new VulkanTexture());
        return id;
    }

    public static void deleteTextures(int id) {
        if (id == 0) return;
        var texture = textures.remove(id);
        if (texture != null) texture.release();
        for (int unit = 0; unit < boundTextures.length; unit++) {
            if (boundTextures[unit] == id) boundTextures[unit] = 0;
        }
    }

    public static void deleteTextures(IntBuffer ids) {
        for (int i = ids.position(); i < ids.limit(); i++) deleteTextures(ids.get(i));
    }

    public static void activeTexture(int unit) {
        textureUnit = unit - GL_TEXTURE0;
    }

    public static void bindTexture(int kind, int id) {
        boundTextures[textureUnit] = id;
    }

    public static void texParameteri(int kind, int parameter, int value) {
        currentTexture().setParameter(parameter, value);
    }

    public static void texParameterf(int kind, int parameter, float value) {
        if (parameter == GL_TEXTURE_LOD_BIAS) currentTexture().setMipmapBias(value);
        else texParameteri(kind, parameter, (int) value);
    }

    public static void texParameteriv(int kind, int parameter, int[] values) {
        texParameteri(kind, parameter, values[0]);
    }

    public static void texParameterfv(int kind, int parameter, float[] values) {
        texParameterf(kind, parameter, values[0]);
    }

    public static int getTexParameteri(int kind, int parameter) {
        return currentTexture().getParameter(parameter);
    }

    public static int getTexLevelParameteri(int kind, int level, int parameter) {
        var texture = currentTexture();
        if (level >= texture.levels) return 0;
        return switch (parameter) {
            case GL_TEXTURE_WIDTH -> texture.width(level);
            case GL_TEXTURE_HEIGHT -> texture.height(level);
            default -> 0;
        };
    }

    /** The VkFormat to use for one of OpenGL's. Every GPU supports these. */
    private static int vulkanFormat(int format) {
        return switch (format) {
            case GL_DEPTH_COMPONENT,
                    GL_DEPTH_COMPONENT16,
                    GL_DEPTH_COMPONENT24,
                    GL_DEPTH_COMPONENT32,
                    GL_DEPTH_COMPONENT32F,
                    GL_DEPTH24_STENCIL8 -> VK_FORMAT_D32_SFLOAT;
            case GL_RGBA16F -> VK_FORMAT_R16G16B16A16_SFLOAT;
            case GL_RGBA32F -> VK_FORMAT_R32G32B32A32_SFLOAT;
            default -> VK_FORMAT_R8G8B8A8_UNORM;
        };
    }

    public static void texImage2D(
            int kind,
            int level,
            int format,
            int width,
            int height,
            int border,
            int pixelFormat,
            int type,
            ByteBuffer pixels) {
        if (width <= 0 || height <= 0) return;
        var texture = currentTexture();
        // Textures without pixels are for framebuffers, which have no mipmaps.
        if (level == 0) texture.allocate(width, height, vulkanFormat(format), pixels != null);
        texture.upload(level, 0, 0, width, height, pixelFormat, pixels);
    }

    public static void texImage2D(
            int kind,
            int level,
            int format,
            int width,
            int height,
            int border,
            int pixelFormat,
            int type,
            long pixels) {
        texImage2D(
                kind,
                level,
                format,
                width,
                height,
                border,
                pixelFormat,
                type,
                pixels == 0 ? null : MemoryUtil.memByteBuffer(pixels, width * height * 4));
    }

    public static void texSubImage2D(
            int kind, int level, int x, int y, int width, int height, int pixelFormat, int type, ByteBuffer pixels) {
        currentTexture().upload(level, x, y, width, height, pixelFormat, pixels);
    }

    public static void texImage2DMultisample(
            int kind, int samples, int format, int width, int height, boolean fixedLocations) {
        requireOneSample(samples);
        currentTexture().allocate(width, height, vulkanFormat(format), false);
    }

    private static void requireOneSample(int samples) {
        need(samples <= 1, "several samples per pixel are not supported");
    }

    public static void getTexImage(int kind, int level, int pixelFormat, int type, ByteBuffer out) {
        var texture = currentTexture();
        texture.read(level, 0, 0, texture.width(level), texture.height(level), out);
    }

    // ---- Framebuffers.

    public static int genFramebuffers() {
        int id = newNumber();
        framebuffers.put(id, new RenderTarget());
        return id;
    }

    public static void deleteFramebuffers(int id) {
        if (id != 0) framebuffers.remove(id);
        if (readFramebuffer == id) readFramebuffer = 0;
        if (drawFramebuffer == id) drawFramebuffer = 0;
    }

    /** GL_FRAMEBUFFER stands for both. */
    public static void bindFramebuffer(int kind, int id) {
        if (kind != GL_DRAW_FRAMEBUFFER) readFramebuffer = id;
        if (kind != GL_READ_FRAMEBUFFER) drawFramebuffer = id;
    }

    private static RenderTarget boundFramebuffer(int kind) {
        return framebuffers.get(kind == GL_READ_FRAMEBUFFER ? readFramebuffer : drawFramebuffer);
    }

    public static int checkFramebufferStatus(int kind) {
        var framebuffer = boundFramebuffer(kind);
        boolean isComplete = framebuffer != null && framebuffer.main() != null;
        return isComplete ? GL_FRAMEBUFFER_COMPLETE : GL_FRAMEBUFFER_INCOMPLETE_MISSING_ATTACHMENT;
    }

    public static void framebufferTexture2D(int kind, int attachment, int textureKind, int texture, int level) {
        var framebuffer = boundFramebuffer(kind);
        var image = texture == 0 ? null : textures.get(texture);
        switch (attachment) {
            case GL_COLOR_ATTACHMENT0 -> framebuffer.color = image;
            case GL_DEPTH_ATTACHMENT, GL_DEPTH_STENCIL_ATTACHMENT -> framebuffer.depth = image;
            default -> throw new IllegalStateException("framebuffer attachment " + attachment);
        }
    }

    public static int genRenderbuffers() {
        return genTextures();
    }

    public static void deleteRenderbuffers(int id) {
        deleteTextures(id);
    }

    public static void bindRenderbuffer(int kind, int id) {
        renderbuffer = id;
    }

    public static void renderbufferStorage(int kind, int format, int width, int height) {
        textures.get(renderbuffer).allocate(width, height, vulkanFormat(format), false);
    }

    public static void renderbufferStorageMultisample(int kind, int samples, int format, int width, int height) {
        requireOneSample(samples);
        renderbufferStorage(kind, format, width, height);
    }

    public static void framebufferRenderbuffer(int kind, int attachment, int renderbufferKind, int id) {
        framebufferTexture2D(kind, attachment, renderbufferKind, id, 0);
    }

    public static void clear(int bits) {
        RenderPasses.clear(bits);
    }

    public static void blitFramebuffer(
            int fromX0,
            int fromY0,
            int fromX1,
            int fromY1,
            int toX0,
            int toY0,
            int toX1,
            int toY1,
            int bits,
            int filter) {
        RenderPasses.end();
        var from = RenderTargets.of(readFramebuffer);
        var to = RenderTargets.of(drawFramebuffer);
        if (from.isWindow()) {
            fromY0 = from.color.height - fromY0;
            fromY1 = from.color.height - fromY1;
        }
        if (to.isWindow()) {
            toY0 = to.color.height - toY0;
            toY1 = to.color.height - toY1;
        }
        try (var stack = MemoryStack.stackPush()) {
            var area = VkImageBlit.calloc(1, stack);
            area.get(0).srcOffsets(0).set(fromX0, fromY0, 0);
            area.get(0).srcOffsets(1).set(fromX1, fromY1, 1);
            area.get(0).dstOffsets(0).set(toX0, toY0, 0);
            area.get(0).dstOffsets(1).set(toX1, toY1, 1);
            int colorFilter = filter == GL_LINEAR ? VK_FILTER_LINEAR : VK_FILTER_NEAREST;
            if ((bits & GL_COLOR_BUFFER_BIT) != 0) VulkanTexture.blit(from.color, to.color, area, colorFilter);
            if ((bits & GL_DEPTH_BUFFER_BIT) != 0) VulkanTexture.blit(from.depth, to.depth, area, VK_FILTER_NEAREST);
        }
    }

    public static void readBuffer(int attachment) {
        need(attachment == GL_BACK || attachment == GL_COLOR_ATTACHMENT0, "glReadBuffer " + attachment);
    }

    public static void readPixels(int x, int y, int width, int height, int pixelFormat, int type, ByteBuffer out) {
        var target = RenderTargets.of(readFramebuffer);
        var texture = pixelFormat == GL_DEPTH_COMPONENT ? target.depth : target.color;
        int start = out.position(), bytes = width * height * 4;
        if (target.isWindow()) {
            texture.read(0, x, texture.height - y - height, width, height, out);
            flipRows(out, start, width, height);
        } else {
            texture.read(0, x, y, width, height, out);
        }
        // Only the window's image has blue first and red third.
        boolean wantsBlueFirst = pixelFormat == GL_BGRA;
        if (wantsBlueFirst != texture.isOfWindow) {
            for (int i = start; i < start + bytes; i += 4) {
                byte first = out.get(i);
                out.put(i, out.get(i + 2)).put(i + 2, first);
            }
        }
    }

    private static void flipRows(ByteBuffer pixels, int start, int width, int height) {
        for (int row = 0; row < height / 2; row++) {
            int upper = start + row * width * 4, lower = start + (height - 1 - row) * width * 4;
            for (int i = 0; i < width * 4; i += 4) {
                int pixel = pixels.getInt(upper + i);
                pixels.putInt(upper + i, pixels.getInt(lower + i)).putInt(lower + i, pixel);
            }
        }
    }

    /** With 0 for the address, the pixels go to the bound buffer. */
    public static void readPixels(int x, int y, int width, int height, int pixelFormat, int type, long out) {
        int bytes = width * height * 4;
        ByteBuffer to;
        if (out == 0) {
            var buffer = currentBuffer(GL_PIXEL_PACK_BUFFER);
            buffer.useOwnMemory(bytes);
            to = buffer.contents;
        } else {
            to = MemoryUtil.memByteBuffer(out, bytes);
        }
        readPixels(x, y, width, height, pixelFormat, type, to);
    }

    // ---- Buffers.

    public static int genBuffers() {
        int id = newNumber();
        buffers.put(id, new OpenGlBuffer());
        return id;
    }

    public static void genBuffers(int[] ids) {
        for (int i = 0; i < ids.length; i++) ids[i] = genBuffers();
    }

    public static void deleteBuffers(int id) {
        var buffer = buffers.remove(id);
        if (buffer != null) buffer.free();
    }

    public static void bindBuffer(int kind, int id) {
        boundBuffers.put(kind, id);
    }

    public static void bindBufferRange(int kind, int slot, int id, long offset, long size) {
        uniformBuffers[slot] = buffers.get(id);
        uniformOffsets[slot] = Math.toIntExact(offset);
        uniformSizes[slot] = Math.toIntExact(size);
        bindBuffer(kind, id);
    }

    public static void bufferData(int kind, long size, int usage) {
        var buffer = currentBuffer(kind);
        buffer.free();
        buffer.size = Math.toIntExact(size);
        if (size == 0) return;
        if (kind == GL_UNIFORM_BUFFER || kind == GL_PIXEL_PACK_BUFFER) buffer.useOwnMemory(buffer.size);
        else buffer.storage = gpu.memory.createLocal(buffer.size);
    }

    public static void bufferData(int kind, ByteBuffer data, int usage) {
        int size = data.remaining();
        if (size == 0) return;
        if (kind != GL_ARRAY_BUFFER) {
            bufferData(kind, size, usage);
            bufferSubData(kind, 0, data);
            return;
        }
        var buffer = currentBuffer(kind);
        boolean isStatic = usage == GL_STATIC_DRAW;
        boolean hasRoom = buffer.contents != null && buffer.contents.capacity() >= size;
        if (isStatic || buffer.awaitsLayout || !hasRoom) {
            buffer.free();
            buffer.usePooledMemory(size);
        }
        buffer.awaitsLayout = isStatic;
        buffer.contents.put(0, data, data.position(), size);
        buffer.size = size;
        buffer.changed();
    }

    public static void bufferData(int kind, float[] data, int usage) {
        var bytes = ByteBuffer.allocate(data.length * Float.BYTES).order(ByteOrder.nativeOrder());
        bytes.asFloatBuffer().put(data);
        bufferData(kind, bytes, usage);
    }

    public static void bufferSubData(int kind, long offset, ByteBuffer data) {
        var buffer = currentBuffer(kind);
        int size = data.remaining();
        if (size == 0) return;
        if (buffer.contents != null) {
            buffer.contents.put((int) offset, data, data.position(), size);
            buffer.changed();
            return;
        }
        int from = submissions.reserve(size, 16);
        submissions.data().put(from, data, data.position(), size);
        BufferCopies.add(submissions.uploads().id, buffer.storage.id, from, offset, size);
    }

    public static void copyBufferSubData(int fromKind, int toKind, long fromOffset, long toOffset, long size) {
        if (size <= 0) return;
        var from = currentBuffer(fromKind);
        var to = currentBuffer(toKind);
        // Vulkan may do copies of one group in any order, and this one can read parameter another one has written.
        BufferCopies.finish();
        BufferCopies.add(from.storage.id, to.storage.id, fromOffset, toOffset, size);
        BufferCopies.finish();
    }

    public static ByteBuffer mapBuffer(int kind, int access) {
        var buffer = currentBuffer(kind);
        buffer.keepFromPool();
        return buffer.contents;
    }

    public static boolean unmapBuffer(int kind) {
        currentBuffer(kind).changed();
        return true;
    }

    public static void getBufferSubData(int kind, long offset, ByteBuffer out) {
        var buffer = currentBuffer(kind);
        int size = out.remaining();
        if (buffer.contents != null) {
            out.put(out.position(), buffer.contents, (int) offset, size);
            return;
        }
        var copy = gpu.memory.createMapped(size);
        try {
            BufferCopies.add(buffer.storage.id, copy.id, offset, 0, size);
            submissions.finish();
            out.put(out.position(), copy.mapped, 0, size);
        } finally {
            copy.free();
        }
    }

    // ---- Vertices.

    public static int genVertexArrays() {
        int id = newNumber();
        vertexArrays.put(id, new VertexArray());
        return id;
    }

    public static void genVertexArrays(int[] ids) {
        for (int i = 0; i < ids.length; i++) ids[i] = genVertexArrays();
    }

    public static void deleteVertexArrays(int id) {
        if (id != 0) vertexArrays.remove(id);
    }

    public static void bindVertexArray(int id) {
        vertexArray = id;
    }

    private static VertexAttribute attribute(int location) {
        return vertexArrays.get(vertexArray).attributes[location];
    }

    public static void enableVertexAttribArray(int location) {
        attribute(location).enabled = true;
    }

    public static void disableVertexAttribArray(int location) {
        attribute(location).enabled = false;
    }

    public static void vertexAttribDivisor(int location, int divisor) {
        attribute(location).divisor = divisor;
    }

    public static void vertexAttribPointer(
            int location, int width, int type, boolean normalized, int stride, long offset) {
        var attribute = attribute(location);
        attribute.buffer = currentBuffer(GL_ARRAY_BUFFER);
        attribute.width = width;
        attribute.type = type;
        attribute.normalized = normalized;
        attribute.stride = stride != 0 ? stride : width * componentBytes(type);
        attribute.offset = Math.toIntExact(offset);
    }

    private static int componentBytes(int type) {
        return switch (type) {
            case GL_FLOAT, GL_INT, GL_UNSIGNED_INT -> 4;
            case GL_SHORT, GL_UNSIGNED_SHORT -> 2;
            default -> 1;
        };
    }

    public static void vertexAttrib1f(int location, float x) {
        vertexAttrib4f(location, x, 0, 0, 1);
    }

    public static void vertexAttrib3f(int location, float x, float y, float z) {
        vertexAttrib4f(location, x, y, z, 1);
    }

    public static void vertexAttrib4f(int location, float x, float y, float z, float w) {
        float[] value = attributeValues[location];
        value[0] = x;
        value[1] = y;
        value[2] = z;
        value[3] = w;
    }

    // ---- Shaders.

    public static int createShader(int type) {
        int id = newNumber();
        shaders.put(id, new ShaderProgram.Stage(type));
        return id;
    }

    public static void shaderSource(int shader, CharSequence source) {
        shaders.get(shader).source = source.toString();
    }

    /** Only {@link #linkProgram} compiles it, because that depends on the other stages. */
    public static void compileShader(int shader) {
        need(shaders.get(shader).source != null, "shader without source");
    }

    public static int getShaderi(int shader, int parameter) {
        return parameter == GL_COMPILE_STATUS && shaders.containsKey(shader) ? GL_TRUE : 0;
    }

    public static String getShaderInfoLog(int shader, int length) {
        return "";
    }

    public static void deleteShader(int shader) {
        shaders.remove(shader);
    }

    public static int createProgram() {
        int id = newNumber();
        programs.put(id, new ShaderProgram());
        return id;
    }

    public static void attachShader(int program, int shader) {
        programs.get(program).stages.add(shaders.get(shader));
    }

    public static void linkProgram(int program) {
        programs.get(program).link();
    }

    public static int getProgrami(int program, int parameter) {
        return parameter == GL_LINK_STATUS && programs.containsKey(program) ? GL_TRUE : 0;
    }

    public static String getProgramInfoLog(int program, int length) {
        return "";
    }

    public static void deleteProgram(int id) {
        var old = programs.remove(id);
        if (old == null) return;
        pipelines.drop(old);
        old.release();
    }

    public static void useProgram(int id) {
        program = id;
    }

    // ---- Uniforms. A location is an offset, or a texture from ShaderProgram.FIRST_TEXTURE on, or -1.

    public static int getUniformLocation(int program, CharSequence name) {
        return programs.get(program).uniformLocations.getOrDefault(name.toString(), -1);
    }

    public static int getUniformBlockIndex(int program, CharSequence name) {
        for (int i = 0; i < ShaderProgram.BLOCKS.length; i++) {
            if (programs.get(program).usesBlock[i] && ShaderProgram.BLOCKS[i].contentEquals(name)) return i;
        }
        return GL_INVALID_INDEX;
    }

    public static void uniformBlockBinding(int program, int block, int slot) {
        if (block != GL_INVALID_INDEX) programs.get(program).blockSlots[block] = slot;
    }

    private static ByteBuffer changeUniforms() {
        var current = currentProgram();
        current.uniformsChanged = true;
        return current.uniforms;
    }

    public static void uniform1i(int location, int x) {
        if (location >= ShaderProgram.FIRST_TEXTURE) {
            currentProgram().textureUnits[location - ShaderProgram.FIRST_TEXTURE] = x;
        } else {
            uniform(location, x);
        }
    }

    public static void uniform2i(int location, int x, int y) {
        uniform(location, x, y);
    }

    public static void uniform3i(int location, int x, int y, int z) {
        uniform(location, x, y, z);
    }

    public static void uniform4i(int location, int x, int y, int z, int w) {
        uniform(location, x, y, z, w);
    }

    private static void uniform(int location, int... values) {
        if (location < 0) return;
        ByteBuffer uniforms = changeUniforms();
        for (int i = 0; i < values.length; i++) uniforms.putInt(location + i * Integer.BYTES, values[i]);
    }

    public static void uniform1f(int location, float x) {
        uniform(location, x);
    }

    public static void uniform2f(int location, float x, float y) {
        uniform(location, x, y);
    }

    public static void uniform3f(int location, float x, float y, float z) {
        uniform(location, x, y, z);
    }

    public static void uniform4f(int location, float x, float y, float z, float w) {
        uniform(location, x, y, z, w);
    }

    private static void uniform(int location, float... values) {
        if (location < 0) return;
        ByteBuffer uniforms = changeUniforms();
        for (int i = 0; i < values.length; i++) uniforms.putFloat(location + i * Float.BYTES, values[i]);
    }

    public static void uniformMatrix4fv(int location, boolean transpose, FloatBuffer matrix) {
        if (location < 0) return;
        ByteBuffer uniforms = changeUniforms();
        for (int i = 0; i < 16; i++) {
            int row = i / 4, column = i % 4;
            int source = transpose ? column * 4 + row : i;
            uniforms.putFloat(location + i * Float.BYTES, matrix.get(matrix.position() + source));
        }
    }

    public static void getUniformfv(int program, int location, float[] out) {
        var uniforms = programs.get(program).uniforms;
        for (int i = 0; i < out.length; i++) out[i] = uniforms.getFloat(location + i * Float.BYTES);
    }

    // ---- Drawing.

    public static void drawArrays(int mode, int first, int count) {
        drawArraysInstanced(mode, first, count, 1);
    }

    public static void drawArraysInstanced(int mode, int first, int count, int instances) {
        if (count > 0 && instances > 0) draws.draw(mode, first, count, instances);
    }

    /** BTA only does this for its own chunks, which stay empty with this renderer. */
    public static void multiDrawArrays(int mode, IntBuffer firsts, IntBuffer counts) {
        for (int i = 0; i < firsts.remaining(); i++) {
            drawArrays(mode, firsts.get(firsts.position() + i), counts.get(counts.position() + i));
        }
    }
}
