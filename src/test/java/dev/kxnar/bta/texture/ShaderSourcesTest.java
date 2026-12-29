package dev.kxnar.bta.texture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Uses the vertex stages from the pinned client, including their different whitespace. */
class ShaderSourcesTest {
    @ParameterizedTest
    @ValueSource(strings = {"post/post.vsh", "post/base.vsh"})
    void fullscreenNeedsOnlyThePositionEvenAtTheLastCorner(String path) throws IOException {
        String source;
        try (var in = ShaderSourcesTest.class.getResourceAsStream("/shaders/" + path)) {
            source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String result = ShaderSources.fullscreen(path, source);
        assertFalse(result.contains("aTexCoords"));
        assertTrue(result.contains("TexCoords = aPos * 0.5 + 0.5;"));
        assertTrue(result.contains("gl_Position = vec4(aPos, 0.0, 1.0);"));

        String custom = source.replace("= aTexCoords;", "= aTexCoords.yx;");
        assertSame(custom, ShaderSources.fullscreen(path, custom));
        assertSame(source, ShaderSources.fullscreen("other.vsh", source));
    }
}
