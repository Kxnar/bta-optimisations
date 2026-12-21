package dev.kxnar.bta.mesh;

import java.util.*;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45.*;

/** Run separately in a hidden real GL context on an idle host. */
public final class DepthTest {
    static final int W=137,H=101,X=(W+31)/32,Y=(H+31)/32,N=1049;

    private static int program(String field) throws Exception {
        var f=DepthHierarchy.class.getDeclaredField(field);
        f.setAccessible(true);
        int handle=DrawShaders.program(new int[]{GL_COMPUTE_SHADER},(String)f.get(null));
        if (handle==0) throw new AssertionError(field);
        return handle;
    }

    private static boolean hidden(int key,float[] depth,float offset) {
        if (key==0) return false;
        int b=key-1,x=b&1023,y=(b>>10)&1023,z=b>>20;
        float near=offset+(z-.125f)/128;
        near=Math.min(1f,near);
        if (near<=-1 || x<1 || y<1 || x+17>W || y+17>H) return false;
        // Independently visit the full set of pixels belonging to touched
        // leaves. No GPU parent decisions or parent indexing here.
        for (int py=Math.max(0,y-3)&~3;py<=(Math.min(H-1,y+18)|3);py++)
            for (int px=Math.max(0,x-3)&~3;px<=(Math.min(W-1,x+18)|3);px++)
                if (px>=W || py>=H || depth[px+py*W]>=near*.5f+.5f-.00002f) return false;
        return true;
    }

    private static void run() throws Exception {
        int reduce=program("REDUCE"),cull=program("CULL");
        int tex=glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(tex,1,GL_DEPTH_COMPONENT32F,W,H);
        glTextureParameteri(tex,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        glTextureParameteri(tex,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glBindTextureUnit(15,tex);
        int pyramid=ResidentTerrain.storage(X*Y*65*4);
        int input=ResidentTerrain.storage(N*16),output=ResidentTerrain.storage(N*16);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,4,pyramid);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,5,input);
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,6,output);
        Random random=new Random(18101);
        int[] rows=new int[N*4],actual=new int[N*4];
        float[] depth=new float[W*H],levels=new float[X*Y*65];
        int culled=0,kept=0,tiles=0;
        for (int round=0;round<24;round++) {
            float offset=round==3 ? -1 : -.5f;
            Arrays.fill(depth,.125f);
            if (round==1) depth[40+40*W]=1;
            if (round==2) Arrays.fill(depth,.25f);
            if (round>=4) for (int i=0;i<round*3;i++) depth[random.nextInt(depth.length)]=random.nextFloat();
            glTextureSubImage2D(tex,0,0,0,W,H,GL_DEPTH_COMPONENT,GL_FLOAT,depth);
            glUseProgram(reduce);
            glDispatchCompute(X,Y,1);
            glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT|GL_BUFFER_UPDATE_BARRIER_BIT);
            glGetNamedBufferSubData(pyramid,0,levels);
            for (int y=0;y<Y;y++) for (int x=0;x<X;x++) {
                float parent=0;
                int base=(x+X*y)*65;
                for (int i=0;i<64;i++) {
                    float leaf=0;
                    for (int j=0;j<16;j++) {
                        int u=x*32+(i%8)*4+(j%4),v=y*32+(i/8)*4+(j/4);
                        leaf=Math.max(leaf,u<W && v<H ? depth[u+v*W] : 1f);
                    }
                    parent=Math.max(parent,leaf);
                    if (levels[base+1+i]!=leaf) throw new AssertionError("leaf");
                    tiles++;
                }
                if (levels[base]!=parent) throw new AssertionError("parent");
            }
            int prefix=7;
            for (int i=0;i<N;i++) {
                rows[i*4]=i*6;
                rows[i*4+1]=6;
                rows[i*4+2]=i+1;
                rows[i*4+3]=1+(random.nextInt(W) | random.nextInt(H)<<10 | random.nextInt(240)<<20);
            }
            rows[4*prefix+3]=1+32+(32<<10);
            rows[4*(prefix+1)+3]=0;
            glNamedBufferSubData(input,0,rows);
            glUseProgram(cull);
            glUniformMatrix4fv(0,false,new float[]{2f/W,0,0,0,0,2f/H,0,0,0,0,1f/128,0,-1,-1,offset,1});
            glUniform2ui(4,prefix,N);
            glUniform2i(5,W,H);
            glDispatchCompute((N-prefix+63)/64,1,1);
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
            glGetNamedBufferSubData(output,0,actual);
            for (int i=prefix;i<N;i++) {
                int p=4*(i-prefix);
                boolean rejected=hidden(rows[i*4+3],depth,offset);
                if (i==prefix && round<=3 && rejected!=(round==0)) throw new AssertionError("probe");
                if (rejected) culled++; else kept++;
                if (actual[p]!=(rejected?0:6) || actual[p+1]!=1 || actual[p+2]!=i*6 || actual[p+3]!=i+1)
                    throw new AssertionError("command round="+round+" index="+i+" key="+(rows[4*i+3]-1)+" reject="+rejected+" GPU="+Arrays.toString(Arrays.copyOfRange(actual,p,p+4)));
            }
        }
        glUseProgram(0);
        glDeleteProgram(reduce);
        glDeleteProgram(cull);
        glDeleteBuffers(input);
        glDeleteBuffers(output);
        glDeleteBuffers(pyramid);
        glDeleteTextures(tex);
        if (glGetError()!=GL_NO_ERROR || culled==0 || kept==0) throw new AssertionError("coverage");
        System.out.println("Depth maxima and ordered GPU commands matched: tiles="+tiles+" hidden="+culled+" kept="+kept);
    }

    public static void main(String[] args) throws Exception {
        if (!glfwInit()) throw new AssertionError("GLFW");
        glfwWindowHint(GLFW_VISIBLE,GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR,4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR,5);
        glfwWindowHint(GLFW_OPENGL_PROFILE,GLFW_OPENGL_CORE_PROFILE);
        long window=glfwCreateWindow(32,32,"Depth test",0,0);
        try {
            if (window==0) throw new AssertionError("GL context");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            run();
        } finally {
            if (window!=0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }
}
