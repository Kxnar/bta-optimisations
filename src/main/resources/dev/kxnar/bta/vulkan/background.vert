#version 450

// One triangle that covers the whole picture, which goes from -1 to 1. Its corners are (-1, -1), (3, -1) and (-1, 3).
void main() {
    vec2 corner = vec2(gl_VertexIndex & 1, gl_VertexIndex >> 1);
    gl_Position = vec4(corner * 4.0 - 1.0, 0.0, 1.0);
}
