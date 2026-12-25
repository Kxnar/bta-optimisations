package btaoptimisations.vulkan;

/**
 * Makes a terrain shader read its vertices from our meshes, see terrain_mesh.glsl. This works for BTA's own, and for
 * those of texture packs as long as they have the same inputs.
 */
final class MeshPacketShader {
    private MeshPacketShader() {}

    /** Declarations in the place of BTA's vertex attributes, whose names all begin with an "a". */
    private static final String INPUTS = """
            BtaCorner btaCorner = btaReadCorner();
            vec3 aPos = btaCorner.position;
            vec3 aColor = btaUnsignedBytes(btaCorner.colour);
            vec3 aNormal = btaSignedBytes(btaCorner.normal);
            vec2 aUV = btaCorner.texturePosition;
            vec2 aLightShade = vec2(btaCorner.shade, btaCorner.light);
        """;

    /** @param source a vertex shader for Vulkan, without BTA's attributes */
    static String from(String source) {
        String main = "void main() {";
        String result = source.replace(main, ShaderFiles.read("terrain_mesh.glsl") + main + "\n" + INPUTS);
        if (ShaderProgram.hasInputs(result)) throw new IllegalStateException("The terrain shader has other inputs");
        return result;
    }
}
