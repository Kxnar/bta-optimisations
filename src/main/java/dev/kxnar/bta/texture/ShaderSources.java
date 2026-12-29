package dev.kxnar.bta.texture;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Recognises BTA's shaders without changing those supplied by a texture pack. */
public final class ShaderSources {
    private ShaderSources() {}

    /** SHA-256 of a shader, no matter which line breaks it has. */
    public static String digest(String source) {
        try {
            var bytes = source.replace("\r", "").strip().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    /**
     * ShaderHelper draws a strip with corners at ±1. Its texture coordinates are exactly those positions mapped
     * to [0, 1]. If the last UV fetch returns zero, the lower triangle interpolates U from V alone, stretching
     * each pixel on the diagonal to the right edge. Use the position for both, leaving the fragment stages alone.
     */
    public static String fullscreen(String path, String source) {
        String expected = switch (path) {
            case "post/base.vsh" -> "abcb4c505aaefd14c93c119461a1e4cbe08820832365daf4d0a30d79bbd02259";
            case "post/post.vsh" -> "9c0398a3564d878f525a223b3015ea0da4890e17d04d2e7bc79dcb631fc31e72";
            default -> null;
        };
        if (expected == null || source == null || !digest(source).equals(expected)) return source;
        return source.replace("layout (location = 1) in vec2 aTexCoords;", "")
                .replace("TexCoords = aTexCoords;", "TexCoords = aPos * 0.5 + 0.5;");
    }
}
