package dev.kxnar.bta.mesh;

import java.nio.*;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45.*;
import static dev.kxnar.bta.mesh.VulkanDevice.*;
import dev.kxnar.bta.TextureUploads;

/** BTA keeps its GL context for third-party renderers and all non-terrain passes.
 * Copy on the graphics queues, never through a host framebuffer. */
public final class VulkanTerrain extends LiveTerrain {
    private final VulkanDevice v=new VulkanDevice();
    private final VulkanWindow window=new VulkanWindow(v);
    private TerrainPass pass;
    private int program,pack,composite,staging,vao,rgba,z,screen,w,h,sw,sh;
    private final int[] textures=new int[4],blocks=new int[2];
    private static final String[] NAMES={"model","normalTransform","lightModelAmbient","lightSourcePosition1",
            "lightSourcePosition2","lightSourceDiffuse1","uColor","uViewPortSize","uLightMapStrength","uAlphaTest","uEyeCull"};
    private static final int[] OFFSETS={0,64,128,144,160,176,192,208,216,220,224};
    private final int[] locations=new int[NAMES.length];
    private long draws,commands,solid,alpha,skipped,uploaded,traffic,atlasVersion,lightVersion;
    private static final String PACK="""
        #version 450 core
        layout(local_size_x=16,local_size_y=16) in;
        layout(binding=0) uniform sampler2D src;
        layout(location=0) uniform int level;
        layout(location=1) uniform int mode;
        layout(location=2) uniform uint base;
        layout(std430,binding=7) writeonly buffer Store { uint values[]; };
        void main(){
            ivec2 p=ivec2(gl_GlobalInvocationID.xy), size=textureSize(src,level);
            if (any(greaterThanEqual(p,size))) return;
            vec4 value=texelFetch(src,p,level);
            if (mode==2) { value=value.bgra; p.y=size.y-1-p.y; }
            uint i=base+uint(p.y*size.x+p.x);
            values[i]=mode==1 ? floatBitsToUint(value.r) : packUnorm4x8(value);
        }
        """;
    private static final String TRIANGLE="""
        #version 450 core
        void main(){ gl_Position=vec4(gl_VertexID==1?3:-1,gl_VertexID==2?3:-1,0,1); }
        """;
    private static final String OUTPUT="""
        #version 450 core
        layout(std430,binding=7) readonly buffer Store { uint values[]; };
        layout(location=0) uniform int width;
        layout(location=1) uniform int pixels;
        layout(location=0) out vec4 color;
        void main(){
            ivec2 p=ivec2(gl_FragCoord.xy);
            int i=p.y*width+p.x;
            color=unpackUnorm4x8(values[i]);
            gl_FragDepth=uintBitsToFloat(values[i+pixels]);
        }
        """;

    @Override void start(int program,String vs,String fs) {
        this.program=program;
        try (var s=MemoryStack.stackPush()) { v.open(s); }
        pass=new TerrainPass(v);
        try (var s=MemoryStack.stackPush()) { pass.compile(s,vs,fs); }
        for (int i=0;i<locations.length;i++) locations[i]=glGetUniformLocation(program,NAMES[i]);
        for (int i=0;i<2;i++) {
            int block=glGetUniformBlockIndex(program,i==0 ? "Matrices" : "FogState");
            require(block!=GL_INVALID_INDEX,"missing UBO");
            blocks[i]=block;
        }
        pack=DrawShaders.program(new int[]{GL_COMPUTE_SHADER},PACK);
        composite=DrawShaders.program(new int[]{GL_VERTEX_SHADER,GL_FRAGMENT_SHADER},TRIANGLE,OUTPUT);
        require(pack!=0 && composite!=0,"GL transfer program");
        staging=ResidentTerrain.storage(256);
        require(staging!=0,"parameter staging");
        vao=glCreateVertexArrays();
        int ebo=glCreateBuffers();
        try {
            var indices=org.lwjgl.system.MemoryUtil.memAllocShort(16383*6);
            try {
                for (int i=0;i<16383;i++) {
                    short b=(short)(i*4);
                    indices.put(b).put((short)(b+1)).put((short)(b+2)).put(b).put((short)(b+2)).put((short)(b+3));
                }
                glNamedBufferStorage(ebo,indices.flip(),0);
                glCopyNamedBufferSubData(ebo,v.glBuffer,0,INDICES,indices.remaining()*2L);
            } finally { org.lwjgl.system.MemoryUtil.memFree(indices); }
        } finally { glDeleteBuffers(ebo); }
    }

    @Override void copy(int arena,int offset,int size) {
        glCopyNamedBufferSubData(arena,v.glBuffer,offset,offset,size);
        uploaded+=size;
    }

    private void parameters(MemoryStack s,int indirect,int count,boolean indexed,Cull cull) {
        glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
        int bytes=count*(indexed ? 20 : 16);
        int shift=pass.pending*TerrainPass.STRIDE;
        glCopyNamedBufferSubData(cull.source,v.glBuffer,0,INPUT+pass.inputs,count*16L);
        if (Backend.AUDIT) glGetNamedBufferSubData(indirect,0,reference.clear().position(pass.bytes).limit(pass.bytes+bytes));
        for (int i=0;i<2;i++) {
            // The client assigns the binding points after shader compilation.
            int binding=glGetActiveUniformBlocki(program,blocks[i],GL_UNIFORM_BLOCK_BINDING);

            int id=glGetIntegeri(GL_UNIFORM_BUFFER_BINDING,binding);
            long start=glGetInteger64i(GL_UNIFORM_BUFFER_START,binding);
            require(id!=0,"unbound UBO");
            glCopyNamedBufferSubData(id,v.glBuffer,start,shift+(i==0 ? MATRICES : FOG),i==0 ? 256 : 32);
        }
        var data=s.calloc(256);
        var floats=data.asFloatBuffer();
        for (int i=0;i<locations.length;i++)
            if (locations[i]>=0) glGetUniformfv(program,locations[i],floats.position(OFFSETS[i]/4));
        glNamedBufferSubData(staging,0,data);
        glCopyNamedBufferSubData(staging,v.glBuffer,0,PARAMS+shift,256);
        traffic+=count*16L+544;
    }

    private int texture(int type,int width,int height) {
        int id=glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(id,1,type,width,height);
        glTextureParameteri(id,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        glTextureParameteri(id,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        return id;
    }

    private void pack(int texture,int width,int height,int levels,int mode,int offset) {
        glBindTextureUnit(0,texture);
        glUniform1i(1,mode);
        for (int level=0;level<levels;level++) {
            glUniform1i(0,level);
            glUniform1ui(2,(offset-PIXELS)/4);
            glDispatchCompute((width+15)/16,(height+15)/16,1);
            offset+=width*height*4;
            traffic+=width*height*4L;
            width=Math.max(1,width>>1);
            height=Math.max(1,height>>1);
        }
    }

    private void capture(int color,int depth,int width,int height,int refresh,boolean present) {
        int read=glGetInteger(GL_READ_FRAMEBUFFER_BINDING),old=glGetInteger(GL_CURRENT_PROGRAM);
        int tex=glGetIntegeri(GL_TEXTURE_BINDING_2D,0),sampler=glGetIntegeri(GL_SAMPLER_BINDING,0);
        try {
            glBindFramebuffer(GL_READ_FRAMEBUFFER,present ? 0 : glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING));
            glCopyTextureSubImage2D(color,0,0,0,0,0,width,height);
            if (!present) glCopyTextureSubImage2D(depth,0,0,0,0,0,width,height);
            glUseProgram(pack);
            glBindBufferRange(GL_SHADER_STORAGE_BUFFER,7,v.glBuffer,PIXELS,SIZE-PIXELS);
            glBindSampler(0,0);
            pack(color,width,height,1,present ? 2 : 0,PIXELS);
            if (!present) pack(depth,width,height,1,1,PIXELS+width*height*4);
            for (int i=0;i<4;i++) if ((refresh&(1<<i))!=0) {
                var img=pass.images[i];
                pack(img.texture(),img.w(),img.h(),img.levels(),0,img.offset());
            }
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT|GL_BUFFER_UPDATE_BARRIER_BIT);
        } finally {
            glBindFramebuffer(GL_READ_FRAMEBUFFER,read);
            glBindTextureUnit(0,tex);
            glBindSampler(0,sampler);
            glUseProgram(old);
        }
    }

    private void restore() {
        int last=glGetInteger(GL_VERTEX_ARRAY_BINDING),test=glGetInteger(GL_DEPTH_FUNC);
        boolean cull=glIsEnabled(GL_CULL_FACE),blend=glIsEnabled(GL_BLEND);
        try {
            glBindBufferRange(GL_SHADER_STORAGE_BUFFER,7,v.glBuffer,PIXELS,SIZE-PIXELS);
            glUseProgram(composite);
            glUniform1i(0,w);
            glUniform1i(1,w*h);
            glBindVertexArray(vao);
            if (cull) glDisable(GL_CULL_FACE);
            if (blend) glDisable(GL_BLEND);
            glDepthFunc(GL_ALWAYS);
            glDrawArrays(GL_TRIANGLES,0,3);
            traffic+=8L*w*h;
        } finally {
            glDepthFunc(test);
            if (blend) glEnable(GL_BLEND);
            if (cull) glEnable(GL_CULL_FACE);
            glBindVertexArray(last);
            glUseProgram(program);
        }
    }

    private final ByteBuffer reference=Backend.AUDIT ? org.lwjgl.BufferUtils.createByteBuffer(M) : null;
    private final ByteBuffer actual=Backend.AUDIT ? org.lwjgl.BufferUtils.createByteBuffer(M) : null;
    private long verified;
    private int updates,framebuffer;
    private long batches;
    @Override void finish() {
        if (pass==null || pass.pending==0) return;
        try (var s=MemoryStack.stackPush()) {
            int bytes=pass.bytes;
            pass.draw(s,updates);
            if (Backend.AUDIT) {
                glGetNamedBufferSubData(v.glBuffer,INDIRECT,actual.clear().limit(bytes));
                int mismatch=actual.mismatch(reference.clear().limit(bytes));
                if (mismatch!=-1) throw new AssertionError("Vulkan indirect command byte "+mismatch);
                verified+=bytes;
            }
            restore();
            batches++;
        } finally {
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,7,0);
        }
    }

    @Override boolean submit(int indirect,int count,boolean indexed,boolean opaque,Cull cull) {
        try (var s=MemoryStack.stackPush()) {
            var viewport=s.mallocInt(4);
            glGetIntegerv(GL_VIEWPORT,viewport);
            int width=viewport.get(2),height=viewport.get(3);
            var state=TerrainPass.State.read(s);
            if (state==null || !glIsEnabled(GL_DEPTH_TEST) || glIsEnabled(GL_SCISSOR_TEST) ||
                    glIsEnabled(GL_STENCIL_TEST) || glIsEnabled(GL_POLYGON_OFFSET_FILL) || glGetInteger(GL_SAMPLES)>1 ||
                    glGetInteger(GL_CLIP_ORIGIN)!=GL_LOWER_LEFT || glGetInteger(GL_CLIP_DEPTH_MODE)!=GL_NEGATIVE_ONE_TO_ONE ||
                    viewport.get(0)!=0 || viewport.get(1)!=0 || width<=0 || height<=0 || width*8L*height>SIZE-PIXELS ||
                    count>v.maxDraws || count>M/20 || count>(INDIRECT-INPUT)/16) {
                if (++skipped==1) System.out.println("VK_SKIP "+state+" scissor="+glIsEnabled(GL_SCISSOR_TEST));
                return false;
            }
            for (int i=0;i<4;i++) {
                textures[i]=glGetIntegeri(GL_TEXTURE_BINDING_2D,i);
                if (textures[i]==0) { skipped++; return false; }
            }
            int fbo=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            int depthBits=glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER,fbo==0 ? GL_DEPTH : GL_DEPTH_ATTACHMENT,
                    GL_FRAMEBUFFER_ATTACHMENT_DEPTH_SIZE);
            if (depthBits!=24 || glIsEnabled(GL_FRAMEBUFFER_SRGB) || glIsEnabled(GL_COLOR_LOGIC_OP)) {
                if (++skipped==1) System.out.println("VK_SKIP depth="+depthBits);
                return false;
            }
            if (pass.pending>0) {
                boolean change=fbo!=framebuffer || w!=width || h!=height || pass.pending==TerrainPass.MAX ||
                        pass.bytes+count*20>M || pass.inputs+count*16>INDIRECT-INPUT || atlasVersion!=TextureUploads.atlasVersion() || lightVersion!=TextureUploads.lightVersion();
                for (int i=0;i<4;i++) change|=textures[i]!=pass.images[i].texture();
                if (change) finish();
            }
            framebuffer=fbo;
            boolean reset=pass.ensure(s,width,height,textures);
            if (width!=w || height!=h) {
                glDeleteTextures(rgba); glDeleteTextures(z);
                w=width; h=height;
                rgba=texture(GL_RGBA8,w,h);
                z=texture(GL_DEPTH_COMPONENT24,w,h);
            }
            int refresh=(reset || atlasVersion!=TextureUploads.atlasVersion() ? 13 : 0)
                    |(reset || lightVersion!=TextureUploads.lightVersion() ? 2 : 0);
            atlasVersion=TextureUploads.atlasVersion();
            lightVersion=TextureUploads.lightVersion();
            parameters(s,indirect,count,indexed,cull);
            if (pass.pending==0) {
                updates=refresh;
                capture(rgba,z,w,h,refresh,false);
            }
            pass.record(s,state,count,indexed,cull);
            if (!scoped()) finish();
            draws++;
            commands+=count;
            if (opaque) solid++; else alpha++;
            if (draws==1) System.out.println("VK_DRAW first="+count+" indexed="+indexed+" solid="+opaque);
            return true;
        }
    }

    @Override boolean swap(long handle) {
        if (draws==0 || handle!=glfwGetCurrentContext()) return false;
        try (var s=MemoryStack.stackPush()) {
            var x=s.ints(0); var y=s.ints(0);
            glfwGetFramebufferSize(handle,x,y);
            int width=x.get(0),height=y.get(0);
            if (width<=0 || height<=0 || 4L*width*height>SIZE-PIXELS) return false;
            if (sw!=width || sh!=height) {
                glDeleteTextures(screen);
                sw=width; sh=height;
                screen=texture(GL_RGBA8,sw,sh);
            }
            int binding=glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
            int id=glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,7);
            long off=glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START,7),size=glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE,7);
            try {
                capture(screen,0,sw,sh,0,true);
                return window.present(s,sw,sh);
            } finally {
                if (id!=0 && size>0) glBindBufferRange(GL_SHADER_STORAGE_BUFFER,7,id,off,size);
                else glBindBufferBase(GL_SHADER_STORAGE_BUFFER,7,id);
                glBindBuffer(GL_SHADER_STORAGE_BUFFER,binding);
            }
        }
    }

    @Override void dispose() {
        System.out.println("VK_LIVE device="+v.name+" draws="+draws+" commands="+commands+" presents="+window.presents
                +" dispatches="+(pass==null?0:pass.dispatches)+" checked="+verified+" batches="+batches+" opaque="+solid+" translucent="+alpha+" skipped="+skipped+" geometry="+uploaded+" gpu_copy="+traffic+" waits="+v.waits);
        window.close();
        if (pass!=null) pass.clear();
        v.close();
        glDeleteBuffers(staging);
        glDeleteTextures(rgba); glDeleteTextures(z); glDeleteTextures(screen);
        glDeleteVertexArrays(vao);
        if (pack!=0) glDeleteProgram(pack);
        if (composite!=0) glDeleteProgram(composite);
    }
}
