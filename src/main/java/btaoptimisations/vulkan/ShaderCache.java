package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.VulkanDevice.check;
import static btaoptimisations.vulkan.VulkanDevice.gpu;
import static btaoptimisations.vulkan.VulkanDevice.need;
import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkCreateShaderModule;

import btaoptimisations.cache.CacheFile;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;

/** Compiles shaders to SPIR-V, and keeps the results on disk. */
final class ShaderCache {
    private ShaderCache() {}

    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.shaderCache");
    /** Has to change with the version of shaderc, and with the options below. */
    private static final String FORMAT = "shaderc-lwjgl-3.3.3-vulkan12-auto-locations-main-v1/";

    private static final int SPIR_V_MAGIC = 0x07230203, SPIR_V_HEADER_BYTES = 20;
    private static long compiler, options;

    static void open() {
        compiler = shaderc_compiler_initialize();
        options = shaderc_compile_options_initialize();
        need(compiler != 0 && options != 0, "the shader compiler does not start");
        shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
        shaderc_compile_options_set_auto_map_locations(options, true);
        gpu.whenClosed(() -> {
            shaderc_compile_options_release(options);
            shaderc_compiler_release(compiler);
        });
    }

    /**
     * @param kind such as shaderc_vertex_shader
     * @param name for messages of the compiler
     * @return a VkShaderModule that the caller has to destroy
     */
    static long module(MemoryStack stack, String source, int kind, String name) {
        if (OFF) return compile(stack, source, kind, name, null);
        var file = new CacheFile(
                CacheFile.Kind.SHADER, FORMAT + kind + "/" + name, source.getBytes(StandardCharsets.UTF_8));
        long module = load(stack, file.read());
        return module != 0 ? module : compile(stack, source, kind, name, file);
    }

    private static long load(MemoryStack stack, byte[] bytes) {
        if (bytes == null || bytes.length < SPIR_V_HEADER_BYTES || bytes.length % Integer.BYTES != 0) return 0;
        ByteBuffer code = MemoryUtil.memAlloc(bytes.length);
        try {
            code.put(bytes).flip();
            if (code.getInt(0) != SPIR_V_MAGIC) return 0;
            var module = stack.longs(0);
            return create(stack, code, module) == VK_SUCCESS ? module.get(0) : 0;
        } finally {
            MemoryUtil.memFree(code);
        }
    }

    private static int create(MemoryStack stack, ByteBuffer code, LongBuffer module) {
        var info = VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(code);
        return vkCreateShaderModule(gpu.device, info, null, module);
    }

    private static long compile(MemoryStack stack, String source, int kind, String name, CacheFile file) {
        long result = shaderc_compile_into_spv(compiler, source, kind, name, "main", options);
        need(result != 0, "the shader compiler has run out of memory");
        try {
            if (shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
                throw new IllegalStateException(shaderc_result_get_error_message(result));
            }
            ByteBuffer code = shaderc_result_get_bytes(result);
            var module = stack.longs(0);
            check(create(stack, code, module));
            if (file != null) {
                byte[] bytes = new byte[code.remaining()];
                code.get(bytes);
                file.writeAsync(bytes);
            }
            return module.get(0);
        } finally {
            shaderc_result_release(result);
        }
    }
}
