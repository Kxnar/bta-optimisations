package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.PipelineState.PER_INSTANCE;
import static dev.kxnar.bta.vulkan.PipelineState.perLocation;
import static dev.kxnar.bta.vulkan.ShaderFeatures.*;
import static org.lwjgl.opengl.GL11.GL_ONE;
import static org.lwjgl.opengl.GL11.GL_ONE_MINUS_DST_COLOR;
import static org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA;
import static org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_COLOR;
import static org.lwjgl.opengl.GL11.GL_SRC_ALPHA;
import static org.lwjgl.opengl.GL11.GL_ZERO;
import static org.lwjgl.vulkan.VK10.*;

import dev.kxnar.bta.vulkan.PipelineState.VertexLayout;
import java.util.List;

/**
 * The pipelines that nearly every session needs, one method per kind of shader. {@link DrawPipelines} makes them while
 * a world opens. Making one takes milliseconds, which would otherwise hold up the first frame that needs it.
 *
 * <p>A wrong or missing entry only costs time: whatever is not here is made when it is first drawn with.
 */
final class CommonPipelines {
    private static final int VEC2 = VK_FORMAT_R32G32_SFLOAT;
    private static final int VEC3 = VK_FORMAT_R32G32B32_SFLOAT;
    /** Also the format of an attribute that is switched off and has one value for all vertices. */
    private static final int VEC4 = VK_FORMAT_R32G32B32A32_SFLOAT;

    private static final int COLOUR = VK_FORMAT_R8G8B8A8_UNORM;
    private static final int NORMAL = VK_FORMAT_R8G8B8A8_SNORM;
    private static final int BYTE = VK_FORMAT_R8_USCALED;

    private static final VertexLayout POSITION = new VertexLayout(perLocation(VEC3, VEC4), perLocation(12), 0);
    private static final VertexLayout SKY =
            new VertexLayout(perLocation(VEC3, VEC4, 0, VEC4, VEC4), perLocation(12), 0);
    private static final VertexLayout TEXTURED =
            new VertexLayout(perLocation(VEC3, VEC4, VEC2, VEC4, VEC4), perLocation(20, 0, 20), 0);
    private static final VertexLayout INTERFACE =
            new VertexLayout(perLocation(VEC3, VEC4, VEC2), perLocation(20, 0, 20), 0);
    /** Position, texture coordinates, normal and bone. */
    private static final VertexLayout ENTITY = new VertexLayout(
            perLocation(VEC3, VEC2, NORMAL, VK_FORMAT_R32_SFLOAT),
            perLocation(28, 28, 28, 28),
            perLocation(0, 12, 20, 24));
    /** Position, colour, texture coordinates, light and normal. */
    private static final VertexLayout LIT = new VertexLayout(
            perLocation(VEC3, COLOUR, VEC2, BYTE, NORMAL),
            perLocation(28, 28, 28, 28, 28),
            perLocation(0, 12, 16, 24, 25));
    /** A corner from one buffer, and everything about the particle from another. */
    private static final VertexLayout PARTICLE = new VertexLayout(
            perLocation(VEC2, VEC3, VK_FORMAT_R32_SFLOAT, COLOUR, VEC2, VEC2, BYTE),
            perLocation(
                    8,
                    40 | PER_INSTANCE,
                    40 | PER_INSTANCE,
                    40 | PER_INSTANCE,
                    40 | PER_INSTANCE,
                    40 | PER_INSTANCE,
                    40 | PER_INSTANCE),
            perLocation(0, 0, 12, 16, 20, 28, 36));

    private final int colorFormat, depthFormat;
    /** Features of draws that replace pixels, that blend with them, and that only add light. */
    private final int opaque, blended, added;

    /** @param gammaInShaders whether {@link GammaCurve} is in use */
    CommonPipelines(int colorFormat, int depthFormat, boolean gammaInShaders) {
        this.colorFormat = colorFormat;
        this.depthFormat = depthFormat;
        int writes = gammaInShaders ? gamma(GammaCurve.PLAIN) : 0;
        int reads = gammaInShaders ? gamma(GammaCurve.READ) : 0;
        opaque = ColourGrade.FULL | writes;
        blended = ColourGrade.FULL | reads;
        added = ColourGrade.LINEAR | (gammaInShaders ? SKIP_INVISIBLE | reads : 0);
    }

    private PipelineState.Builder draw() {
        return PipelineState.into(colorFormat, depthFormat);
    }

    private PipelineState.Builder translucent() {
        return draw().blend(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA).features(blended);
    }

    List<PipelineState> terrain(boolean mergedQuads, boolean atlasMipmaps) {
        int merged = mergedQuads ? MERGED_QUADS | (atlasMipmaps ? ATLAS_MIPMAPS : 0) : 0;
        int solid = opaque | QUAD_FLAGS | ALPHA_FROM_TEXTURE | FULL_LIGHTMAP;
        int water = QUAD_FLAGS | FULL_LIGHTMAP | merged;
        var ground = draw().pullsVertices().cullBackFaces();
        var lake = translucent().pullsVertices();
        return List.of(
                ground.features(solid).build(),
                ground.features(solid | merged).build(),
                ground.features(solid | merged | NO_HOLES).build(),
                // BTA draws water twice, first for its depth alone.
                lake.colorMask(0).features(opaque | water).build(),
                lake.colorMask(PipelineState.ALL_CHANNELS)
                        .features(blended | water)
                        .build());
    }

    List<PipelineState> clouds() {
        return List.of(translucent().pullsVertices().build());
    }

    List<PipelineState> sky() {
        return List.of(draw().vertices(SKY)
                .cullBackFaces()
                .withoutDepthWrite()
                .features(opaque)
                .onlyBackground()
                .build());
    }

    /** The outline of the block that the player looks at. */
    List<PipelineState> lines() {
        var line = draw().vertices(POSITION)
                .cullBackFaces()
                .withoutDepthWrite()
                .blend(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
                .features(opaque);
        return List.of(
                line.topology(VK_PRIMITIVE_TOPOLOGY_LINE_LIST).build(),
                line.topology(VK_PRIMITIVE_TOPOLOGY_LINE_STRIP).build());
    }

    List<PipelineState> entities() {
        return List.of(
                translucent()
                        .vertices(ENTITY)
                        .cullBackFaces()
                        .depthCompare(VK_COMPARE_OP_LESS)
                        .build(),
                translucent().vertices(ENTITY).build());
    }

    List<PipelineState> particles() {
        return List.of(translucent()
                .vertices(PARTICLE)
                .topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP)
                .cullBackFaces()
                .depthCompare(VK_COMPARE_OP_LESS)
                .features(opaque)
                .build());
    }

    /** The sun and moon, and whatever else BTA draws with its general world shader. */
    List<PipelineState> world() {
        return List.of(
                draw().vertices(TEXTURED)
                        .cullBackFaces()
                        .withoutDepthWrite()
                        .blend(GL_SRC_ALPHA, GL_ONE)
                        .features(added)
                        .onlyBackground()
                        .build(),
                draw().vertices(TEXTURED).features(opaque).build(),
                translucent().vertices(LIT).build());
    }

    /** Items in the hotbar and inventory. */
    List<PipelineState> items() {
        return List.of(translucent().vertices(LIT).cullBackFaces().features(0).build());
    }

    /** The dark edges of the screen, and the crosshair. */
    List<PipelineState> interfaceElements() {
        return List.of(
                draw().vertices(INTERFACE)
                        .withoutDepthTest()
                        .blend(GL_ZERO, GL_ONE_MINUS_SRC_COLOR)
                        .build(),
                draw().vertices(INTERFACE)
                        .blend(GL_ONE_MINUS_DST_COLOR, GL_ONE_MINUS_SRC_COLOR)
                        .build());
    }
}
