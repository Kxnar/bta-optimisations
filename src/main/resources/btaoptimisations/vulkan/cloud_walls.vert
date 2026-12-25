#version 450
#include "clouds.glsl"

// Walls between a cell with a cloud and one without. Each is one word: 10 bits for x + 512 and 10 for z + 512, in
// cells from the camera's, and then the side of the cell it is on: -X, +X, -Z or +Z.
layout(std430, binding = 12) readonly buffer Walls {
    uint walls[];
};

layout(location = 0) out vec2 fromCamera;
layout(location = 1) flat out vec2 texturePosition;
layout(location = 2) flat out vec4 colour;

void main() {
    vec2 corner = squareCorner(gl_VertexIndex & 3);
    float along = corner.x;
    float height = corner.y * 4.0;

    // The number of the instance is where the walls of this frame begin.
    uint wall = walls[gl_InstanceIndex + (gl_VertexIndex >> 2)];
    vec2 cell = vec2(ivec2(wall & 1023u, wall >> 10 & 1023u) - 512);
    uint side = wall >> 20;
    // BTA puts the far sides a tiny bit inside of the cell.
    float across = (side & 1u) == 0u ? 0.0 : 1.0 - 1.0 / 1024.0;
    bool facesX = side < 2u;
    vec2 end = cell + (facesX ? vec2(across, along) : vec2(along, across));
    vec4 position = vec4(end.x - cameraInCell.x, height, end.y - cameraInCell.y, 1.0);

    vec2 middle = cell + 0.5;
    texturePosition = (middle + cameraCell) / 256.0;
    colour = vec4(vec3(facesX ? 229.0 : 204.0), 204.0) / 255.0 * tint;
    fromCamera = (modelMatrix * position).xz;
    gl_Position = matrix * position;
}
