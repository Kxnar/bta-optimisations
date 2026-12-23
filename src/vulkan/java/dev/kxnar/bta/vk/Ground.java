package dev.kxnar.bta.vk;

import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.HexFormat;
import net.minecraft.client.render.renderer.GLRenderer;
import org.joml.*;
import org.lwjgl.system.MemoryStack;
import static java.lang.Math.floor;
import static org.lwjgl.util.shaderc.Shaderc.*;

/**
 * BTA's terrain material without the work it repeats for every vertex and pixel:
 * matrix products, light directions while lighting is off, and the way back from
 * a pixel to its distance. Only stands in for BTA's own shader, never a pack's.
 */
final class Ground {
    private Ground() {}
    private static final String VERTEX="95276fb48a46e0a6217b20b396f77a1291dd4685dc7a9ef452da642709cb5849",FRAGMENT="060f16b14daa23bc4b0aefe7fdd2cd61ca2d814cca75e0a29f342ea74927f4eb";
    private static final boolean OFF=Boolean.getBoolean("btaopt.disable.ground");

    static String digest(String text) {
        try {
            var bytes=text.replace("\r","").strip().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    /** A program that shares the texture units of BTA's, or null. */
    static Program link(MemoryStack s,Program p) {
        if (OFF || !Swapchain.DIRECT || p.stages.size()!=2) return null;
        for (var stage:p.stages) if (!digest(stage.text).equals(stage.kind==35633?VERTEX:FRAGMENT)) return null;
        var g=new Program(p.units);
        g.name="ground";
        g.bytes=SIZE;
        g.samplers=p.samplers;
        String head="#version 450\n"+BLOCK;
        String images="";
        for (String name:new String[]{"colortex","lighttex","emissivetex","colormasktex"})
            images+="layout(binding="+(p.locations.get(name)-4096+4)+") uniform sampler2D "+name+";\n";
        g.pulled=ShaderCache.module(s,head+VERTICES,shaderc_vertex_shader,"ground");
        g.pixels=head+images+PIXELS;
        g.modules[1]=ShaderCache.module(s,g.pixels,shaderc_fragment_shader,"ground");
        return g;
    }

    private static final int SIZE=192+16*Terrain.REGIONS;
    static final String BLOCK="""
        layout(std140,binding=0) uniform Ground {
            mat4 matrix;
            vec4 ray;
            vec4 tint;
            vec4 fog;
            float end,scale,density,strength;
            vec4 ambient;
            vec4 sun;
            vec4 moon;
            float alphaTest;
            int mode;
            vec4 regions[32];
        };
        """;

    private static final Matrix4d product=new Matrix4d(),part=new Matrix4d();

    /** Nothing but the picture decides whether a pixel is there. A quarter of it is still at the corner of a face. */
    static boolean opaque;

    /**
     * Fill in what the pair needs from BTA's current state.
     * @return false if BTA's own shader has to be used
     */
    static boolean fill(Program p,Program g,int height,Vector3d camera) {
        if (dev.kxnar.bta.mesh.Backend.AUDIT && Boolean.getBoolean("btaopt.passes")) return false;
        Matrix4fc proj=GLRenderer.projectionM4f();
        // Distance follows from the pixel and w only in an ordinary perspective.
        if (proj.m23()!=-1 || proj.m33()!=0 || proj.m03()!=0 || proj.m13()!=0 || proj.m01()!=0 || proj.m02()!=0
                || proj.m10()!=0 || proj.m12()!=0 || proj.m30()!=0 || proj.m31()!=0) return false;
        ByteBuffer from=p.data,to=g.data;
        var at=p.locations;
        int diffuse=at.get("lightSourceDiffuse1"),ambient=at.get("lightModelAmbient"),color=at.get("uColor"),view=at.get("uViewPortSize");
        // Light only depends on the direction of a face unless normals are stretched.
        int normals=at.get("normalTransform");
        for (int i=0;i<16;i++) cells[i]=from.getFloat(normals+4*i);
        turn.set(cells).mul(GLRenderer.modelM4f()).setTranslation(0,0,0);
        if (!rigid()) return false;
        var fogBlock=Commands.blocks[p.bindings[1]];
        if (fogBlock==null || fogBlock.shadow==null) return false;
        int fog=Commands.blockAt[p.bindings[1]];
        ByteBuffer f=fogBlock.shadow;

        product.set(proj).mul(part.set(GLRenderer.viewM4f())).mul(part.set(GLRenderer.modelM4f()));
        // Whole blocks are subtracted in the shader, where they are exact.
        product.translate(floor(camera.x)-camera.x,floor(camera.y)-camera.y,floor(camera.z)-camera.z);
        // JOML may only touch direct buffers, which these are not.
        product.get(cells);
        for (int i=0;i<16;i++) to.putFloat(4*i,cells[i]);
        // Pixel to view direction with z=-1, in GL's pixel rows.
        float w=from.getFloat(view),h=from.getFloat(view+4);
        double sx=2/(double)w/proj.m00(),ox=(proj.m20()-1)/(double)proj.m00();
        double sy=2/(double)h/proj.m11(),oy=(proj.m21()-1)/(double)proj.m11();
        if (height>0) {
            oy+=sy*height;
            sy=-sy;
        }
        to.putFloat(64,(float)sx).putFloat(68,(float)sy).putFloat(72,(float)ox).putFloat(76,(float)oy);
        for (int i=0;i<12;i+=4) to.putFloat(80+i,from.getFloat(color+i));
        to.putFloat(92,from.getFloat(color+12));
        for (int i=0;i<16;i+=4) to.putFloat(96+i,f.getFloat(fog+i));
        float start=f.getFloat(fog+20),end=f.getFloat(fog+24);
        to.putFloat(112,end).putFloat(116,1/(end-start)).putFloat(120,f.getFloat(fog+28)).putFloat(124,from.getFloat(at.get("uLightMapStrength")));
        for (int i=0;i<12;i+=4) to.putFloat(128+i,from.getFloat(ambient+i));
        // dot(turn*n,light)=dot(n,transposed*light), with the brightness of the lights in w.
        light(at.get("lightSourcePosition1"),from,to,144);
        light(at.get("lightSourcePosition2"),from,to,160);
        float bright=from.getFloat(diffuse);
        if (from.getFloat(diffuse+4)!=bright || from.getFloat(diffuse+8)!=bright) return false;
        to.putFloat(156,bright);
        to.putFloat(176,from.getFloat(at.get("uAlphaTest"))).putInt(180,f.getInt(fog+16));
        Commands.ground.region(to,192,camera);
        opaque=to.getFloat(92)==1 && to.getFloat(176)<=0.25f;
        g.dirty=true;
        return true;
    }

    private static final Matrix4f turn=new Matrix4f(),back=new Matrix4f(),square=new Matrix4f(),one=new Matrix4f();
    private static boolean rigid() { return square.set(turn.transpose(back)).mul(turn).equals(one,1e-4f); }
    private static final float[] cells=new float[16];
    private static final Vector3f way=new Vector3f();
    private static void light(int at,ByteBuffer from,ByteBuffer to,int dest) {
        back.transformDirection(way.set(from.getFloat(at),from.getFloat(at+4),from.getFloat(at+8)));
        to.putFloat(dest,way.x).putFloat(dest+4,way.y).putFloat(dest+8,way.z);
    }

    // See PacketEncoder for the layout. Shade and light are bytes, as in BTA's vertices.
    private static final String VERTICES="""
        layout(std430,binding=12) readonly buffer TerrainPackets { uvec4 words[]; };
        layout(location=0) out vec4 where;
        layout(location=3) flat out vec4 bounds;
        // Keep interpolation unchanged inside the face. Raster coverage rounds
        // positions to a subpixel grid, so an edge sample can land just outside
        // the unpadded atlas rectangle. Include all corners for rotated fluids.
        vec4 limits(vec2 a,vec2 b,vec2 c,vec2 d) {
            vec2 lo=min(min(a,b),min(c,d)),hi=max(max(a,b),max(c,d));
            vec2 inset=(hi-lo)/1024.0;
            return vec4(lo+inset,hi-inset);
        }
        layout(location=1) out vec4 colour;
        layout(location=2) flat out vec4 side;
        invariant gl_Position;
        void main() {
            uint base=uint(gl_InstanceIndex)&0x03ffffffu,i=uint(gl_VertexIndex)>>2u,k=uint(gl_VertexIndex)&3u;
            uint light,shade;
            uint n;
            vec3 pos;
            if (gl_InstanceIndex<0) {
                uvec4 quad=words[base+i];
                uint at=base+quad.y+2u*k;
                uvec4 a=words[at],b=words[at+1u];
                precise vec3 p=vec3(ivec3(uvec3(quad.x,quad.x>>10u,quad.x>>20u)&1023u)-16)+uintBitsToFloat(a.xyz);
                pos=p;
                colour.rgb=vec3(a.w&255u,(a.w>>8u)&255u,(a.w>>16u)&255u)*(1.0/255.0);
                where.xy=uintBitsToFloat(b.yz);
                uint first=base+quad.y+1u;
                bounds=limits(uintBitsToFloat(words[first].yz),uintBitsToFloat(words[first+2u].yz),
                              uintBitsToFloat(words[first+4u].yz),uintBitsToFloat(words[first+6u].yz));
                n=(a.w>>24u)|(b.x<<8u);
                shade=(quad.z>>(8u*k))&255u;
                light=(quad.w>>(8u*k))&255u;
            } else {
                uvec4 head=words[base];
                uvec4 pair=words[base+head.w+(i>>1u)];
                uvec2 quad=(i&1u)==0u?pair.xy:pair.zw;
                uint first=base+1u+24u*(((quad.x>>12u)&255u)-1u)+4u*((quad.x>>20u)&7u);
                uvec4 corner=words[first+k];
                bounds=limits(uintBitsToFloat(words[first].xy),uintBitsToFloat(words[first+1u].xy),
                              uintBitsToFloat(words[first+2u].xy),uintBitsToFloat(words[first+3u].xy));
                uint bits=corner.z>>(3u*k);
                pos=vec3(ivec3(head.xyz)+ivec3(uvec3(quad.x,quad.x>>8u,quad.x>>4u)&15u)+ivec3(uvec3(bits,bits>>1u,bits>>2u)&1u));
                colour.rgb=vec3(1.0);
                where.xy=uintBitsToFloat(corner.xy);
                n=corner.w;
                shade=(1u+((quad.x>>(23u+2u*k))&3u))*255u/4u;
                light=(quad.y>>(8u*k))&255u;
            }
            colour.a=float(shade)*(1.0/256.0);
            where.zw=vec2(float(light&15u)+0.5,float(light>>4u)+0.5)*(1.0/16.0);
            vec3 normal=normalize(vec3(bitfieldExtract(ivec3(int(n),int(n>>8u),int(n>>16u)),0,8)));
            side=vec4(clamp(ambient.rgb+sun.w*(max(0.0,dot(normal,sun.xyz))+max(0.0,dot(normal,moon.xyz))),0.0,1.0),gl_InstanceIndex<0?1.0:0.0);
            gl_Position=matrix*vec4(pos+regions[uint(gl_InstanceIndex)>>26u&31u].xyz,1.0);
        }
        """;

    private static final String PIXELS="""
        layout(push_constant) uniform Screen { CONSTANTS };
        layout(constant_id=0) const int btaMode=0;
        // Only for what has no holes.
        layout(constant_id=5) const int btaWhole=0;
        layout(location=0) in vec4 where;
        layout(location=3) flat in vec4 bounds;
        layout(location=1) in vec4 colour;
        layout(location=2) flat in vec4 side;
        layout(location=0) out vec4 FragColor;
        void main() {
            vec2 uv=clamp(where.xy,bounds.xy,bounds.zw);
            vec4 texel=texture(colortex,uv);
            vec2 glow=texture(emissivetex,uv).xy;
            vec4 light=mix(vec4(1.0),texture(lighttex,max(where.zw,glow)),strength);
            float alpha=texel.a*tint.a*light.a;
            if (btaWhole==0 && alpha<alphaTest) discard;
            float shade=mix(1.0,colour.a,1.0-max(glow.x,glow.y));
            vec3 c=texel.rgb*tint.rgb*shade*light.rgb*side.rgb;
            // Whole cubes are never tinted.
            if (side.w!=0.0) c*=mix(vec3(1.0),colour.rgb,texture(colormasktex,uv).r);
            float d=length(vec3(gl_FragCoord.xy*ray.xy+ray.zw,1.0))/gl_FragCoord.w,f;
            if (mode==0) f=1.0-clamp((end-d)*scale,0.0,1.0);
            else if (mode==1) f=1.0-clamp(exp(-density*d),0.0,1.0);
            else f=1.0-clamp(exp2(density*d*density*d*-1.442695),0.0,1.0);
            c=mix(c,fog.rgb,f);
            if (btaMode!=0) {
                vec4 g=vec4(clamp(c,0.0,1.0),btaMode==1?1.0:0.0);
                c=vec3(dot(btaGrade[0],g),dot(btaGrade[1],g),dot(btaGrade[2],g));
            }
            FragColor=vec4(c,alpha);
            btaFinish();
        }
        """.replace("CONSTANTS",Curve.CONSTANTS).replace("void main()",Curve.CODE+"void main()");
}
