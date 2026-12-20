package dev.kxnar.bta.mesh;

import java.nio.*;
import net.minecraft.client.render.renderer.GLRenderer;
import org.joml.Matrix4f;
import org.lwjgl.BufferUtils;
import static org.lwjgl.opengl.GL45.*;

/** Current draw framebuffer only. The prefix writes actual alpha-tested terrain
 * depth. No reprojection or previous-frame visibility enters a decision. */
final class DepthHierarchy {
    private final int[] viewport=new int[4];
    private final float[] range=new float[2],matrix=new float[16];
    private final Matrix4f transform=new Matrix4f();
    private final ByteBuffer audit=Backend.AUDIT ? BufferUtils.createByteBuffer(2097152) : null;
    private int depth,levels,commands,width,height,reduce,cull;
    private boolean failed;
    private int largest;
    long passes,rejected;

    boolean usable(int n) {
        if (Backend.AUDIT && n>largest) {
            largest=n;
            System.out.println("HIZ list="+n+" depth="+glGetInteger(GL_DEPTH_FUNC)+" test="+glIsEnabled(GL_DEPTH_TEST)
                    +" mask="+glGetBoolean(GL_DEPTH_WRITEMASK)+" stencil="+glIsEnabled(GL_STENCIL_TEST)
                    +" clamp="+glIsEnabled(GL_DEPTH_CLAMP)+" fbo="+glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)
                    +" samples="+glGetInteger(GL_SAMPLES));
        }
        if (failed || n<2 || n>65536 || !glIsEnabled(GL_DEPTH_TEST) || !glGetBoolean(GL_DEPTH_WRITEMASK)
                || glIsEnabled(GL_STENCIL_TEST) || glIsEnabled(GL_POLYGON_OFFSET_FILL) || glIsEnabled(GL_DEPTH_CLAMP)
                || glIsEnabled(GL_RASTERIZER_DISCARD) || glGetInteger(GL_SAMPLES)>1
                || glGetInteger(GL_CLIP_ORIGIN)!=GL_LOWER_LEFT || glGetInteger(GL_CLIP_DEPTH_MODE)!=GL_NEGATIVE_ONE_TO_ONE
                || glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER,
                        glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)==0 ? GL_DEPTH : GL_DEPTH_ATTACHMENT,
                        GL_FRAMEBUFFER_ATTACHMENT_DEPTH_SIZE)<24
                || glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,4)!=0
                || glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,5)!=0
                || glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,6)!=0
                || glGetIntegeri(GL_SAMPLER_BINDING,15)!=0) return false;
        int test=glGetInteger(GL_DEPTH_FUNC);
        if (test!=GL_LESS && test!=GL_LEQUAL) return false;
        glGetFloatv(GL_DEPTH_RANGE,range);
        glGetIntegerv(GL_VIEWPORT,viewport);
        int w=viewport[2],h=viewport[3];
        if (range[0]!=0 || range[1]!=1 || viewport[0]!=0 || viewport[1]!=0
                || w<=0 || h<=0 || w>4096 || h>4096) return false;
        if (reduce==0) {
            reduce=DrawShaders.program(new int[]{GL_COMPUTE_SHADER},REDUCE);
            cull=DrawShaders.program(new int[]{GL_COMPUTE_SHADER},CULL);
            commands=ResidentTerrain.storage(65536*16);
            if (reduce==0 || cull==0 || commands==0) return disable();
        }
        if (w!=width || h!=height) {
            clearDepth();
            depth=glCreateTextures(GL_TEXTURE_2D);
            if (depth==0) return disable();
            glTextureStorage2D(depth,1,GL_DEPTH_COMPONENT32F,w,h);
            if (glGetTextureLevelParameteri(depth,0,GL_TEXTURE_WIDTH)!=w) return disable();
            glTextureParameteri(depth,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
            glTextureParameteri(depth,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
            levels=ResidentTerrain.storage(((w+31)/32)*((h+31)/32)*65*4);
            if (levels==0) return disable();
            width=w;
            height=h;
        }
        transform.set(GLRenderer.projectionM4f()).mul(GLRenderer.viewM4f()).mul(GLRenderer.modelM4f());
        return transform.isFinite();
    }

    private boolean disable() {
        failed=true;
        close();
        return false;
    }

    void draw(int n,int source,int program) {
        int prefix=n/2;
        glMultiDrawArraysIndirect(GL_TRIANGLES,0L,prefix,0);
        int read=glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        int unit=glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE15);
        int previous=glGetInteger(GL_TEXTURE_BINDING_2D);
        glBindFramebuffer(GL_READ_FRAMEBUFFER,glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING));
        glCopyTextureSubImage2D(depth,0,0,0,0,0,width,height);
        glBindFramebuffer(GL_READ_FRAMEBUFFER,read);
        glBindTexture(GL_TEXTURE_2D,depth);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,4,levels);
        glUseProgram(reduce);
        glDispatchCompute((width+31)/32,(height+31)/32,1);
        glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,5,source);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,6,commands);
        glUseProgram(cull);
        glUniformMatrix4fv(0,false,transform.get(matrix));
        glUniform2ui(4,prefix,n);
        glUniform2i(5,width,height);
        glDispatchCompute((n-prefix+63)/64,1,1);
        glMemoryBarrier(GL_COMMAND_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
        if (Backend.AUDIT) {
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
            glGetNamedBufferSubData(commands,0,audit.clear().limit(16*(n-prefix)));
            for (int i=0;i<n-prefix;i++) if (audit.getInt(i*16)==0) rejected++;
        }
        glUseProgram(program);
        glBindTexture(GL_TEXTURE_2D,previous);
        glActiveTexture(unit);
        for (int i=4;i<=6;i++) glBindBufferBase(GL_SHADER_STORAGE_BUFFER,i,0);
        glBindBuffer(GL_DRAW_INDIRECT_BUFFER,commands);
        glMultiDrawArraysIndirect(GL_TRIANGLES,0L,n-prefix,0);
        passes++;
    }

    private void clearDepth() {
        if (depth!=0) glDeleteTextures(depth);
        if (levels!=0) glDeleteBuffers(levels);
        depth=levels=width=height=0;
    }
    void close() {
        clearDepth();
        if (commands!=0) glDeleteBuffers(commands);
        if (reduce!=0) glDeleteProgram(reduce);
        if (cull!=0) glDeleteProgram(cull);
        commands=reduce=cull=0;
    }

    // Each 32x32 parent owns 64 exact 4x4 maxima. Outside the viewport is far.
    private static final String REDUCE="""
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

    private static final String CULL="""
        #version 450 core
        layout(local_size_x=64) in;
        layout(std430,binding=4) readonly buffer Pyramid { float values[]; };
        layout(std430,binding=5) readonly buffer Candidates { uvec4 range[]; };
        layout(std430,binding=6) writeonly buffer Commands { uvec4 draw[]; };
        layout(location=0) uniform mat4 clip;
        layout(location=4) uniform uvec2 span;
        layout(location=5) uniform ivec2 viewport;
        bool hidden(uint packedOrigin) {
            if (packedOrigin==0u) return false;
            uint b=packedOrigin-1u;
            vec3 origin=vec3(uvec3(b,b>>10u,b>>20u)&1023u);
            vec3 lo=vec3(1),hi=vec3(-1);
            for (uint k=0u;k<8u;k++) {
                vec3 xyz=origin-0.125+16.25*vec3(uvec3(k,k>>1u,k>>2u)&1u);
                vec4 h=clip*vec4(xyz,1);
                if (!(h.w>0.01) || h.z<=-h.w) return false;
                vec3 p=h.xyz/h.w;
                lo=min(lo,p);
                hi=max(hi,p);
            }
            if (any(greaterThan(lo,hi)) || any(lessThan(lo.xy,vec2(-1))) || any(greaterThan(hi.xy,vec2(1)))) return false;
            ivec2 a=max(ivec2(0),ivec2((lo.xy*0.5+0.5)*viewport)-2);
            ivec2 e=min(viewport-1,ivec2((hi.xy*0.5+0.5)*viewport)+2);
            float z=lo.z*0.5+0.5-0.00002;
            for (int y=a.y/32;y<=e.y/32;y++) for (int x=a.x/32;x<=e.x/32;x++) {
                int base=(x+y*((viewport.x+31)/32))*65;
                if (values[base]<z) continue;
                ivec2 start=max(ivec2(0),a/4-ivec2(x,y)*8),end=min(ivec2(7),e/4-ivec2(x,y)*8);
                for (int j=start.y;j<=end.y;j++) for (int i=start.x;i<=end.x;i++)
                    if (!(values[base+1+j*8+i]<z)) return false;
            }
            return true;
        }
        void main() {
            uint i=gl_GlobalInvocationID.x+span.x;
            if (i>=span.y) return;
            uvec4 r=range[i];
            draw[i-span.x]=uvec4(hidden(r.w)?0u:r.y,1u,r.x,r.z);
        }
        """;
}
