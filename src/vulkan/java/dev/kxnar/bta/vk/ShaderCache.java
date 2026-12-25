package dev.kxnar.bta.vk;

import static dev.kxnar.bta.vk.Device.*;
import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.vulkan.VK13.*;

import dev.kxnar.bta.PreparedFile;
import dev.kxnar.bta.StartupParallel;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import org.lwjgl.system.*;
import org.lwjgl.vulkan.*;

/** Cache compiled stages, never native handles, driver state or live uniforms.
 * Bump the format for a shaderc binary, entry point or compile option change. */
final class ShaderCache {
    private ShaderCache() {}

    private static final String FORMAT = "shaderc-lwjgl-3.3.3-vulkan12-auto-locations-main-v1/";
    private static final int LIMIT = 256 << 10;
    static int hits, misses;

    static long module(MemoryStack s, String source, int kind, String name) {
        var dir = StartupParallel.gameDirOrNull();
        var page = dir == null || Boolean.getBoolean("btaopt.disable.shaderCache")
                ? null
                : new PreparedFile(
                        dir,
                        "stage-",
                        0,
                        256,
                        LIMIT,
                        FORMAT + kind + "/" + name,
                        source.getBytes(StandardCharsets.UTF_8));
        byte[] cached = page == null ? null : page.read();
        var out = s.mallocLong(1);
        var info = VkShaderModuleCreateInfo.calloc(s).sType$Default();
        if (cached != null && cached.length >= 20 && cached.length % 4 == 0) {
            ByteBuffer code = MemoryUtil.memAlloc(cached.length);
            try {
                code.put(cached).flip();
                if (code.getInt(0) == 0x07230203
                        && vkCreateShaderModule(gpu.dev, info.pCode(code), null, out) == VK_SUCCESS) {
                    hits++;
                    return out.get(0);
                }
            } finally {
                MemoryUtil.memFree(code);
            }
        }
        misses++;
        long result = shaderc_compile_into_spv(Program.compiler, source, kind, name, "main", Program.options);
        need(result != 0, "shaderc");
        try {
            if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success)
                throw new IllegalStateException(shaderc_result_get_error_message(result));
            ByteBuffer code = shaderc_result_get_bytes(result);
            check(vkCreateShaderModule(gpu.dev, info.pCode(code), null, out));
            if (page != null && code.remaining() <= LIMIT) {
                byte[] bytes = new byte[code.remaining()];
                code.get(bytes);
                page.writeAsync(bytes);
            }
            return out.get(0);
        } finally {
            shaderc_result_release(result);
        }
    }
}
