#version 450
#include "screen.glsl"

// BTA's final gamma pass when colour-blindness correction is off.
layout(constant_id = 12) const bool SQRT_GAMMA = false;

layout(std140, binding = 0) uniform PostFinal {
    vec4 gammaParams;  // x is 1.5 - gamma
};

layout(binding = 4) uniform sampler2D colortex0;
layout(location = 0) out vec4 FragColor;

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    if (btaHeight > 0.0) pixel.y = int(btaHeight) - 1 - pixel.y;
    vec3 color = texelFetch(colortex0, pixel, 0).rgb;

    if (SQRT_GAMMA) {
        color = sqrt(color);
    } else if (gammaParams.x != 1.0) {
        color = pow(color, vec3(gammaParams.x));
    }
    FragColor = vec4(color, 1.0);
}
