// Reads the meshes that MeshPacketEncoder makes. BTA's own terrain shader gets this too, so the names start with "bta".

layout(std430, binding = 12) readonly buffer BtaMeshes { uvec4 btaMeshes[]; };

struct BtaCorner {
    vec3 position;          // in the region
    uint colour;            // red in the lowest byte
    uint normal;            // three signed bytes
    vec2 texturePosition;
    uint flags;
    uint shade;             // one byte
    uint light;             // block light in the lower half of a byte, and sky light in the upper half
};

BtaCorner btaReadCorner() {
    // The lower 26 bits are where the mesh begins. The upper six are the number of its region, see TerrainRegions.
    uint mesh = uint(gl_InstanceIndex) & 0x03ffffffu;
    uint corner = uint(gl_VertexIndex) & 3u;
    uvec4 quad = btaMeshes[mesh + (uint(gl_VertexIndex) >> 2)];
    uint start = mesh + quad.y + 2u * corner;
    uvec4 first = btaMeshes[start], second = btaMeshes[start + 1u];

    // Ten bits each for x, y and z. They have 16 added to them, so that blocks a little outside do not get negative.
    ivec3 block = ivec3(uvec3(quad.x, quad.x >> 10, quad.x >> 20) & 1023u) - 16;
    // Without "precise" the GPU may round differently from how BTA has added these.
    precise vec3 position = vec3(block) + uintBitsToFloat(first.xyz);
    return BtaCorner(
        position,
        first.w,
        second.x,
        uintBitsToFloat(second.yz),
        second.w,
        quad.z >> (8u * corner) & 255u,
        quad.w >> (8u * corner) & 255u);
}

// The nearest float to each byte divided by 255, as a vertex attribute would have it. GPUs may divide a little wrong, so
// this multiplies with 1/255 instead. As one float that is not exact enough, so it is split into two: the first has so few
// digits that its product with a byte is exact, and the second has the digits that are missing. Only the sum is rounded.
vec3 btaUnsignedBytes(uint bytes) {
    vec3 value = vec3(bytes & 255u, bytes >> 8 & 255u, bytes >> 16 & 255u);
    precise vec3 high = value * uintBitsToFloat(0x3b808000u);
    precise vec3 low = value * uintBitsToFloat(0x33808081u);
    precise vec3 sum = high + low;
    return sum;
}

// The same for signed bytes and 127. -128 gives -1, too.
vec3 btaSignedBytes(uint bytes) {
    vec3 value = vec3(bitfieldExtract(ivec3(int(bytes), int(bytes >> 8), int(bytes >> 16)), 0, 8));
    precise vec3 high = value * uintBitsToFloat(0x3c010200u);
    precise vec3 low = value * uintBitsToFloat(0x31810204u);
    precise vec3 sum = high + low;
    return max(vec3(-1.0), sum);
}
