package dev.kxnar.bta.mesh;

public final class DepthShader {
    private DepthShader() {}
    // Each 32x32 parent owns 64 exact 4x4 maxima. Outside the viewport is far.
    public static final String REDUCE="""
        #version 450 core
        layout(local_size_x=8,local_size_y=8) in;
        layout(binding=15) uniform sampler2D depth;
        layout(std430,binding=4) writeonly buffer Pyramid { float values[]; };
        shared float maximum[64];
        void main() {
            ivec2 p=ivec2(gl_GlobalInvocationID.xy)*4;
            float z=0.0;
            if (any(greaterThanEqual(p+3,textureSize(depth,0)))) z=1.0;
            else for (int y=0;y<4;y++) for (int x=0;x<4;x++)
                z=max(z,texelFetch(depth,p+ivec2(x,y),0).x);
            uint i=gl_LocalInvocationIndex;
            uint base=65u*(gl_WorkGroupID.x+gl_NumWorkGroups.x*gl_WorkGroupID.y);
            values[base+1u+i]=z;
            maximum[i]=z;
            barrier();
            for (uint step=32u;step!=0u;step>>=1u) {
                if (i<step) maximum[i]=max(maximum[i],maximum[i+step]);
                barrier();
            }
            if (i==0u) values[base]=maximum[0];
        }
        """;

}
