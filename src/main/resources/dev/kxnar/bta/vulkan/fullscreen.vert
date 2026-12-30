#version 450

// One triangle that covers the whole picture, from (-1, -1) to (1, 1).
void main() {
    vec2 uv = vec2((gl_VertexIndex & 1) << 1, gl_VertexIndex & 2);
    gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
}
