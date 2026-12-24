#version 450
#include "occlusion_test.glsl"

// Runs for every pixel of a box that is in front of everything drawn so far. Leaves nothing in the picture.

layout(early_fragment_tests) in;
layout(location = 0) flat in uint boxNumber;
layout(location = 1) flat in uint answers;
layout(location = 2) flat in uvec2 draws;

void main() {
    // Each box has one bit, and 32 of them make a word. Box 70 has bit 6 of word 2, as 70 = 2 * 32 + 6.
    uint word = answers + (boxNumber >> 5), bit = 1u << (boxNumber & 31u);
    // Many pixels come to the same result, and reading is much faster than writing.
    if ((commands[word] & bit) != 0u) return;
    for (uint i = 0u; i < draws.y; i++) commands[draws.x + i * DRAW_WORDS] = 1u;
    atomicOr(commands[word], bit);
}
