package dev.kxnar.bta.vulkan;

/** Identifies one Vulkan pipeline. */
record PipelineKey(ShaderProgram shader, PipelineState state) {}
