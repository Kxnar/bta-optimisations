// The buffer of TerrainCommands: draws, then a bit for each box that shows, then the boxes. See OcclusionTests.
layout(std430, binding = 13) buffer Commands { uint commands[]; };

const uint DRAW_WORDS = 5u;
const uint ANSWER_WORDS = 171u;
const uint BOX_WORDS = 6u;
