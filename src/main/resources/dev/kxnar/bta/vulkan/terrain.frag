#version 450
#include "screen.glsl"
#include "terrain.glsl"

// See ShaderFeatures. The driver compiles a version of this for each combination that is in use.
layout(constant_id = 5) const bool NO_HOLES = false;
layout(constant_id = 6) const bool QUAD_FLAGS = false;
layout(constant_id = 7) const bool ALPHA_FROM_TEXTURE = false;
layout(constant_id = 8) const int FOG_MODE = 0;
layout(constant_id = 9) const bool NO_MIPMAPS = false;
layout(constant_id = 10) const bool FULL_LIGHTMAP = false;
layout(constant_id = 11) const bool ONLY_DEPTH = false;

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

vec4 sampleMap(sampler2D map, vec2 uv) {
    return NO_MIPMAPS ? textureLod(map, uv, 0.0) : texture(map, uv);
}

const float LOG2_OF_E = 1.442695;

vec3 applyFog(vec3 colour) {
    if (FOG_MODE == 0) {
        if (gl_FragCoord.w >= alphaTest.y) return colour;
        vec2 dir = gl_FragCoord.xy * pixelToDirection.xy + pixelToDirection.zw;
        float dirLenSq = dot(dir, dir) + 1.0;
        float w = gl_FragCoord.w;
        if (dirLenSq <= alphaTest.z * (w * w)) return colour;
        float distance = length(vec3(dir, 1.0)) / w;
        return mix(colour, fogColour.rgb, clamp(distance * fogScale + fogBias, 0.0, 1.0));
    }
    vec3 direction = vec3(gl_FragCoord.xy * pixelToDirection.xy + pixelToDirection.zw, 1.0);
    float distance = length(direction) / gl_FragCoord.w;
    float thickness = fogDensity * distance;
    float amount = FOG_MODE == 1 ? exp(-thickness) : exp2(thickness * thickness * -LOG2_OF_E);
    return mix(colour, fogColour.rgb, 1.0 - clamp(amount, 0.0, 1.0));
}

void main() {
    vec2 position = texturePositions.xy;
    vec4 texel = sampleMap(blockTexture, position);
    if (!NO_HOLES && ALPHA_FROM_TEXTURE && texel.a < alphaTest.x) discard;
    if (ONLY_DEPTH && (NO_HOLES || ALPHA_FROM_TEXTURE)) return;

    vec2 lightCoord = texturePositions.zw;
    float shadeFactor = shade;
    if (mayNeed(GLOWS)) {
        vec2 glow = sampleMap(glowTexture, position).xy;
        lightCoord = max(lightCoord, glow);
        shadeFactor = mix(1.0, shade, 1.0 - max(glow.x, glow.y));
    }

    vec4 lightSample = sampleMap(lightmap, lightCoord);
    vec4 light = FULL_LIGHTMAP ? lightSample : mix(vec4(1.0), lightSample, lightmapStrength);
    float alpha = NO_HOLES ? 1.0 : (ALPHA_FROM_TEXTURE ? texel.a : texel.a * tint.a * light.a);
    if (!NO_HOLES && !ALPHA_FROM_TEXTURE && alpha < alphaTest.x) discard;
    if (ONLY_DEPTH) return;

    vec3 colour = texel.rgb * shadeFactor * light.rgb * lightColour;
    if (mayNeed(HAS_MASK)) {
        colour *= mix(vec3(1.0), unpackUnorm4x8(maskColour).rgb, sampleMap(maskTexture, position).r);
    }

    FragColor = vec4(applyFog(colour), alpha);
    btaFinish();
}
