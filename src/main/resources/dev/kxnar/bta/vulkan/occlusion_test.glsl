// The buffer of TerrainCommands. It ends with the start and the length of the list of sections that show, then a bit for
// each box that shows, and then the boxes. See OcclusionTests.
layout(std430, binding = 13) buffer Commands { uint commands[]; };

const uint DRAW_WORDS = 5u;
const uint ANSWER_WORDS = 171u;
const uint BOX_WORDS = 6u;
const uint TURN_ON = 1u << 31;
