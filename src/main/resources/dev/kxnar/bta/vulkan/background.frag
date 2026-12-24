#version 450

layout(push_constant) uniform Fill {
    layout(offset = 64) vec4 colour;
};
layout(location = 0) out vec4 result;

void main() {
    result = colour;
}
