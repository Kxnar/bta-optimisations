#version 450
#include "terrain.glsl"
#include "terrain_mesh.glsl"

// BTA's terrain shader, with everything that is the same for a whole quad worked out here instead of per pixel.

layout(location = 0) out vec4 texturePositions;  // in the block atlas, and in the lightmap
layout(location = 1) out float shade;
layout(location = 2) flat out uint maskColour;   // the colour of grass and leaves, with flags in the highest byte
layout(location = 3) flat out vec3 lightColour;
// Water is drawn once for its depth and then for its colours, and both have to end up at exactly the same depth.
invariant gl_Position;

void main() {
    BtaCorner corner = btaReadCorner();
    vec2 lightmapCell = vec2(corner.light & 15u, corner.light >> 4);
    texturePositions = vec4(corner.texturePosition, (lightmapCell + 0.5) / 16.0);
    shade = float(corner.shade) / 256.0;
    maskColour = corner.colour | corner.flags << 24;

    vec3 normal = normalize(vec3(bitfieldExtract(ivec3(uvec3(corner.normal, corner.normal >> 8, corner.normal >> 16)), 0, 8)));
    float direct = max(0.0, dot(normal, lightDirections[0].xyz)) + max(0.0, dot(normal, lightDirections[1].xyz));
    lightColour = tint.rgb * clamp(ambientLight.rgb + diffuseLight.rgb * direct, 0.0, 1.0);

    // See btaReadCorner for these bits.
    vec3 region = regions[uint(gl_InstanceIndex) >> 26].xyz;
    gl_Position = matrix * vec4(corner.position + region, 1.0);
}
