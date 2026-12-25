package btaoptimisations.vulkan;

import java.nio.ByteBuffer;
import org.joml.Matrix4dc;
import org.joml.Matrix4fc;
import org.joml.Vector4fc;

/**
 * Fills in a program's uniform block from the first member to the last, so it has to go in the order of the
 * declaration. The rules of std140 say that a vec4 or a matrix has to begin at a multiple of 16 bytes.
 */
final class UniformWriter {
    private final ByteBuffer to;
    private int offset;
    private final float[] cells = new float[16];

    UniformWriter(ShaderProgram program) {
        to = program.uniforms;
        program.uniformsChanged = true;
    }

    UniformWriter floats(float a, float b) {
        to.putFloat(offset, a).putFloat(offset + 4, b);
        offset += 8;
        return this;
    }

    UniformWriter floats(float a, float b, float c, float d) {
        return floats(a, b).floats(c, d);
    }

    UniformWriter floats(Vector4fc values) {
        return floats(values.x(), values.y(), values.z(), values.w());
    }

    UniformWriter matrix(Matrix4fc matrix) {
        return cells(matrix.get(cells));
    }

    UniformWriter matrix(Matrix4dc matrix) {
        return cells(matrix.get(cells));
    }

    private UniformWriter cells(float[] values) {
        for (float value : values) {
            to.putFloat(offset, value);
            offset += 4;
        }
        return this;
    }

    /** How many bytes have been written. */
    int length() {
        return offset;
    }
}
