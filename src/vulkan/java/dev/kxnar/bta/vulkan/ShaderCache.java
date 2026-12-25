package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.vulkan.VK13.*;

import dev.kxnar.bta.cache.CacheFile;
import dev.kxnar.bta.startup.StartupCacheLoader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;

/** Cache compiled stages, never native handles, driver state or live uniforms.
 * Bump the format for a shaderc binary, entry point or compile option change. */
final class ShaderCache {
    private ShaderCache() {}

    private static final String FORMAT = "shaderc-lwjgl-3.3.3-vulkan12-auto-locations-main-v1/";
    private static final int LIMIT = 256 << 10;
    static int hits, misses;

    static long module(MemoryStack stack, String source, int kind, String name) {
        var dir = StartupCacheLoader.gameDirOrNull();
        var page = dir == null || Boolean.getBoolean("btaopt.disable.shaderCache")
                ? null
                : new CacheFile(
                        dir,
                        "stage-",
                        0,
                        256,
                        LIMIT,
                        FORMAT + kind + "/" + name,
                        source.getBytes(StandardCharsets.UTF_8));
        byte[] cached = page == null ? null : page.read();
        var out = stack.mallocLong(1);
        var info = VkShaderModuleCreateInfo.calloc(stack).sType$Default();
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
        long result =
                shaderc_compile_into_spv(ShaderProgram.compiler, source, kind, name, "main", ShaderProgram.options);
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
