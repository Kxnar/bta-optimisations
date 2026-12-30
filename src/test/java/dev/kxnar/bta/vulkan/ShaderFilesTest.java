package dev.kxnar.bta.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Compiles our shaders in the same way as the game, which only does so once it needs them. */
class ShaderFilesTest {
    static List<String> shaders() throws IOException, URISyntaxException {
        var folder =
                Path.of(ShaderFiles.class.getResource("terrain.vert").toURI()).getParent();
        try (var files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString())
                    .filter(name -> name.endsWith(".vert") || name.endsWith(".frag"))
                    .sorted()
                    .toList();
        }
    }

    @ParameterizedTest
    @MethodSource("shaders")
    void compiles(String name) {
        String source = ShaderFiles.read(name);
        assertEquals("", problems(source, name));
        if (name.equals("occlusion_test.frag"))
            assertEquals("", problems(TerrainShaders.withSubgroupVote(source), name));
        // With this, passes.glsl reads the picture that is there already.
        if (source.contains("BTA_READ")) assertEquals("", problems(GammaCurve.withPixelBelow(source), name));
    }

    @Test
    void reportsMistakes() {
        assertTrue(problems("#version 450\nvoid main() { int shared; }", "mistake.vert")
                .contains("mistake.vert:2"));
    }

    private static String problems(String source, String name) {
        long compiler = shaderc_compiler_initialize(), options = shaderc_compile_options_initialize();
        shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
        int kind = name.endsWith(".vert") ? shaderc_vertex_shader : shaderc_fragment_shader;
        long result = shaderc_compile_into_spv(compiler, source, kind, name, "main", options);
        try {
            return shaderc_result_get_error_message(result);
        } finally {
            shaderc_result_release(result);
            shaderc_compile_options_release(options);
            shaderc_compiler_release(compiler);
        }
    }
}
