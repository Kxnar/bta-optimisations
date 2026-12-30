// TerrainShaders fills this in, in the same order.
layout(std140, binding = 0) uniform Terrain {
    mat4 matrix;            // from positions relative to the camera's block to the screen
    vec4 pixelToDirection;  // pixel.xy * .xy + .zw is x and y of the direction from the camera, whose z is 1
    vec4 tint;
    vec4 fogColour;
    float fogBias;          // linear fog is distance * fogScale + fogBias
    float fogScale;
    float fogDensity;
    float lightmapStrength;
    vec4 ambientLight;
    vec4 diffuseLight;      // of either of the two lights
    vec4 lightDirections[2];
    vec4 alphaTest;         // x: alpha threshold, y: noFogW (linear fog skip), z: fogStartSq
    vec4 regions[32];       // where each region begins, relative to the camera's block
};
