package dev.kxnar.bta.vk;

import java.nio.*;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.util.*;
import org.lwjgl.system.*;
import org.lwjgl.vulkan.*;
import dev.kxnar.bta.mesh.TerrainPackets;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.vulkan.VK13.*;
import static dev.kxnar.bta.vk.Device.*;

/** Command producers for the unmodified Java renderer's window, resources,
 * draws and screenshots. IDs name only resources owned by this device. */
public final class Commands {
    static final Swapchain swap=new Swapchain(gpu);
    static final Pipeline pipe=new Pipeline();
    private static final UploadPool staging=new UploadPool();
    static boolean sync;
    static long window,draws,terrain,first,reads;
    static int width,height;
    static int next=1,unit,program,array,read,write,rb;
    static final Int2ObjectOpenHashMap<Program.Stage> stages=new Int2ObjectOpenHashMap<>();
    static final Int2ObjectOpenHashMap<Program> programs=new Int2ObjectOpenHashMap<>();
    static final Int2ObjectOpenHashMap<Texture> images=new Int2ObjectOpenHashMap<>();
    static final Int2ObjectOpenHashMap<Data> buffers=new Int2ObjectOpenHashMap<>();
    static final Int2ObjectOpenHashMap<Mesh> meshes=new Int2ObjectOpenHashMap<>();
    static final Int2ObjectOpenHashMap<Target> targets=new Int2ObjectOpenHashMap<>();
    static final Int2IntOpenHashMap bound=new Int2IntOpenHashMap();
    static final Data[] blocks=new Data[32];
    static final int[] blockSizes=new int[32],blockAt=new int[32],textures=new int[32];
    static final Texture white=new Texture();
    static final Target screen=new Target();
    static float red,green,blue,alpha,clearZ=1;
    static int[] viewport=new int[4],clip=new int[4];
    static boolean test,scissors,cull,blend,offset,writeDepth=true;
    static int front=2305,face=1029,compare=513,mask=15,src=1,dst;
    static float slope,constant;
    static final class Target { Texture rgba,z; }
    static final class Data {
        Device.Buffer storage;
        int size;
        ByteBuffer shadow;
        boolean pooled;
        void clearShadow() {
            if (pooled && shadow!=null) staging.release(shadow);
            shadow=null;
            pooled=false;
            bound=null;
            serial=-1;
        }
        void vertexPage(int bytes) {
            clearShadow();
            shadow=staging.take(bytes);
            pooled=true;
        }
        int arenaAt,arenaStride,origin,length;
        long serial=-1;
        int staticStride;
        boolean pairs=true;
        TerrainPackets packets;
        SceneVisibility.Bound bound;
        // A buffer version may feed many text, item or terrain draws in a frame.
        int expose(int from,int n,int stride) {
            if (serial==gpu.sent && arenaStride==stride && origin==from && length==n) return arenaAt;
            int padded=(stride+3)&-4;
            int bytes=stride==padded?n:n/stride*padded;
            int retained=StreamCache.BYTES==0?-1:gpu.slot.streams.store(shadow,from,n,stride,bytes);
            if (retained>=0) {
                arenaAt=retained;
            } else if (stride==padded) {
                arenaAt=retained==-1?gpu.reserve(n,stride==0 ? gpu.alignment : 16):~retained;
                gpu.slot.arena.mapped.put(arenaAt,shadow,from,n);
            } else {
                need(n%stride==0,"partial vertex "+stride+"/"+n);
                arenaAt=retained==-1?gpu.reserve(bytes,16):~retained;
                ByteBuffer dst=gpu.slot.arena.mapped;
                for (int i=0,j=arenaAt;i<n;i+=stride,j+=padded) {
                    int k=0;
                    for (;k+8<=stride;k+=8) dst.putLong(j+k,shadow.getLong(from+i+k));
                    for (;k<stride;k++) dst.put(j+k,shadow.get(from+i+k));
                    // Entity positions and UVs occupy 20 bytes, followed by
                    // three normal bytes and an unaligned float bone number.
                    if (stride==27) dst.putInt(j+24,shadow.getInt(from+i+23));
                }
            }
            serial=gpu.sent; arenaStride=stride; origin=from; length=n;
            return arenaAt;
        }
        void free() {
            if (storage!=null) gpu.slot.retired.add(storage::free);
            serial=-1;
            pairs=true;staticStride=0;
            packets=null; bound=null;
            storage=null;
            clearShadow();
        }
    }
    static final class Attribute {
        Data buffer;
        int width=4,type=5126,stride,offset,divisor;
        boolean normalized,enabled;
    }
    static final class Mesh {
        final Attribute[] input=new Attribute[16];
        // Only the input layout is retained. No program, native handle,
        // upload position or mutable buffer contents belong to this cache.
        boolean valid,terrain;
        int attributes,sources;
        long formats,strides,fields;
        Mesh() { Arrays.setAll(input,i->new Attribute()); }
    }
    private static boolean pairOrder(ByteBuffer data) {
        if (data.remaining()%168!=0) return false;
        for (int i=data.position();i<data.limit();i+=168) {
            for (int j=0;j<28;j+=4)
                if (data.getInt(i+j)!=data.getInt(i+84+j) || data.getInt(i+56+j)!=data.getInt(i+112+j)) return false;
        }
        return true;
    }
    static final float[][] constants=new float[16][4];

    public static long createWindow(int w,int h,CharSequence title,long monitor,long share) {
        glfwWindowHint(GLFW_CLIENT_API,GLFW_NO_API);
        return glfwCreateWindow(w,h,title,monitor,0);
    }
    public static void start(long handle) {
        window=handle;
        need(glfwGetWindowAttrib(handle,GLFW_CLIENT_API)==GLFW_NO_API && glfwGetCurrentContext()==0,"graphics context exists");
        gpu.open(handle);
        Program.init();
        pipe.init();
        meshes.put(0,new Mesh());
        targets.put(0,screen);
        images.put(0,new Texture());
        for (var a:constants) a[3]=1;
        white.allocate(1,1,VK_FORMAT_R8G8B8A8_UNORM,false);
        white.upload(0,0,0,1,1,6408,ByteBuffer.allocate(4).putInt(0,-1));
        resize();
    }
    static void resize() {
        try (var s=MemoryStack.stackPush()) {
            var x=s.ints(0); var y=s.ints(0);
            glfwGetFramebufferSize(window,x,y);
            resize(x.get(0),y.get(0));
        }
    }
    private static void resize(int w,int h) {
            if (w<1 || h<1 || (width==w && height==h)) return;
            width=w; height=h;
            if (screen.z==null) screen.z=new Texture();
            if (!Swapchain.DIRECT) {
                if (screen.rgba==null) screen.rgba=new Texture();
                screen.rgba.allocate(w,h,VK_FORMAT_R8G8B8A8_UNORM,false);
            }
            screen.z.allocate(w,h,VK_FORMAT_D32_SFLOAT,false);
            viewport(0,0,w,h);
            scissor(0,0,w,h);
            System.out.println("VULKAN_SIZE "+w+"x"+h);
    }
    static Target target(int id) {
        if (id!=0) return targets.get(id);
        if (screen.rgba==null) screen.rgba=swap.target(width,height);
        return screen;
    }
    public static void vsync(int interval) { sync=interval!=0; }
    private static long advanced;
    private static boolean presented;

    // On the uncapped game path the screenshot listener is the final consumer.
    // The next window update must still poll every input device and resize, and
    // must present any new loading screen drawn in a tick.
    public static void submitFrame() {
        if (!Swapchain.DIRECT || sync || presented || swap.invalid() || screen.rgba==null || !screen.rgba.surface) return;
        if (gpu.flight==null && !Boolean.getBoolean("btaopt.earlyPresent")) return;
        publish(gpu.flight!=null);
        presented=true;
        advanced++;
    }

    private static void publish(boolean parallel) {
        try (var s=MemoryStack.stackPush()) {
            gpu.endPass();
            if (PROFILE) FrameStats.mark(-1);
            if (!swap.present(s,screen.rgba,width,height,parallel)) gpu.sync();
            if (PROFILE && !parallel) FrameStats.finish();
            if (Swapchain.DIRECT) screen.rgba=null;
            if (swap.presents==1) System.out.println("VULKAN_FIRST draws="+draws);
        }
    }

    public static void present(long handle) {
        swap.complete();
        if (!presented || screen.rgba!=null) publish(false);
        presented=false;
        // GLFW just polled events. The pinned callback already published both
        // pixel dimensions. Don't make a synchronous X11 request each frame.
        var game=net.minecraft.client.Minecraft.getMinecraft().gameWindow;
        if (game instanceof net.minecraft.client.render.window.GameWindowGLFW win && win.window==window
                && game.getWidthPixels()>1 && game.getHeightPixels()>1 && !swap.invalid())
            resize(game.getWidthPixels(),game.getHeightPixels());
        else resize();
    }
    public static void close(long handle) {
        if (gpu.dev!=null) {
            gpu.sync();
            swap.close();
            for (var b:buffers.values()) b.free();
            staging.close();
            for (var tex:images.values()) tex.release();
            white.release();
            if (screen.rgba!=null && !screen.rgba.surface) screen.rgba.release();
            screen.z.release();
            for (var p:programs.values()) p.release();
            pipe.close();
            gpu.close();
            if (PROFILE) System.out.println("POST_NEUTRAL hits="+PostVariant.matches+" other="+PostVariant.other);
            System.out.println("GAME_FRAME frames="+GameFrame.frames+" worlds="+GameFrame.worlds+" materials="+Materials.writes+" early="+advanced
                    +" hud="+GameFrame.huds+" glyph_reuse="+HudText.hits+" glyph_rebuild="+HudText.misses
                    +" interleaved="+pipe.interleaved+" constants="+pipe.constantHits
                    +" layouts="+pipe.layoutHits+" layout_changes="+pipe.layoutMisses+" variant_hits="+pipe.variantHits);
            System.out.println("FRAME_EFFECTS hand="+GameFrame.hands+" overlay="+GameFrame.overlays+
                    " world="+GameFrame.composites+" final="+GameFrame.finals+" weather="+GameFrame.rain+
                    " sky="+GameFrame.skies+" clouds="+GameFrame.clouds+" aurora="+GameFrame.auroras
                    +" models="+FrameActors.models+" tiles="+FrameActors.tiles
                    +" debug="+GameFrame.inspectors+" atlas="+GameFrame.atlases+" reference_hud="+GameFrame.referenceHuds);
            System.out.println("FRAME_REGIONS retained="+RegionPlan.hits+" rebuilds="+RegionPlan.misses
                    +" lists="+RegionPlan.submissions+" culled="+RegionPlan.empty+" counted="+pipe.countDraws);
            System.out.println(pipe.stream.stats());
            System.out.println(pipe.commands.scene.stats());
            if (PROFILE) FrameStats.report();
            if (PROFILE) System.out.println("VULKAN_PROGRAMS "+pipe.categories);
            System.out.println("VULKAN_EXIT presents="+swap.presents+" draws="+draws+" terrain="+terrain+
                    " indexed="+pipe.indexed+" first="+first+" upload="+gpu.upload+" peak="+gpu.peak+" remaining="+gpu.allocated+
                    " waits_ns="+gpu.waitNs+" readbacks="+reads+" pipelines="+pipe.created+dev.kxnar.bta.mesh.MeshBatch.owner().stats()
                    +(TerrainPackets.ENABLED?TerrainPackets.stats():"")+" direct="+swap.direct+" stale="+swap.stale
                    +pipe.commands.stats()+gpu.stats()+" batched="+pipe.mergedDraws+" table="+pipe.tableDraws);
        }
        glfwDestroyWindow(handle);
    }

    public static void enable(int cap) { flag(cap,true); }
    public static void disable(int cap) { flag(cap,false); }
    static void flag(int cap,boolean flag) {
        switch(cap) {
            case 2929 -> test=flag;
            case 2884 -> cull=flag;
            case 3042 -> blend=flag;
            case 3089 -> scissors=flag;
            case 32823 -> offset=flag;
        }
    }
    public static boolean isEnabled(int cap) {
        return switch(cap) {
            case 2929 -> test; case 2884 -> cull; case 3042 -> blend; case 3089 -> scissors; case 32823 -> offset; default -> false;
        };
    }
    public static void blendFunc(int a,int b) { src=a;dst=b; }
    public static void depthFunc(int t) { compare=t; }
    public static void depthMask(boolean write) { writeDepth=write; }
    public static void colorMask(boolean r,boolean g,boolean b,boolean a) { mask=(r?1:0)|(g?2:0)|(b?4:0)|(a?8:0); }
    public static void frontFace(int type) { front=type; }
    public static void cullFace(int type) { face=type; }
    public static void polygonOffset(float s,float u) { slope=s;constant=u; }
    public static void viewport(int x,int y,int w,int h) { viewport[0]=x;viewport[1]=y;viewport[2]=w;viewport[3]=h; }
    public static void scissor(int x,int y,int w,int h) { clip[0]=x;clip[1]=y;clip[2]=w;clip[3]=h; }
    public static void clearColor(float r,float g,float b,float a) { red=r;green=g;blue=b;alpha=a; }
    public static void clearDepth(double z) { clearZ=(float)z; }
    public static void clear(int bits) { pipe.clear(bits); }
    private static long queryPool;
    private static long[] queryFrames;
    public static void genQueries(int[] ids) {
        try (var s=MemoryStack.stackPush()) {
            var out=s.mallocLong(1);
            check(vkCreateQueryPool(gpu.dev,VkQueryPoolCreateInfo.calloc(s).sType$Default()
                    .queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(ids.length),null,out));
            queryPool=out.get(0);
            queryFrames=new long[ids.length];
            Arrays.setAll(ids,i->i);
        }
    }
    public static void deleteQueries(int[] ids) {
        long pool=queryPool;
        gpu.slot.retired.add(()->vkDestroyQueryPool(gpu.dev,pool,null));
        queryPool=0;
    }
    public static void queryCounter(int id,int type) {
        gpu.endPass();
        vkCmdResetQueryPool(gpu.cmd,queryPool,id,1);
        vkCmdWriteTimestamp(gpu.cmd,VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,queryPool,id);
        queryFrames[id]=gpu.sent;
    }
    public static int getQueryObjecti(int id,int type) {
        return gpu.sent-queryFrames[id]>=gpu.frames.length?1:0;
    }
    public static long getQueryObjectui64(int id,int type) {
        if (gpu.sent==queryFrames[id]) gpu.sync();
        try (var s=MemoryStack.stackPush()) {
            var result=s.mallocLong(1);
            check(vkGetQueryPoolResults(gpu.dev,queryPool,id,1,result,8,VK_QUERY_RESULT_64_BIT|VK_QUERY_RESULT_WAIT_BIT));
            return Math.round(result.get(0)*(double)gpu.nsPerTick);
        }
    }
    public static void finish() { gpu.sync(); }
    public static int getError() { return 0; }
    public static String getString(int what) { return what==7937 ? gpu.name : what==7936 ? "Vulkan" : "Vulkan 1.3"; }
    public static int getInteger(int key) {
        return switch(key) {
            case 36063,34852 -> 8; case 3379 -> gpu.maximum; case 34921 -> 16; case 35661,34930 -> 32;
            case 34964 -> bound.getOrDefault(34962,0); case 35725 -> program;
            case 36006 -> write; case 36010 -> read; case 32873 -> textures[unit];
            case 34016 -> 33984+unit; case 35380 -> gpu.alignment;
            case 33307 -> 4; case 33308 -> 1; case 36183 -> 1;
            default -> 0;
        };
    }
    public static void getIntegerv(int key,IntBuffer out) { out.put(out.position(),getInteger(key)); }

    public static int genTextures() { int id=next++;images.put(id,new Texture());return id; }
    public static void deleteTextures(int id) {
        if (id==0) return;
        var old=images.remove(id);
        if (old!=null) old.release();
        for (int i=0;i<textures.length;i++) if (textures[i]==id) textures[i]=0;
    }
    public static void deleteTextures(IntBuffer list) { for (int i=list.position();i<list.limit();i++) deleteTextures(list.get(i)); }
    public static void activeTexture(int t) { unit=t-33984; }
    public static void bindTexture(int type,int id) { textures[unit]=id; }
    static Texture texture() {
        Texture result=images.get(textures[unit]);
        if (result==null) throw new IllegalStateException("unbound texture "+textures[unit]);
        return result;
    }
    public static void texParameteri(int t,int p,int value) { texture().param(p,value); }
    public static void texParameterf(int t,int p,float value) {
        if (p==34049) { texture().bias=value; texture().resetSampler(); }
        else texParameteri(t,p,(int)value);
    }
    public static void texParameteriv(int t,int p,int[] data) { texParameteri(t,p,data[0]); }
    public static void texParameterfv(int t,int p,float[] data) { texParameterf(t,p,data[0]); }
    public static int getTexParameteri(int t,int p) { return texture().param(p); }
    public static int getTexLevelParameteri(int t,int level,int p) {
        Texture a=texture();
        if (level>=a.levels) return 0;
        return switch(p) { case 4096 -> Math.max(1,a.w>>level); case 4097 -> Math.max(1,a.h>>level); default -> 0; };
    }
    public static void pixelStorei(int p,int value) { need((p==3333 || p==3317) && (value==1 || value==4),"pixel store "+p+"/"+value); }
    static int format(int fmt) {
        return switch(fmt) {
            case 6402,33189,33190,33191,36012,35056 -> VK_FORMAT_D32_SFLOAT;
            case 34842 -> VK_FORMAT_R16G16B16A16_SFLOAT;
            case 34836 -> VK_FORMAT_R32G32B32A32_SFLOAT;
            default -> VK_FORMAT_R8G8B8A8_UNORM;
        };
    }
    public static void texImage2D(int t,int l,int fmt,int w,int h,int border,int kind,int type,ByteBuffer pixels) {
        if (w<=0 || h<=0) return;
        Texture image=texture();
        if (l==0) image.allocate(w,h,format(fmt),pixels!=null);
        image.upload(l,0,0,w,h,kind,pixels);
    }
    public static void texImage2D(int t,int l,int fmt,int w,int h,int border,int kind,int type,long ptr) {
        texImage2D(t,l,fmt,w,h,border,kind,type,ptr==0 ? null : MemoryUtil.memByteBuffer(ptr,w*h*4));
    }
    public static void texSubImage2D(int t,int l,int x,int y,int w,int h,int kind,int type,ByteBuffer pixels) {
        texture().upload(l,x,y,w,h,kind,pixels);
    }
    public static void getTexImage(int t,int l,int kind,int type,ByteBuffer dst) {
        var a=texture();
        a.read(l,0,0,Math.max(1,a.w>>l),Math.max(1,a.h>>l),dst);
        reads++;
    }

    public static int genFramebuffers() { int id=next++; targets.put(id,new Target());return id; }
    public static void deleteFramebuffers(int id) { if (id!=0) targets.remove(id);if(read==id)read=0;if(write==id)write=0; }
    public static void bindFramebuffer(int target,int id) {
        if (target!=36009) read=id;
        if (target!=36008) write=id;
    }
    public static int checkFramebufferStatus(int target) {
        var f=targets.get(target==36008?read:write);
        return f!=null && (f.rgba!=null || f.z!=null) ? 36053 : 36055;
    }
    public static void framebufferTexture2D(int target,int point,int textureType,int id,int mip) {
        Target f=targets.get(target==36008?read:write);
        Texture image=id==0 ? null : images.get(id);
        if (point==36064) f.rgba=image;
        else if (point==36096 || point==33306) f.z=image;
        else throw new IllegalStateException("attachment "+point);
    }
    public static int genRenderbuffers() { return genTextures(); }
    public static void deleteRenderbuffers(int id) { deleteTextures(id); }
    public static void bindRenderbuffer(int t,int id) { rb=id; }
    public static void framebufferRenderbuffer(int target,int point,int t,int id) { framebufferTexture2D(target,point,t,id,0); }
    public static void renderbufferStorage(int type,int format,int w,int h) { images.get(rb).allocate(w,h,format(format),false); }
    public static void renderbufferStorageMultisample(int type,int samples,int format,int w,int h) {
        need(samples<=1,"MSAA requires multisample pipeline");
        renderbufferStorage(type,format,w,h);
    }
    public static void texImage2DMultisample(int type,int samples,int fmt,int w,int h,boolean fixed) {
        need(samples<=1,"multisample texture");
        texture().allocate(w,h,format(fmt),false);
    }
    public static void blitFramebuffer(int x,int y,int x1,int y1,int u,int v,int u1,int v1,int bits,int filter) {
        gpu.endPass();
        Target a=target(read),b=target(write);
        if (a.rgba!=null && a.rgba.surface) { y=a.rgba.h-y;y1=a.rgba.h-y1; }
        if (b.rgba!=null && b.rgba.surface) { v=b.rgba.h-v;v1=b.rgba.h-v1; }
        for (int i=0;i<2;i++) {
            if ((bits&(i==0 ? 16384 : 256))==0) continue;
            Texture from=i==0?a.rgba:a.z,to=i==0?b.rgba:b.z;
            if (from==null || to==null) continue;
            need(from!=to,"overlapping blit");
            from.layout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            to.transfer(0,Math.min(u,u1),Math.min(v,v1),Math.abs(u1-u),Math.abs(v1-v));
            try (var s=MemoryStack.stackPush()) {
                var region=VkImageBlit.calloc(1,s);
                var rect=region.get(0);
                rect.srcSubresource().set(from.aspect,0,0,1);
                rect.dstSubresource().set(to.aspect,0,0,1);
                rect.srcOffsets(0).set(x,y,0); rect.srcOffsets(1).set(x1,y1,1);
                rect.dstOffsets(0).set(u,v,0); rect.dstOffsets(1).set(u1,v1,1);
                vkCmdBlitImage(gpu.cmd,from.id,from.layout,to.id,to.layout,region,filter==9729 && i==0 ? VK_FILTER_LINEAR:VK_FILTER_NEAREST);
            }
        }
    }
    public static void readBuffer(int source) { need(source==1029 || source==36064,"read buffer "+source); }
    public static void readPixels(int x,int y,int w,int h,int kind,int type,ByteBuffer dst) {
        reads++;
        var t=target(read);
        var a=kind==6402?t.z:t.rgba;
        boolean flip=t.rgba!=null && t.rgba.surface;
        a.read(0,x,flip?a.h-y-h:y,w,h,dst);
        if (flip) for (int row=0;row<h/2;row++) {
            int j=dst.position()+row*w*4,k=dst.position()+(h-1-row)*w*4;
            for (int col=0;col<w;col++,j+=4,k+=4) {
                int value=dst.getInt(j);
                dst.putInt(j,dst.getInt(k)).putInt(k,value);
            }
        }
        if ((kind==32993)!=a.surface) for (int i=dst.position();i<dst.position()+4*w*h;i+=4) {
            byte red=dst.get(i);
            dst.put(i,dst.get(i+2)).put(i+2,red);
        }
    }
    public static void readPixels(int x,int y,int w,int h,int kind,int type,long ptr) {
        if (ptr==0) {
            Data b=data(35051);
            b.clearShadow();
            b.shadow=ByteBuffer.allocateDirect(w*h*4).order(ByteOrder.nativeOrder());
            readPixels(x,y,w,h,kind,type,b.shadow);
        } else readPixels(x,y,w,h,kind,type,MemoryUtil.memByteBuffer(ptr,w*h*4));
    }
    public static long fenceSync(int type,int flags) { return gpu.sent+1; }
    public static int clientWaitSync(long id,int flags,long timeout) { return 37146; }
    public static void deleteSync(long id) {}

    public static int genBuffers() { int id=next++;buffers.put(id,new Data());return id; }
    public static void genBuffers(int[] ids) { Arrays.setAll(ids,i->genBuffers()); }
    public static void deleteBuffers(int id) { var b=buffers.remove(id);if(b!=null)b.free(); }
    public static void bindBuffer(int t,int id) { bound.put(t,id); }
    public static void bindBufferRange(int t,int index,int id,long offset,long size) {
        blocks[index]=buffers.get(id);
        blockSizes[index]=Math.toIntExact(size); blockAt[index]=Math.toIntExact(offset);
        bindBuffer(t,id);
    }
    static Data data(int t) {
        Data result=buffers.get(bound.get(t));
        if (result==null) throw new IllegalStateException("unbound buffer target "+t);
        return result;
    }
    public static void bufferData(int t,long size,int usage) {
        Data b=data(t);
        b.free();
        b.size=Math.toIntExact(size);
        if (b.size==0) return;
        if (t==35345 || t==35051) b.shadow=ByteBuffer.allocateDirect(b.size).order(ByteOrder.nativeOrder());
        else b.storage=gpu.buffer(b.size,false);
    }
    public static void bufferData(int t,ByteBuffer src,int usage) {
        var b=data(t);
        int n=src.remaining();
        if (n==0) return;
        b.serial=-1;
        if (t==34962 && usage==35044) {
            // Static tessellator vertices can have a non-word stride. Store
            // them once, after the VAO establishes the exact byte layout.
            b.free();
            b.vertexPage(n);
            b.staticStride=-1;
            b.size=n;
            b.shadow.put(0,src,src.position(),n);
        } else if (t==34962) {
            if (b.shadow==null || b.shadow.capacity()<n) b.vertexPage(n);
            b.bound=null;
            b.shadow.put(0,src,src.position(),n);
            b.size=n;
        } else {
            bufferData(t,n,usage);
            bufferSubData(t,0,src);
        }
    }
    public static void bufferData(int t,float[] src,int usage) {
        var buf=ByteBuffer.allocate(src.length*4).order(ByteOrder.nativeOrder());
        buf.asFloatBuffer().put(src);
        bufferData(t,buf,usage);
    }
    public static void removed(boolean removed,int id,net.minecraft.client.render.terrain.VertexBuffer.Entry<?> entry) {
        if (!TerrainPackets.ENABLED || !removed || entry==null) return;
        Data b=buffers.get(id);
        if (b!=null && b.packets!=null) b.packets.remove(Math.toIntExact(entry.position));
    }
    public static void entry(int t,long at,ByteBuffer src,boolean terrain) {
        if (TerrainPackets.ENABLED && terrain && src.hasRemaining()) {
            var b=data(t);
            if (b.packets==null) b.packets=new TerrainPackets();
            ByteBuffer words=b.packets.encode(Math.toIntExact(at),src);
            if (words!=null) {
                store(b,TerrainPackets.aligned((int)at),words);
                return;
            }
        }
        bufferSubData(t,at,src);
    }
    public static void bufferSubData(int t,long at,ByteBuffer src) {
        var b=data(t);
        int n=src.remaining();
        if (n==0) return;
        if (b.shadow!=null) { b.serial=-1; b.shadow.put((int)at,src,src.position(),n); return; }
        if (b.pairs && t==34962 && b.size>=1<<20) b.pairs=pairOrder(src);
        store(b,at,src);
    }
    static void store(Data b,long at,ByteBuffer src) {
        int n=src.remaining();
        b.bound=null;
        int start=gpu.reserve(n,16);
        gpu.slot.arena.mapped.put(start,src,src.position(),n);
        copy(gpu.slot.arena.id,b.storage.id,start,at,n);
    }
    static void freeze(Data b,int stride) {
        b.bound=SceneVisibility.Bound.capture(b,stride);
        int from=b.expose(0,b.size,stride);
        int aligned=(stride+3)&-4;
        int n=b.size/stride*aligned;
        need(n>0 && b.size%stride==0,"partial static mesh "+b.size+"/"+stride);
        b.storage=gpu.buffer(n,false);
        copy(gpu.slot.arena.id,b.storage.id,from,0,n);
        b.staticStride=aligned;
        // The fenced arena owns the bytes after the transfer is encoded.
        var bound=b.bound;
        b.clearShadow();
        b.bound=bound;
    }
    static void copy(long src,long dst,long a,long b,long n) {
        try (var s=MemoryStack.stackPush()) {
            gpu.bufferBarrier();
            var region=VkBufferCopy.calloc(1,s);
            region.get(0).set(a,b,n);
            vkCmdCopyBuffer(gpu.cmd,src,dst,region);
            gpu.bufferBarrier();
        }
    }
    public static void copyBufferSubData(int from,int to,long a,long b,long n) {
        if (n<=0) return;
        Data src=data(from),dst=data(to);
        if (src.packets!=null) {
            need(a==0 && b==0 && n==src.size && dst.packets==null,"unexpected packet relocation");
            dst.packets=src.packets;
        }
        dst.bound=null;
        dst.pairs&=src.pairs;
        copy(src.storage.id,dst.storage.id,a,b,n);
    }
    public static ByteBuffer mapBuffer(int t,int access) {
        var b=data(t);
        b.pooled=false;
        return b.shadow;
    }
    public static boolean unmapBuffer(int t) { return true; }
    public static void getBufferSubData(int t,long at,ByteBuffer dst) {
        Data b=data(t);
        if (b.shadow!=null) { dst.put(dst.position(),b.shadow,(int)at,dst.remaining()); return; }
        var read=b.packets==null ? null : b.packets.probe(Math.toIntExact(at),dst.remaining());
        int n=read==null?dst.remaining():read.expected().length;
        var host=gpu.buffer(n,true);
        try {
            copy(b.storage.id,host.id,read==null?at:read.offset(),0,n); gpu.sync();
            if (read!=null && host.mapped.mismatch(ByteBuffer.wrap(read.expected()))!=-1)
                throw new AssertionError("device terrain packet mismatch");
            dst.put(dst.position(),read==null?host.mapped:read.result(),0,dst.remaining());
        } finally { host.free(); }
    }
    public static int genVertexArrays() { int id=next++; meshes.put(id,new Mesh());return id; }
    public static void genVertexArrays(int[] ids) { Arrays.setAll(ids,i->genVertexArrays()); }
    public static void deleteVertexArrays(int id) { if(id!=0)meshes.remove(id); }
    public static void bindVertexArray(int id) { array=id; }
    static Attribute input(int index) { return meshes.get(array).input[index]; }
    private static void enabled(int i,boolean value) {
        Mesh m=meshes.get(array);
        if (m.input[i].enabled!=value) { m.input[i].enabled=value; m.valid=false; }
    }
    public static void enableVertexAttribArray(int i) { enabled(i,true); }
    public static void disableVertexAttribArray(int i) { enabled(i,false); }
    public static void vertexAttribDivisor(int i,int divisor) {
        Mesh m=meshes.get(array);
        if (m.input[i].divisor!=divisor) { m.input[i].divisor=divisor; m.valid=false; }
    }
    public static void vertexAttribPointer(int i,int width,int type,boolean normalized,int stride,long offset) {
        Mesh m=meshes.get(array);
        Attribute a=m.input[i];
        Data source=data(34962);
        int bytes=stride!=0 ? stride : width*(type==5126?4:type==5123 || type==5122?2:1);
        // BTA switches texture pages by moving all five glyph pointers by
        // start * 17. The uploaded instance rows are padded to twenty bytes.
        // Map the complete row index as well as the offset inside the row.
        if (stride==17 && offset>=17) offset+=(offset/17)*3;
        int at=stride==27 && offset==23 && type==5126 ? 24 : Math.toIntExact(offset);
        if (a.buffer!=source || a.width!=width || a.type!=type || a.normalized!=normalized
                || a.stride!=bytes || a.offset!=at) m.valid=false;
        a.buffer=source;
        a.width=width;
        a.type=type;
        a.normalized=normalized;
        a.stride=bytes;
        a.offset=at;
        if ((a.stride&3)!=0 && a.buffer.storage!=null && a.buffer.shadow==null && a.buffer.size>0) {
            // Static interleaved meshes can be allocated before their format is specified.
            need(a.type!=5126 || (a.offset&3)==0,"unaligned static vertex");
        }
    }
    public static void vertexAttrib1f(int i,float f) { vertexAttrib4f(i,f,0,0,1); }
    public static void vertexAttrib3f(int i,float x,float y,float z) { vertexAttrib4f(i,x,y,z,1); }
    public static void vertexAttrib4f(int i,float x,float y,float z,float w) {
        float[] a=constants[i];a[0]=x;a[1]=y;a[2]=z;a[3]=w;
    }
    public static int createProgram() { int id=next++;programs.put(id,new Program());return id; }
    public static int createShader(int type) { int id=next++;stages.put(id,new Program.Stage(type));return id; }
    public static void shaderSource(int stage,CharSequence source) { stages.get(stage).text=source.toString(); }
    public static void compileShader(int stage) { need(stages.get(stage).text!=null,"missing shader"); }
    public static void attachShader(int id,int stage) { programs.get(id).stages.add(stages.get(stage)); }
    public static void linkProgram(int id) { programs.get(id).link(); }
    public static void deleteShader(int id) { stages.remove(id); }
    public static void deleteProgram(int id) {
        var p=programs.remove(id);
        if (p!=null) { pipe.drop(p);p.release(); }
    }
    public static void useProgram(int id) { program=id; }
    public static int getShaderi(int id,int what) { return what==35713 && stages.containsKey(id)?1:0; }
    public static int getProgrami(int id,int what) { return what==35714 && programs.containsKey(id)?1:0; }
    public static String getShaderInfoLog(int id,int size) { return ""; }
    public static String getProgramInfoLog(int id,int size) { return ""; }
    public static int getUniformLocation(int id,CharSequence key) { return programs.get(id).locations.getOrDefault(key.toString(),-1); }
    public static int getUniformBlockIndex(int id,CharSequence key) {
        Program p=programs.get(id);
        for (int i=0;i<3;i++) if (p.blocks[i] && key.toString().equals(Program.BLOCKS[i])) return i;
        return -1;
    }
    public static void uniformBlockBinding(int id,int index,int binding) { if (index>=0) programs.get(id).bindings[index]=binding; }
    static ByteBuffer params() {
        Program p=programs.get(program);
        p.dirty=true;
        return p.data;
    }
    public static void uniform1f(int i,float x) { if(i>=0)params().putFloat(i,x); }
    public static void uniform2f(int i,float x,float y) { if(i>=0)params().putFloat(i,x).putFloat(i+4,y); }
    public static void uniform3f(int i,float x,float y,float z) { if(i>=0)params().putFloat(i,x).putFloat(i+4,y).putFloat(i+8,z); }
    public static void uniform4f(int i,float x,float y,float z,float w) { if(i>=0)params().putFloat(i,x).putFloat(i+4,y).putFloat(i+8,z).putFloat(i+12,w); }
    public static void uniform1i(int i,int x) {
        if (i>=4096) programs.get(program).units[i-4096]=x;
        else if (i>=0) params().putInt(i,x);
    }
    public static void uniform2i(int i,int x,int y) { if(i>=0)params().putInt(i,x).putInt(i+4,y); }
    public static void uniform3i(int i,int x,int y,int z) { if(i>=0)params().putInt(i,x).putInt(i+4,y).putInt(i+8,z); }
    public static void uniform4i(int i,int x,int y,int z,int w) { if(i>=0)params().putInt(i,x).putInt(i+4,y).putInt(i+8,z).putInt(i+12,w); }
    public static void uniformMatrix4fv(int i,boolean transpose,FloatBuffer values) {
        if (i<0) return;
        var b=params();
        for (int j=0;j<16;j++) b.putFloat(i+4*j,values.get(values.position()+(transpose?(j%4)*4+j/4:j)));
    }
    public static void getUniformfv(int id,int location,float[] out) {
        var src=programs.get(id).data;
        for(int i=0;i<out.length;i++) out[i]=src.getFloat(location+4*i);
    }
    public static void drawArrays(int mode,int first,int count) { if(count>0)pipe.draw(mode,first,count,1,null,null); }
    public static void drawArraysInstanced(int mode,int first,int count,int instances) {
        if(count>0 && instances>0)pipe.draw(mode,first,count,instances,null,null);
    }
    public static void multiDrawArrays(int mode,IntBuffer starts,IntBuffer counts) {
        if (starts.hasRemaining()) pipe.draw(mode,0,0,1,starts,counts);
    }
}
