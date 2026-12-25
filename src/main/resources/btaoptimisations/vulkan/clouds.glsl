// CloudRenderer fills this in, in the same order.
layout(std140, binding = 0) uniform Clouds {
    mat4 matrix;            // from cells relative to the camera to the screen
    mat4 modelMatrix;       // to blocks relative to the camera
    vec4 tint;
    vec2 cameraInCell;      // from 0 to 1
    vec2 cameraCell;        // which cell of the texture that is
    float fogScale;
    float fogStart;
    float alphaTest;
    float extent;           // of the layers to each side, in cells
};

// Goes around a square with 0 to 3: (0, 0), (1, 0), (1, 1), (0, 1). Adding 1 turns 0 1 2 3 into 1 2 3 4, in which the
// second bit is 0 1 1 0.
vec2 squareCorner(int number) {
    return vec2((number + 1) >> 1 & 1, number >> 1);
}
