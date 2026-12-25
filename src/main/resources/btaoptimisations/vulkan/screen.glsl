// Values for a whole picture. See ShaderBindings for who sets them.
// The names start with "bta" because this is also added to the shaders of BTA, texture packs and mods.

layout(push_constant) uniform Screen {
    float btaHeight;                    // of the window if its picture is upside down, otherwise 0
    layout(offset = 8) vec2 btaPower;   // BTA's gamma setting as an exponent, and one over it
    layout(offset = 16) vec4 btaGrade[3];  // BTA's colour correction: one row each for red, green and blue
};
