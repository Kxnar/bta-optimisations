#version 450
#include "clouds.glsl"

// The top or the bottom of all clouds, as one large square. Instance 0 is the bottom, and 1 the top.

layout(location = 0) out vec2 fromCamera;
layout(location = 1) out vec2 texturePosition;
layout(location = 2) flat out vec4 colour;

void main() {
    int corner = gl_VertexIndex & 3;
    vec2 side = vec2((corner + 1) >> 1 & 1, corner >> 1) * 2.0 - 1.0;
    bool top = gl_InstanceIndex == 1;
    vec2 cell = side * extent;
    // BTA moves the top down by a tiny bit, so that it does not fight with the walls.
    float height = top ? 4.0 - 1.0 / 1024.0 : 0.0;
    vec4 position = vec4(cell.x - cameraInCell.x, height, cell.y - cameraInCell.y, 1.0);

    texturePosition = (cell + cameraCell) / 256.0;
    colour = vec4(vec3(top ? 255.0 : 178.0), 204.0) / 255.0 * tint;
    fromCamera = (modelMatrix * position).xz;
    gl_Position = matrix * position;
}
