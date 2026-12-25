#version 450
#include "occlusion_test.glsl"

// Runs for every pixel of a box that is in front of everything drawn so far. Leaves nothing in the picture.

layout(early_fragment_tests) in;
layout(location = 0) flat in uint boxNumber;
layout(location = 1) flat in uint answers;
layout(location = 2) flat in uvec2 draws;

// Puts copies of the draws at the end of the list of sections that show.
void show(uint count) {
    uint listStart = commands[answers - 2u];
    uint to = listStart + atomicAdd(commands[answers - 1u], count) * DRAW_WORDS;
    for (uint i = 0u; i < count * DRAW_WORDS; i++) commands[to + i] = commands[draws.x + i];
}

// The draws are in a list already, but with 0 instances, which is their second word.
void turnOn(uint count) {
    for (uint i = 0u; i < count; i++) commands[draws.x + i * DRAW_WORDS + 1u] = 1u;
}

void main() {
    // Each box has one bit, and 32 of them make a word. Box 70 has bit 6 of word 2, as 70 = 2 * 32 + 6.
    uint word = answers + (boxNumber >> 5), bit = 1u << (boxNumber & 31u);
    // Many pixels come to the same result, and reading is much faster than writing.
    if ((commands[word] & bit) != 0u) return;
    // Two pixels can still get here at the same time. Only the first one finds the bit unset.
    if ((atomicOr(commands[word], bit) & bit) != 0u) return;
    if ((draws.y & TURN_ON) != 0u) turnOn(draws.y & ~TURN_ON);
    else show(draws.y);
}
