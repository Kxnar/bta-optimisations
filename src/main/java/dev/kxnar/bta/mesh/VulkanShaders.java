package dev.kxnar.bta.mesh;

/** Translate only the hash-checked 8.0.1 shader pair. */
final class VulkanShaders {
    private VulkanShaders() {}

    static String translate(String source,boolean vs) {
        // Share the pinned live math with GL. Assign one std140 layout across both
        // stages and bind the exact Matrices/FogState bytes used by this draw.
        String body=source.substring(source.indexOf('\n')+1)
                .replace("#extension GL_ARB_shader_draw_parameters : require","")
                .replaceAll("(?m)^uniform (mat4|vec[24]|float) [a-zA-Z0-9]+;","")
                .replace("layout (std140) uniform Matrices","layout(std140,binding=4) uniform Matrices")
                .replace("layout (std140) uniform FogState","layout(std140,binding=5) uniform FogState");
        int sampler=0;
        for (String name:new String[]{"colortex","lighttex","emissivetex","colormasktex"}) {
            body=body.replace("uniform sampler2D "+name+";","layout(binding="+sampler++ +") uniform sampler2D "+name+";");
        }
        if (vs) {
            body=body.replaceAll("(?m)^layout \\(location = [0-4]\\) in .*;","")
                    .replace("vec3 qPos=aPos, qColor=aColor, qNormal=aNormal;","vec3 qPos,qColor,qNormal;")
                    .replace("vec2 qLightShade=aLightShade, qUV=aUV;","vec2 qLightShade,qUV;")
                    .replace("gl_VertexID","gl_VertexIndex").replace("gl_BaseInstanceARB","gl_InstanceIndex");
        }
        return """
            #version 450
            layout(std140,binding=6) uniform Parameters {
                mat4 model,normalTransform;
                vec4 lightModelAmbient,lightSourcePosition1,lightSourcePosition2,lightSourceDiffuse1;
                vec4 uColor;
                vec2 uViewPortSize;
                float uLightMapStrength,uAlphaTest;
                vec4 uEyeCull;
            };
            """+body;
    }

    static String commands() {
        String shader=DrawShaders.COMMANDS;
        int uniforms=shader.indexOf("layout(location=0)");
        return (shader.substring(0,uniforms)+"""
            layout(push_constant) uniform Cull {
                uint size,indexed,cull,first;
                vec3 eye;
                uint dest;
                vec4 planes[6];
            };
            """+shader.substring(shader.indexOf("void main()")))
                .replace("binding=5","binding=8").replace("binding=6","binding=9")
                .replace("range[i]","range[first+i]").replace("uint p=i*","uint p=dest+i*");
    }
}
