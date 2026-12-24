#version 450
#include "terrain.glsl"
#include "occlusion_test.glsl"

// Up to three sides of each box: those that face the camera. The instance is where the boxes begin.

layout(location = 0) flat out uint boxNumber;
layout(location = 1) flat out uint answers;
layout(location = 2) flat out uvec2 draws;  // where the first one is turned on, and how many there are

void main() {
    uint quad = uint(gl_VertexIndex) >> 2, corner = uint(gl_VertexIndex) & 3u;
    uint axis = quad % 3u;
    boxNumber = quad / 3u;
    answers = uint(gl_InstanceIndex) - ANSWER_WORDS;
    uint box = uint(gl_InstanceIndex) + BOX_WORDS * boxNumber;
    uint size = commands[box + 3u];
    draws = uvec2(commands[box + 4u], commands[box + 5u]);

    // A little larger than the section, so that rounding cannot hide it behind its own quads.
    // The lower three bytes of the size are the lengths along x, y and z.
    vec3 low = uintBitsToFloat(uvec3(commands[box], commands[box + 1u], commands[box + 2u])) - 1.0 / 64.0;
    vec3 high = low + vec3(uvec3(size, size >> 8, size >> 16) & 255u) + 1.0 / 32.0;

    // The highest byte has two bits for each axis: 1 for the lower side, 2 for the higher one, 0 if neither faces us.
    uint side = size >> (24u + 2u * axis) & 3u;
    // The other two axes, along which the side lies.
    uint u = (axis + 1u) % 3u, v = (axis + 2u) % 3u;
    vec3 position;
    position[axis] = side == 1u ? low[axis] : high[axis];
    position[u] = corner == 0u || corner == 3u ? low[u] : high[u];
    position[v] = corner < 2u ? low[v] : high[v];
    vec4 outsideOfPicture = vec4(2.0, 2.0, 0.0, 1.0);
    gl_Position = side == 0u ? outsideOfPicture : matrix * vec4(position, 1.0);
}
