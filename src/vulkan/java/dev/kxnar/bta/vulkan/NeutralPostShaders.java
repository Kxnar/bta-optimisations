package dev.kxnar.bta.vulkan;

import static org.lwjgl.util.shaderc.Shaderc.shaderc_fragment_shader;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.lwjgl.system.MemoryStack;

/** Fold neutral uniforms only in the two pinned BTA fragments. Keep the
 * live program, descriptors, targets and colour pipeline for every draw. */
final class NeutralPostShaders {
    private static final String BASE = "cea39ca3fa23f91b5abd3ac14fa6ce4a3dc05895eb0f3ed5cc28c7583b6d0959";
    private static final String POST = "b11307753918356349a748cb44c067db13230847efeabf7e2ef8a35fd7d8e967";
    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.neutralPost");
    final long module;
    final int[] offsets;
    final int[] bits;
    final boolean last;
    static long matches, other;

    static NeutralPostShaders link(MemoryStack stack, ShaderProgram program, String input, String src) {
        if (OFF || !(input.contains("cbCorrectionMode") || input.contains("heatHaze"))) return null;
        String digest;
        try {
            var bytes = input.replace("\r", "").strip().getBytes(StandardCharsets.UTF_8);
            digest = HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        return switch (digest) {
            case BASE -> new NeutralPostShaders(stack, program, src, "gamma", "cbCorrectionMode");
            case POST -> new NeutralPostShaders(stack, program, src, "fxaa", "heatHaze", "bloom", "shaderEffect");
            default -> null;
        };
    }

    private NeutralPostShaders(MemoryStack stack, ShaderProgram program, String src, String... keys) {
        last = keys[0].equals("gamma");
        offsets = new int[keys.length];
        bits = new int[keys.length];
        int first = src.indexOf("};");
        String body = src.substring(first + 2);
        for (int i = 0; i < keys.length; i++) {
            String key = keys[i];
            offsets[i] = program.locations.get(key);
            bits[i] = key.equals("gamma") ? Float.floatToRawIntBits(.5f) : 0;
            String value = switch (key) {
                case "gamma" -> "0.5";
                case "heatHaze" -> "0.0";
                case "fxaa" -> "false";
                default -> "0";
            };
            body = body.replaceAll("\\b" + key + "\\b", "(" + value + ")");
        }
        module = ShaderCache.module(stack, src.substring(0, first + 2) + body, shaderc_fragment_shader, "neutral");
    }

    boolean enabled(ByteBuffer data) {
        for (int i = 0; i < bits.length; i++)
            if (data.getInt(offsets[i]) != bits[i]) {
                other++;
                return false;
            }
        matches++;
        return true;
    }
}
