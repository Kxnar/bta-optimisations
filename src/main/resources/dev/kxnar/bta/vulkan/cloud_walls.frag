#version 450
#include "screen.glsl"
#include "clouds.glsl"

layout(binding = 4) uniform sampler2D cloudTexture;
layout(location = 0) in vec2 fromCamera;
layout(location = 1) flat in vec2 texturePosition;
layout(location = 2) flat in vec4 colour;
layout(location = 0) out vec4 FragColor;
#include "passes.glsl"

void main() {
    vec4 pixel = textureLod(cloudTexture, texturePosition, 0.0);
    // There are only walls where a cloud is, so no pixel has to be left out.
    pixel *= colour;
    pixel.a *= 1.0 - clamp(length(fromCamera) * fogScale + fogStart, 0.0, 1.0);
    FragColor = pixel;
    btaFinish();
}
