package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.PipelineState.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL11.*;

import org.junit.jupiter.api.Test;

class VertexArrayTest {
    private static VertexAttribute pointer(
            VertexArray array, int location, OpenGlBuffer buffer, int stride, int offset, int type, int width) {
        var attribute = array.attributes[location];
        attribute.enabled = true;
        attribute.buffer = buffer;
        attribute.stride = stride;
        attribute.offset = offset;
        attribute.type = type;
        attribute.width = width;
        attribute.normalized = type == GL_BYTE;
        return attribute;
    }

    @Test
    void everyBindingCoversTheLastCornerOfTheHelmet() {
        // Dragonfly's helmet has six faces, two triangles per face, three vertices per triangle.
        var array = new VertexArray();
        var buffer = new OpenGlBuffer();
        buffer.storedStride = 28;
        pointer(array, 0, buffer, 27, 0, GL_FLOAT, 3);
        pointer(array, 1, buffer, 27, 12, GL_FLOAT, 2);
        pointer(array, 2, buffer, 27, 20, GL_BYTE, 3);
        pointer(array, 3, buffer, 27, 23, GL_FLOAT, 1);
        var layout = array.layout(15);
        int[] offsets = {0, 12, 20, 24};
        for (int location = 0; location < offsets.length; location++) {
            int binding = array.attributes[location].bindingOffset(layout.offsets(), location);
            int stride = byteOf(layout.strides(), location);
            assertEquals(36, (36 * 28 - binding) / stride, "complete vertices at location " + location);
            assertEquals(35 * 28 + offsets[location], binding + 35 * stride + byteOf(layout.offsets(), location));
        }
        for (var state : CommonPipelines.offscreen(44, 126).entities()) {
            assertEquals(state.vertexFormats(), layout.formats());
            assertEquals(state.vertexStrides(), layout.strides());
            assertEquals(state.vertexOffsets(), layout.offsets());
        }
    }

    @Test
    void skippedGlyphsDoNotMakeANewPipeline() {
        var array = new VertexArray();
        var buffer = new OpenGlBuffer();
        buffer.useOwnMemory(1024);
        var colour = pointer(array, 3, buffer, 17, 10, GL_UNSIGNED_BYTE, 4);
        colour.divisor = 1;
        var first = array.layout(8);
        colour.offset += 9 * 17;
        var later = array.layout(8);
        assertEquals(first, later);
        assertEquals(20 | PER_INSTANCE, byteOf(later.strides(), 3));
        assertEquals(10, byteOf(later.offsets(), 3));
        assertEquals(9 * 20, colour.bindingOffset(later.offsets(), 3));
        colour.enabled = false;
        assertEquals(0, array.layout(8).offsets());
    }

    @Test
    void fieldOffsetDistinguishesOtherwiseIdenticalLayouts() {
        var array = new VertexArray();
        var buffer = new OpenGlBuffer();
        var uv = pointer(array, 2, buffer, 24, 12, GL_FLOAT, 2);
        var first = array.layout(4);
        uv.offset = 16;
        var second = array.layout(4);
        assertNotEquals(
                into(44, 126).vertices(first).build(),
                into(44, 126).vertices(second).build());
        assertEquals(
                second.offsets(),
                into(44, 126).vertices(second).build().withFeatures(1).vertexOffsets());
    }
}
