#version 450
#include "screen.glsl"

// BTA's world post-processing pass when heat haze, FXAA and bloom are inactive.
// Omits depthtex0 so the world depth buffer never has to be decompressed for sampling.
layout(constant_id = 13) const bool RED_EFFECT = false;

layout(std140, binding = 0) uniform PostWorld {
    vec4 adjustments;  // brightness, contrast, exposure, saturation
    vec4 tint;         // rMod, gMod, bMod, unused
};

layout(binding = 4) uniform sampler2D colortex0;
layout(location = 0) out vec4 FragColor;

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    if (btaHeight > 0.0) pixel.y = int(btaHeight) - 1 - pixel.y;
    vec3 color = texelFetch(colortex0, pixel, 0).rgb;

    color = color + adjustments.x;
    color = 0.5 + (1.0 + adjustments.y) * (color - 0.5);
    color = (1.0 + adjustments.z) * color;
    vec3 grayscale = vec3(dot(color, vec3(0.2126, 0.7152, 0.0722)));
    color = mix(grayscale, color, 1.0 + adjustments.w);
    color *= tint.rgb;
    if (RED_EFFECT) color = vec3(color.r, 0.0, 0.0);

    FragColor = vec4(color, 1.0);
}
