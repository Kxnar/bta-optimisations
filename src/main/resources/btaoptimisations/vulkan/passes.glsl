// What BTA's passes over the finished picture do to a colour. With colours=fast those are left out, and every shader
// does their work for its own pixels. See ColourGrade and GammaCurve.
//
// This goes after the declaration of FragColor. The last thing in main() has to be btaFinish().
// The driver removes the branches on constants that are not needed.

layout(constant_id = 0) const int btaGradeMode = 0;  // ColourGrade.NONE, FULL or LINEAR
layout(constant_id = 1) const int btaGammaMode = 0;  // GammaCurve.NONE, PLAIN or READ

#ifdef BTA_READ
// The pixel that is already there. This shader blends by itself.
layout(input_attachment_index = 0, binding = 14) uniform subpassInput btaBelow;
layout(constant_id = 2) const int btaSourceFactor = 1;
layout(constant_id = 3) const int btaDestinationFactor = 0;
layout(constant_id = 4) const int btaSkipInvisible = 0;

vec4 btaBlendFactor(int factor, vec4 source, vec4 destination) {
    switch (factor) {
        case 0: return vec4(0.0);                        // GL_ZERO
        case 768: return source;                         // GL_SRC_COLOR
        case 769: return 1.0 - source;                   // GL_ONE_MINUS_SRC_COLOR
        case 770: return vec4(source.a);                 // GL_SRC_ALPHA
        case 771: return vec4(1.0 - source.a);           // GL_ONE_MINUS_SRC_ALPHA
        case 772: return vec4(destination.a);            // GL_DST_ALPHA
        case 773: return vec4(1.0 - destination.a);      // GL_ONE_MINUS_DST_ALPHA
        case 774: return destination;                    // GL_DST_COLOR
        case 775: return 1.0 - destination;              // GL_ONE_MINUS_DST_COLOR
        case 776: return vec4(vec3(min(source.a, 1.0 - destination.a)), 1.0);  // GL_SRC_ALPHA_SATURATE
        default: return vec4(1.0);                       // GL_ONE
    }
}
#endif

// BTA stores the picture between its passes, with one byte for each channel.
vec3 btaRoundToBytes(vec3 colour) {
    return floor(clamp(colour, 0.0, 1.0) * 255.0 + 0.5) * (1.0 / 255.0);
}

void btaCorrectColour() {
    float constant = btaGradeMode == 1 ? 1.0 : 0.0;
    vec4 colour = vec4(clamp(FragColor.rgb, 0.0, 1.0), constant);
    FragColor.rgb = vec3(dot(btaGrade[0], colour), dot(btaGrade[1], colour), dot(btaGrade[2], colour));
}

void btaApplyGamma() {
#ifdef BTA_READ
    vec4 source = clamp(FragColor, 0.0, 1.0);
    // Blending would only put back what an earlier face of this draw has covered.
    if (btaSkipInvisible != 0 && source.a == 0.0) discard;
    vec4 destination = subpassLoad(btaBelow);
    destination.rgb = btaRoundToBytes(pow(destination.rgb, vec3(btaPower.y)));
    FragColor = source * btaBlendFactor(btaSourceFactor, source, destination)
            + destination * btaBlendFactor(btaDestinationFactor, source, destination);
#endif
    FragColor.rgb = pow(btaRoundToBytes(FragColor.rgb), vec3(btaPower.x));
}

void btaFinish() {
    if (btaGradeMode != 0) btaCorrectColour();
    if (btaGammaMode != 0) btaApplyGamma();
}
