#version 450
#include "screen.glsl"
#include "terrain.glsl"

// See ShaderFeatures. The driver compiles a version of this for each combination that is in use.
layout(constant_id = 5) const bool NO_HOLES = false;
layout(constant_id = 6) const bool QUAD_FLAGS = false;
layout(constant_id = 7) const bool ALPHA_FROM_TEXTURE = false;
layout(constant_id = 8) const int FOG_MODE = 0;

// In the order in which BTA's shader declares them.
layout(binding = 4) uniform sampler2D blockTexture;
layout(binding = 5) uniform sampler2D lightmap;
layout(binding = 6) uniform sampler2D glowTexture;
layout(binding = 7) uniform sampler2D maskTexture;

layout(location = 0) in vec4 texturePositions;
layout(location = 1) in float shade;
layout(location = 2) flat in uint maskColour;
layout(location = 3) flat in vec3 lightColour;
layout(location = 0) out vec4 FragColor;
#include "passes.glsl"

// What a quad may need, in its flags. MeshPacketEncoder has the same.
const uint GLOWS = 1u << 24;
const uint HAS_MASK = 2u << 24;

bool mayNeed(uint flag) {
    return !QUAD_FLAGS || (maskColour & flag) != 0u;
}

const float LOG2_OF_E = 1.442695;

float fogAmount(float distance) {
    if (FOG_MODE == 0) return clamp(distance * fogScale + fogBias, 0.0, 1.0);
    float thickness = fogDensity * distance;
    if (FOG_MODE == 1) return 1.0 - clamp(exp(-thickness), 0.0, 1.0);
    return 1.0 - clamp(exp2(thickness * thickness * -LOG2_OF_E), 0.0, 1.0);
}

void main() {
    vec2 position = texturePositions.xy;
    vec4 texel = texture(blockTexture, position);
    if (!NO_HOLES && ALPHA_FROM_TEXTURE && texel.a < alphaTest.x) discard;

    vec2 glow = mayNeed(GLOWS) ? texture(glowTexture, position).xy : vec2(0.0);
    vec4 light = mix(vec4(1.0), texture(lightmap, max(texturePositions.zw, glow)), lightmapStrength);
    float alpha = NO_HOLES ? 1.0 : texel.a * tint.a * light.a;
    if (!NO_HOLES && !ALPHA_FROM_TEXTURE && alpha < alphaTest.x) discard;

    vec3 colour = texel.rgb * mix(1.0, shade, 1.0 - max(glow.x, glow.y)) * light.rgb * lightColour;
    if (mayNeed(HAS_MASK)) {
        colour *= mix(vec3(1.0), unpackUnorm4x8(maskColour).rgb, texture(maskTexture, position).r);
    }

    vec3 direction = vec3(gl_FragCoord.xy * pixelToDirection.xy + pixelToDirection.zw, 1.0);
    float distance = length(direction) / gl_FragCoord.w;
    FragColor = vec4(mix(colour, fogColour.rgb, fogAmount(distance)), alpha);
    btaFinish();
}
