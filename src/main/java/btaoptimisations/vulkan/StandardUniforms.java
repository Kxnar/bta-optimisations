package btaoptimisations.vulkan;

import btaoptimisations.startup.Audit;
import java.nio.FloatBuffer;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.shader.ShaderHelper;
import net.minecraft.core.util.helper.Color;
import org.joml.Matrix4fc;
import org.joml.Vector4fc;

/**
 * The uniforms that BTA sets before every single draw, in {@code GLRenderer.globalSetUniforms}. BTA works out all of them
 * and looks each one up by its name, although most shaders only have a few. This remembers where a program has them, and
 * leaves out the others.
 */
public final class StandardUniforms {
    private static final int ABSENT = -1;

    private final ShaderProgram program;
    /** The same memory as {@link ShaderProgram#uniforms}, but positions count floats and not bytes. */
    private final FloatBuffer values;

    private final float[] cells = new float[16];

    // The position of each uniform, or ABSENT.
    private final int model, texture, normalTransform;
    private final int lightMapStrength, alphaTest, colour, celestialAngle, currentTick, partialTick, seconds;
    private final int lineWidth, viewportSize;
    private final int ambientLight, firstPosition, secondPosition, firstDiffuse, secondDiffuse;

    StandardUniforms(ShaderProgram program) {
        this.program = program;
        values = program.uniforms.asFloatBuffer();
        model = position("model");
        texture = position("texture");
        normalTransform = position("normalTransform");
        lightMapStrength = position("uLightMapStrength");
        alphaTest = position("uAlphaTest");
        colour = position("uColor");
        celestialAngle = position("uCelestialAngle");
        currentTick = position("uCurrentTick");
        partialTick = position("uPartialTick");
        seconds = position("frameTimeCounter");
        lineWidth = position("uLineWidth");
        viewportSize = position("uViewPortSize");
        ambientLight = position("lightModelAmbient");
        firstPosition = position("lightSourcePosition1");
        secondPosition = position("lightSourcePosition2");
        firstDiffuse = position("lightSourceDiffuse1");
        secondDiffuse = position("lightSourceDiffuse2");
    }

    private int position(String name) {
        int location = program.uniformLocations.getOrDefault(name, ABSENT);
        boolean isTexture = location >= ShaderProgram.FIRST_TEXTURE;
        return location == ABSENT || isTexture ? ABSENT : location / Float.BYTES;
    }

    /**
     * Sets them all for the current program.
     * @return false if there is none, or if BTA should do it as well for {@link #compareWithBta}
     */
    public static boolean set() {
        var program = OpenGlState.currentProgram();
        if (program == null) return false;
        if (program.standardUniforms == null) program.standardUniforms = new StandardUniforms(program);
        program.standardUniforms.write(Minecraft.getMinecraft());
        if (Audit.ON) toCompare = program.uniforms.array().clone();
        return !Audit.ON;
    }

    private void write(Minecraft mc) {
        program.uniformsChanged = true;
        put(model, GLRenderer.modelM4f());
        put(texture, GLRenderer.textureM4f());
        put(normalTransform, GLRenderer.globalGetNormalTransformMatrix());

        float partialTicks = mc.timer.partialTicks;
        if (lightMapStrength != ABSENT) values.put(lightMapStrength, GLRenderer.getLightMapStrength());
        if (alphaTest != ABSENT) values.put(alphaTest, GLRenderer.getAlphaTest());
        if (colour != ABSENT) putColour(GLRenderer.getColor());
        if (celestialAngle != ABSENT) {
            var world = mc.currentWorld;
            values.put(celestialAngle, world == null ? 0 : world.getCelestialAngle(partialTicks));
        }
        if (currentTick != ABSENT) values.put(currentTick, mc.ticksRan + partialTicks);
        if (partialTick != ABSENT) values.put(partialTick, partialTicks);
        if (seconds != ABSENT) values.put(seconds, ShaderHelper.getFrameTimeCounter());
        if (lineWidth != ABSENT) values.put(lineWidth, GLRenderer.getLineWidth());
        if (viewportSize != ABSENT) {
            double scale = GameSettings.RENDER_SCALE.value.scale;
            values.put(viewportSize, (int) (scale * mc.gameWindow.getWidthPixels()));
            values.put(viewportSize + 1, (int) (scale * mc.gameWindow.getHeightPixels()));
        }

        var first = GLRenderer.globalGetLight0();
        var second = GLRenderer.globalGetLight1();
        put(firstPosition, first.position);
        put(secondPosition, second.position);
        if (GLRenderer.globalGetLightEnabled()) {
            put(ambientLight, GLRenderer.globalGetLightModelAmbient());
            put(firstDiffuse, first.diffuse);
            put(secondDiffuse, second.diffuse);
        } else {
            put(ambientLight, 1, 1, 1, 1);
            put(firstDiffuse, 0, 0, 0, 0);
            put(secondDiffuse, 0, 0, 0, 0);
        }
    }

    private void putColour(int argb) {
        put(
                colour,
                Color.redFromInt(argb) / 255f,
                Color.greenFromInt(argb) / 255f,
                Color.blueFromInt(argb) / 255f,
                Color.alphaFromInt(argb) / 255f);
    }

    private void put(int position, Matrix4fc matrix) {
        if (position != ABSENT) values.put(position, matrix.get(cells));
    }

    private void put(int position, Vector4fc vector) {
        put(position, vector.x(), vector.y(), vector.z(), vector.w());
    }

    private void put(int position, float x, float y, float z, float w) {
        if (position == ABSENT) return;
        values.put(position, x).put(position + 1, y).put(position + 2, z).put(position + 3, w);
    }

    // ---- For the audit.

    /** What {@link #set} has written. */
    private static byte[] toCompare;

    /** To be called once BTA has set the same uniforms. */
    public static void compareWithBta() {
        if (toCompare == null) return;
        var program = OpenGlState.currentProgram();
        // Time has gone on since.
        int clock = program.standardUniforms.seconds * Float.BYTES;
        byte[] expected = program.uniforms.array();
        if (clock >= 0) System.arraycopy(expected, clock, toCompare, clock, Float.BYTES);
        Audit.check("uniforms", Arrays.equals(expected, toCompare));
        toCompare = null;
    }
}
