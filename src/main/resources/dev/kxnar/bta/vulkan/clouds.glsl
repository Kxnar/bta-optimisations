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
