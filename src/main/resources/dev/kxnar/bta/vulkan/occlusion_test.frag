#version 450
#ifdef USE_SUBGROUP_VOTE
#extension GL_KHR_shader_subgroup_basic : require
#extension GL_KHR_shader_subgroup_vote : require
#endif
#include "occlusion_test.glsl"

// Runs for every pixel of a box that is in front of everything drawn so far. Leaves nothing in the picture.

layout(early_fragment_tests) in;
layout(location = 0) flat in uint boxNumber;
layout(location = 1) flat in uint answers;

// Puts copies of the draws at the end of the list of sections that show.
void show(uint firstDraw, uint count) {
    uint listStart = commands[answers - 2u];
    uint to = listStart + atomicAdd(commands[answers - 1u], count) * DRAW_WORDS;
    for (uint i = 0u; i < count * DRAW_WORDS; i++) commands[to + i] = commands[firstDraw + i];
}

// The draws are in a list already, but with 0 instances, which is their second word.
void turnOn(uint firstDraw, uint count) {
    for (uint i = 0u; i < count; i++) commands[firstDraw + i * DRAW_WORDS + 1u] = 1u;
}

void main() {
#ifdef USE_SUBGROUP_VOTE
    // Only a live fragment can write the answer. Exclude helpers before choosing a representative.
    if (gl_HelperInvocation) return;
    if (subgroupAllEqual(boxNumber) && !subgroupElect()) return;
#endif
    // Each box has one bit, and 32 of them make a word. Box 70 has bit 6 of word 2, as 70 = 2 * 32 + 6.
    uint word = answers + (boxNumber >> 5), bit = 1u << (boxNumber & 31u);
    // Many pixels come to the same result, and reading is much faster than writing.
    if ((commands[word] & bit) != 0u) return;
    // Two pixels can still get here at the same time. Only the first one finds the bit unset.
    if ((atomicOr(commands[word], bit) & bit) != 0u) return;
    uint box = answers + ANSWER_WORDS + BOX_WORDS * boxNumber;
    uint drawInfo = commands[box + 5u];
    if (drawInfo == 0u) return;
    uint firstDraw = commands[box + 4u];
    if ((drawInfo & TURN_ON) != 0u) turnOn(firstDraw, drawInfo & ~TURN_ON);
    else show(firstDraw, drawInfo);
}
