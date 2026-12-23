package dev.kxnar.bta.vk;

import dev.kxnar.bta.mesh.*;
import java.nio.*;
import java.util.Arrays;
import net.minecraft.client.render.renderer.*;
import net.minecraft.core.world.World;
import org.joml.*;
import org.joml.Math;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK13.*;
import static dev.kxnar.bta.vk.Device.*;

/**
 * Every section the camera may see, in one buffer that the vertex shader reads.
 * The game thread writes finished packets straight into video memory where that
 * is mapped, which covers integrated GPUs and resizable BAR, and stages them
 * elsewhere. The space of a replaced packet is reused once no frame reads it.
 */
public final class Terrain implements Packet.Store {
    private static final int START=64*M,MOST=1<<30;
    /** Quads that are cheaper to draw than another command. */
    private static final int GAP=8;
    private Device.Buffer buffer;
    private Space space=new Space(16);
    private long uploads,bytes,grown,commands,quads,frames,rebuilds;

    void open() {
        buffer=gpu.direct(START);
        TerrainView.MAIN.store(this);
    }

    void close() {
        System.out.println(stats());
        TerrainView.MAIN.store(null);
        if (buffer!=null) buffer.free();
        for (var b:lists) if (b!=null) b.free();
        if (coming!=null) {
            var spare=coming.join();
            if (spare!=null) spare.free();
            coming=null;
        }
        buffer=null;
    }

    @Override public int put(Packet packet) {
        int size=packet.size+15&-16;
        long at=space.take(size);
        if (at+size>buffer.length || early && coming!=null && coming.isDone()) grow(at+size);
        else if (coming==null && buffer.length<MOST && space.top()>buffer.length/16*13) prepare(next(buffer.length));
        // While the GPU is still filling the lower part, anything written there from here would be lost.
        if (buffer.mapped!=null && at>=filling) buffer.mapped.put((int)at,packet.data,0,packet.size);
        else {
            int from=gpu.reserve(size,16);
            gpu.slot.arena.mapped.put(from,packet.data,0,packet.size);
            Commands.copy(gpu.slot.arena.id,buffer.id,from,at,size);
        }
        uploads++;
        bytes+=size;
        return (int)(at>>4);
    }

    @Override public void free(int at,int words) { gpu.slot.freed.add((long)words<<32|at); }

    /** No frame that could read these packets is still running. */
    void reclaim(Slot slot) {
        if (slot==filler) {
            filler=null;
            filling=0;
        }
        for (int i=0;i<slot.freed.size();i++) {
            long range=slot.freed.getLong(i);
            space.free((range&0xffffffffL)<<4,range>>>32<<4);
        }
        slot.freed.clear();
    }

    /** The next buffer. Drivers clear new memory, which takes too long for a frame. */
    private java.util.concurrent.CompletableFuture<Device.Buffer> coming;
    /** The submission that copies the previous buffer, and how much of this one it writes. */
    private Slot filler;
    private long filling;

    private static int next(int length) { return (int)Math.min(MOST,length*2L); }

    /** To be used as soon as it is there, and not only once the current one is full. */
    private boolean early;

    /**
     * Has room for a view of this many columns. Growing while the world loads
     * would copy all of it, and hold up the GPU while it clears the memory.
     */
    @Override public void expect(int columns) {
        int size=buffer.length;
        while (size<MOST && size<columns*40_000L) size=next(size);
        if (size==buffer.length || coming!=null) return;
        early=true;
        prepare(size);
    }

    private void prepare(int size) {
        if (size>Integer.toUnsignedLong(gpu.storageLimit)) return;
        var result=coming=new java.util.concurrent.CompletableFuture<>();
        var thread=new Thread(null,()->{
            Device.Buffer made=null;
            try {
                made=gpu.direct(size);
                // Otherwise the game thread takes the page faults.
                if (made.mapped!=null) for (int i=0;i<size;i+=4096) made.mapped.put(i,(byte)0);
            } catch (Throwable full) {
                // Growing reports it if there is still no memory by then.
            } finally { result.complete(made); }
        },"BTA terrain memory",0,false);
        thread.setDaemon(true);
        thread.start();
    }

    private void grow(long need) {
        need(need<=Math.min(MOST,Integer.toUnsignedLong(gpu.storageLimit)),"terrain needs "+need+" bytes");
        var old=buffer;
        var made=coming==null?null:coming.join();
        coming=null;
        early=false;
        if (made==null && old.length>=need) return;
        if (made!=null && made.length<need) {
            made.free();
            made=null;
        }
        buffer=made!=null?made:gpu.direct((int)Math.min(MOST,Math.max(old.length*2L,(need+M-1)&-M)));
        Commands.settle();
        int used=(int)Math.min(old.length,space.top());
        Commands.copy(old.id,buffer.id,0,0,used);
        Commands.settle();
        // Earlier frames still read the old one.
        gpu.slot.retired.add(old::free);
        filler=gpu.slot;
        filling=used;
        grown++;
    }

    // ---- Drawing.

    /** Bits of a draw's instance number: packet address, region, {@link Packet#TABLE}. */
    static final int ADDRESS=(1<<26)-1,REGIONS=32;

    /** The commands of one pass. */
    private static final class Pass {
        int[] list=new int[5*1024];
        int n,quads,sections;
        long version;

        void add(int first,int count,int instance,int copies) {
            quads+=count;
            while (count>0) {
                int part=Math.min(count,Pipeline.QUADS),i=n++*5;
                if (i==list.length) list=Arrays.copyOf(list,i*2);
                list[i]=part*6;
                list[i+1]=copies;
                list[i+2]=0;
                list[i+3]=first*4;
                list[i+4]=instance;
                first+=part;
                count-=part;
            }
        }

        void clear() {
            n=quads=sections=0;
            version++;
        }
    }

    private final Pass solid=new Pass(),cut=new Pass(),hidden=new Pass(),water=new Pass(),folded=new Pass();
    private long version=-1;
    private boolean single,nearest,layered;
    // Regions of the current grid, 512 blocks wide.
    private int lowX,lowZ,wide;

    private int instance(TerrainView view,int slot,int pass,Packet packet) {
        int region=((view.atZ[slot]>>9)-lowZ)*wide+(view.atX[slot]>>9)-lowX;
        return view.address[slot*2+pass]|region<<26|packet.flags;
    }

    private static void runs(Pass pass,int[] starts,int from,int faces,int at) {
        int first=0,end=0;
        for (int run=0;run<Facing.COUNT;run++) {
            int a=starts[from+run],b=starts[from+run+1];
            if (a==b || (faces&1<<run)==0) continue;
            if (a-end>GAP || end==0) {
                pass.add(first,end-first,at,1);
                first=a;
            }
            end=b;
        }
        pass.add(first,end-first,at,1);
    }

    private void build(TerrainView view,boolean culls,boolean probing) {
        // Runs may only be skipped if the rasterizer would drop them as well.
        culls&=view.oneEye;
        boolean ahead=layered && view.ordered,same=version==view.version && single==culls && nearest==ahead;
        // What the GPU reports back changes from frame to frame.
        if (same && !probing) return;
        version=view.version;
        single=culls;
        nearest=ahead;
        rebuilds++;
        solid.clear();
        cut.clear();
        hidden.clear();
        boxes=told=groups=0;
        round++;
        for (int i=0;i<view.count;i++) {
            int slot=view.visible[i];
            var packet=view.parts[slot*2];
            if (packet==null) continue;
            solid.sections++;
            boolean here=!probing || packet.box==null || close(view,slot,packet.box);
            if (!here && !seen[slot] && gather(view,slot)) continue;
            int at=instance(view,slot,0,packet);
            int[] starts=packet.starts;
            if (starts==null) cut.add(0,packet.quads,at,1);
            else {
                int faces=packet.box==null || !culls?~0:faces(view,slot,packet.box);
                runs(solid,starts,0,faces,at);
                runs(cut,starts,Facing.COUNT,faces,at);
            }
            // Look again now and then whether visible sections still are.
            if (here || (slot+turn&7)!=0 || boxes+groups==BOXES) continue;
            answers(slot);
            box(view,packet.box,view.atX[slot],view.atY[slot],view.atZ[slot],0,0,0,boxes);
        }
        for (int g=0;g<groups;g++) {
            System.arraycopy(reach,g*6,span,0,6);
            // The camera can be in the box around them without being close to any of them.
            boolean here=close(view,span[0],span[1],span[2],span[3],span[4],span[5]);
            int first=hidden.n;
            // Rarely drawn, so one command each has to do.
            for (int slot=head[g];slot>=0;slot=link[slot]) {
                var packet=view.parts[slot*2];
                (here?cut:hidden).add(0,packet.quads,instance(view,slot,0,packet),here?1:0);
                if (!here) answers(slot);
            }
            if (!here) box(view,null,0,0,0,first,hidden.n-first,0,boxes);
        }
        if (same) return;
        water.clear();
        folded.clear();
        lakes=0;
        // Furthest first, as blending wants it. But BTA usually draws only the depth first, so that
        // no more than one layer shows. The nearest layer that comes first has the same effect.
        // Only sections that can cover parts of themselves still need to draw that depth.
        for (int i=0;i<view.count;i++) {
            int slot=view.visible[nearest?i:view.count-1-i];
            var packet=view.parts[slot*2+1];
            if (packet==null) continue;
            int at=instance(view,slot,1,packet);
            water.sections++;
            if (packet.box!=null && packet.quads<=Pipeline.QUADS) {
                if (lake.length<lakes*3+3) lake=Arrays.copyOf(lake,lake.length*2);
                lake[lakes*3]=slot;
                lake[lakes*3+1]=water.n;
                lake[lakes++*3+2]=nearest && packet.flat?-1:folded.n;
            }
            water.add(0,packet.quads,at,1);
            if (!nearest || !packet.flat) folded.add(0,packet.quads,at,1);
        }
    }

    // ---- Holes in the pictures of blocks.

    private Holes holes;
    @Override public Holes holes() {
        var image=atlas();
        if (image==null || image.cover==null) return holes=null;
        var result=image.cover.holes();
        for (var moving:net.minecraft.client.Minecraft.getMinecraft().textureManager.dynamicTextures.values()) {
            var at=moving.targetTexture;
            if (at.parentAtlas==net.minecraft.client.render.texture.stitcher.TextureRegistry.worldAtlas) result.add(at.iconX,at.iconY,at.width,at.height);
        }
        return holes=result;
    }

    private static Texture atlas() {
        var texture=net.minecraft.client.render.texture.stitcher.TextureRegistry.worldAtlas.layerTextureMap.get("color");
        return texture==null?null:Commands.images.get(texture.id());
    }

    /** Whether alpha comes from the picture alone. */
    boolean whole(Texture light) { return holes!=null && !holes.stale && Ground.opaque && light!=null && light.cover!=null && light.cover.solid; }

    // ---- Sections behind others. First comes what recent frames could see. Then
    // the boxes of all other sections are tested against that, on the GPU, and
    // only those with a visible pixel are drawn. Nothing depends on old results
    // but the order, so nothing can be missing.

    private static final int BOXES=5461;
    private static final boolean PROBE=!Boolean.getBoolean("btaopt.disable.probes");
    private boolean[] seen=new boolean[0];
    private final int[] box=new int[BOXES*Probe.WORDS];
    private int boxes,turn;
    private final int[][] asked=new int[4][];

    private static boolean close(TerrainView view,int slot,byte[] box) {
        int x=view.atX[slot],y=view.atY[slot],z=view.atZ[slot];
        return close(view,x+box[0],y+box[1],z+box[2],x+box[3],y+box[4],z+box[5]);
    }

    private static boolean close(TerrainView view,int x0,int y0,int z0,int x1,int y1,int z1) {
        double x=view.eyeX,y=view.eyeY,z=view.eyeZ;
        return x>x0-1 && y>y0-1 && z>z0-1 && x<x1+1 && y<y1+1 && z<z1+1;
    }

    private static int side(double eye,int low,int high) { return eye<low?1:eye>high?2:0; }

    // Hidden sections are tested in groups of up to eight. All of a group is drawn
    // if any pixel of the box around it shows, and asked about one by one from then on.
    private static final int GROUPS=1<<15;
    private final int[] mine=new int[GROUPS],since=new int[GROUPS],head=new int[BOXES],reach=new int[BOXES*6],span=new int[6];
    private int[] link=new int[0];
    private int groups,round;

    /** False if there is no box left to test it with, so that it has to be drawn. */
    private boolean gather(TerrainView view,int slot) {
        int x=view.atX[slot],y=view.atY[slot],z=view.atZ[slot],key=(x>>5&63)<<9|(z>>5&63)<<3|y>>5&7;
        var b=view.parts[slot*2].box;
        int g=mine[key];
        if (since[key]!=round) {
            if (boxes+groups==BOXES) return false;
            since[key]=round;
            g=mine[key]=groups++;
            head[g]=-1;
            for (int i=0;i<3;i++) {
                reach[g*6+i]=Integer.MAX_VALUE;
                reach[g*6+3+i]=Integer.MIN_VALUE;
            }
        }
        link[slot]=head[g];
        head[g]=slot;
        for (int i=0,at=x;i<3;i++,at=i==1?y:z) {
            reach[g*6+i]=Math.min(reach[g*6+i],at+b[i]);
            reach[g*6+3+i]=Math.max(reach[g*6+3+i],at+b[i+3]);
        }
        return true;
    }

    /** Sections whose fate the next box tells, as pairs of section and box. */
    private int[] tells=new int[2048];
    private int told;
    private void answers(int slot) {
        if (told*2==tells.length) tells=Arrays.copyOf(tells,told*4);
        tells[told*2]=slot;
        tells[told++*2+1]=boxes;
    }

    /** Water that nothing solid hides: section, command, and command that only draws depth or -1. */
    private int[] lake=new int[3*256];
    private int lakes;

    /** @param b null to use {@link #span} */
    private void box(TerrainView view,byte[] b,int x,int y,int z,int first,int count,int second,int bit) {
        int i=boxes*Probe.WORDS,w,h,d;
        if (b==null) {
            x=span[0]; y=span[1]; z=span[2];
            w=span[3]-x; h=span[4]-y; d=span[5]-z;
        } else {
            x+=b[0]; y+=b[1]; z+=b[2];
            w=b[3]-b[0]; h=b[4]-b[1]; d=b[5]-b[2];
        }
        box[i]=Float.floatToRawIntBits(x-originX);
        box[i+1]=Float.floatToRawIntBits(y-originY);
        box[i+2]=Float.floatToRawIntBits(z-originZ);
        box[i+3]=w | h<<8 | d<<16 | (side(view.eyeX,x,x+w) | side(view.eyeY,y,y+h)<<2 | side(view.eyeZ,z,z+d)<<4)<<24;
        box[i+4]=first;
        box[i+5]=count;
        box[i+6]=bit;
        box[i+7]=second;
        boxes++;
    }

    private static int faces(TerrainView view,int slot,byte[] box) {
        return Facing.visible((float)(view.eyeX-view.atX[slot]),(float)(view.eyeY-view.atY[slot]),
                (float)(view.eyeZ-view.atZ[slot]),box[0],box[1],box[2],box[3],box[4],box[5]);
    }

    // The search and the command lists are made by the thread that records the
    // draws, while the game thread goes on with the rest of the frame. Whatever
    // changes the view on the game thread waits for that first.
    private final Matrix4f projection=new Matrix4f(),base=new Matrix4f();
    private double x,y,z;
    private boolean sealed,culls;
    private Device.Buffer[] lists=new Device.Buffer[0];
    private final long[][] written=new long[2][];
    private Device.Buffer list;
    int which;
    private int room,originX,originY,originZ;
    private long colour,deep,pipeline,whole,probe;
    private int placed;
    private int across,down;

    /** What the solid pass draws to, and with. The last one is 0 if boxes cannot be tested. */
    void target(Commands.Target f,long pipeline,long whole,long probe) {
        this.whole=whole;
        colour=f.rgba==null?0:f.rgba.target;
        placed=f.rgba==null?0:f.rgba.layout;
        deep=f.z==null?0:f.z.target;
        across=f.rgba==null?0:f.rgba.w;
        down=f.rgba==null?0:f.rgba.h;
        this.pipeline=pipeline;
        this.probe=probe;
    }

    /** Space for this frame's commands. Belongs to the submission that is being recorded. */
    void claim() {
        var view=TerrainView.MAIN;
        which=gpu.frame();
        drained=false;
        if (lists.length<=which) {
            lists=Arrays.copyOf(lists,which+1);
            for (int i=0;i<2;i++) written[i]=Arrays.copyOf(written[i]==null?new long[0]:written[i],which+1);
        }
        // A section can take several commands, but no scene shows that many sections from everywhere.
        room=view.atX.length*3+1024;
        flagsAt=room*10+BOXES*Probe.WORDS;
        int size=flagsAt*4+BOXES/8+4;
        list=lists[which];
        if (list==null || list.length<size) {
            var old=list;
            if (old!=null) gpu.slot.retired.add(old::free);
            list=lists[which]=gpu.drawBuffer(size,"btaopt.localLists");
            written[0][which]=written[1][which]=-1;
            asked[which]=null;
        }
        if (seen.length!=view.atX.length) {
            seen=new boolean[view.atX.length];
            link=new int[seen.length];
            Arrays.fill(asked,null);
        }
        // This submission was waited for, so its answers are complete.
        int[] slots=asked[which];
        if (slots==null) return;
        asked[which]=null;
        for (int i=0;i<slots.length;i+=2)
            seen[slots[i]]=(list.mapped.getInt((flagsAt+(slots[i+1]>>5))*4)>>>slots[i+1]&1)!=0;
    }
    private int flagsAt;

    private void put(int[] from,int words,int at) {
        list.mapped.duplicate().order(ByteOrder.nativeOrder()).position(at*4).slice().order(ByteOrder.nativeOrder()).asIntBuffer().put(from,0,words);
    }

    private void search(boolean probing) {
        var view=TerrainView.MAIN;
        view.update(projection,base,x,y,z,sealed);
        turn++;
        build(view,culls,probing && view.oneEye);
    }

    /** Called while recording. Starts with the solid pass. */
    void record(VkCommandBuffer cmd,int kind) {
        if (kind==0) solid(cmd);
        else {
            int n=Math.min(water.n,room),m=Math.min(folded.n,room-n),at=room*5;
            if (!drained && written[1][which]!=water.version) {
                written[1][which]=water.version;
                put(water.list,n*5,at);
                put(folded.list,m*5,at+n*5);
            }
            if (kind==FOLDED) {
                at+=n*5;
                n=m;
            }
            if (n==0) return;
            commands+=n;
            quads+=(kind==FOLDED?folded:water).quads;
            vkCmdDrawIndexedIndirect(cmd,list.id,at*4L,n,20);
        }
    }

    private void solid(VkCommandBuffer cmd) {
        boolean probing=PROBE && probe!=0 && !(Device.PROFILE && FrameStats.without("probes"));
        search(probing);
        int k=Math.min(solid.n,room),n=k+Math.min(cut.n,room-k),m=Math.min(hidden.n,room-n);
        if (boxes!=0 || written[0][which]!=solid.version) {
            written[0][which]=solid.version;
            put(solid.list,k*5,0);
            put(cut.list,(n-k)*5,k*5);
        }
        if (k!=0) {
            if (whole!=pipeline) vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,whole);
            vkCmdDrawIndexedIndirect(cmd,list.id,0,k,20);
            if (whole!=pipeline) vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,pipeline);
        }
        // What has holes, once most of what hides it is there.
        if (n!=k) vkCmdDrawIndexedIndirect(cmd,list.id,k*20L,n-k,20);
        int asking=boxes;
        if (probing) lakes();
        commands+=n+m;
        quads+=solid.quads+cut.quads+hidden.quads; cuts+=cut.quads; cutDraws+=cut.n;
        late+=hidden.quads;
        if (boxes==0) return;
        tests+=boxes;
        put(hidden.list,m*5,n*5);
        for (int i=0;i<asking;i++) {
            // Behind the commands that are drawn in any case.
            box[i*Probe.WORDS+4]=(n+box[i*Probe.WORDS+4])*5+1;
            box[i*Probe.WORDS+6]=flagsAt*32+i;
        }
        put(box,boxes*Probe.WORDS,room*10);
        for (int i=0;i<boxes+31>>5;i++) list.mapped.putInt((flagsAt+i)*4,0);
        asked[which]=Arrays.copyOf(tells,told*2);
        try (var s=MemoryStack.stackPush()) {
            var info=VkDescriptorBufferInfo.calloc(1,s);
            info.get(0).set(list.id,0,VK_WHOLE_SIZE);
            var set=VkWriteDescriptorSet.calloc(1,s);
            set.get(0).sType$Default().dstBinding(13).descriptorCount(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(info);
            org.lwjgl.vulkan.KHRPushDescriptor.vkCmdPushDescriptorSetKHR(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,Commands.pipe.layout,0,set);
            vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,probe);
            vkCmdDrawIndexed(cmd,boxes*18,1,0,0,room*10);
            vkCmdEndRendering(cmd);
            var barrier=VkMemoryBarrier.calloc(1,s);
            barrier.get(0).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_INDIRECT_COMMAND_READ_BIT|VK_ACCESS_HOST_READ_BIT);
            vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT|VK_PIPELINE_STAGE_HOST_BIT,0,barrier,null,null);
            var again=VkRenderingInfo.calloc(s).sType$Default().layerCount(1);
            again.renderArea().extent().set(across,down);
            var c=VkRenderingAttachmentInfo.calloc(1,s);
            c.get(0).sType$Default().imageView(colour).imageLayout(placed)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            var d=VkRenderingAttachmentInfo.calloc(s).sType$Default().imageView(deep).imageLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD).storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            vkCmdBeginRendering(cmd,again.pColorAttachments(c).pDepthAttachment(d));
            vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,pipeline);
        }
        if (m!=0) vkCmdDrawIndexedIndirect(cmd,list.id,n*20L,m,20);
    }

    /** Water is only drawn where a pixel of its box shows. */
    private void lakes() {
        var view=TerrainView.MAIN;
        int n=Math.min(water.n,room),m=Math.min(folded.n,room-n),at=room*5;
        if (lakes==0 || n<water.n || m<folded.n) return;
        drained=true;
        written[1][which]=-1;
        put(water.list,n*5,at);
        put(folded.list,m*5,at+n*5);
        for (int i=0;i<lakes*3 && boxes<BOXES;i+=3) {
            int slot=lake[i],first=at+lake[i+1]*5+1,second=lake[i+2]<0?0:at+(n+lake[i+2])*5+1;
            var b=view.parts[slot*2+1].box;
            if (close(view,slot,b)) continue;
            list.mapped.putInt(first*4,0);
            if (second!=0) list.mapped.putInt(second*4,0);
            box(view,b,view.atX[slot],view.atY[slot],view.atZ[slot],first,1,second,-1);
        }
    }
    /** This submission's commands for water wait for the tests. */
    private boolean drained;
    private long late,tests,cuts,cutDraws;

    private int[] part=new int[0];

    /** With BTA's shader, or another one in its place, which has one matrix per region. */
    private int plain(Pass pass,Vector3d camera) {
        int calls=0;
        if (part.length<pass.list.length) part=new int[pass.list.length];
        for (int k=0;k<REGIONS;k++) {
            int n=0;
            for (int i=0;i<pass.n*5;i+=5) if ((pass.list[i+4]>>>26&REGIONS-1)==k) {
                System.arraycopy(pass.list,i,part,n,5);
                n+=5;
            }
            if (n==0) continue;
            GLRenderer.pushFrame();
            GLRenderer.modelM4f().translate((float)((k%wide+lowX<<9)-camera.x),(float)-camera.y,(float)((k/wide+lowZ<<9)-camera.z));
            GLRenderer.globalSetUniforms(Shaders.TERRAIN);
            Commands.pipe.terrain(buffer.id,part,n/5);
            commands+=n/5;
            GLRenderer.popFrame();
            calls++;
        }
        quads+=pass.quads;
        return calls;
    }

    /** Find and draw what the camera sees. Returns the number of draw calls. */
    public static int solid(World world,Vector3d camera) {
        var t=Commands.ground;
        var view=TerrainView.MAIN;
        view.settle();
        t.frames++;
        t.lowX=view.firstX()>>5;
        t.lowZ=view.firstZ()>>5;
        t.wide=(view.firstX()+view.width()-1>>5)-t.lowX+1;
        GLRenderer.viewM4f().mul(GLRenderer.modelM4f(),t.base);
        t.projection.set(GLRenderer.projectionM4f());
        t.x=camera.x;
        t.y=camera.y;
        t.z=camera.z;
        t.originX=(int)Math.floor(camera.x);
        t.originY=(int)Math.floor(camera.y);
        t.originZ=(int)Math.floor(camera.z);
        t.sealed=TerrainView.buried(world,camera.x,camera.y,camera.z);
        t.layered=net.minecraft.client.option.GameSettings.TRANSPARENCY_DEPTH_CHECK.value;
        t.culls=Commands.cull && Commands.front==2305 && Commands.face==1029;
        int calls=1;
        GLRenderer.globalSetUniforms(Shaders.TERRAIN);
        if (Commands.pipe.ground(0,camera)) view.busy(t.wait);
        else {
            t.search(false);
            calls=t.plain(t.solid,camera)+t.plain(t.cut,camera);
        }
        if (Backend.AUDIT && t.frames%16==0) t.verify(view,camera);
        return calls;
    }
    private final Runnable wait=()->Commands.pipe.stream.drain();

    static final int SOLID=0,WATER=1,FOLDED=2;

    public static int water(Vector3d camera) {
        GLRenderer.globalSetUniforms(Shaders.TERRAIN);
        boolean depth=Commands.mask==0 && Commands.test && Commands.writeDepth && Commands.compare==515
                && !(Device.PROFILE && FrameStats.without("layers"));
        if (Commands.pipe.ground(depth?FOLDED:WATER,camera)) return 1;
        TerrainView.MAIN.settle();
        return Commands.ground.plain(Commands.ground.water,camera);
    }

    long buffer() { return buffer.id; }
    void region(ByteBuffer out,int at,Vector3d camera) {
        for (int k=0;k<REGIONS;k++) out.putFloat(at+16*k,(k%wide+lowX<<9)-originX).putFloat(at+16*k+4,-originY)
                .putFloat(at+16*k+8,(k/wide+lowZ<<9)-originZ);
    }

    private Pass all;
    private ByteBuffer[] depth;
    private long verified,wrong;

    /** Drawing every stored section on top must not reveal anything. */
    private void verify(TerrainView view,Vector3d camera) {
        view.settle();
        var z=Commands.target(Commands.write).z;
        int size=z.w*z.h*4;
        if (depth==null || depth[0].capacity()!=size) depth=new ByteBuffer[]{ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder()),
                ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())};
        if (all==null) all=new Pass();
        all.clear();
        for (int slot=0;slot<view.atX.length;slot++) {
            var packet=view.parts[slot*2];
            if (packet!=null) all.add(0,packet.quads,instance(view,slot,0,packet),1);
        }
        z.read(0,0,0,z.w,z.h,depth[0].clear());
        if (!Commands.pipe.packets(all.list,all.n,camera)) plain(all,camera);
        z.read(0,0,0,z.w,z.h,depth[1].clear());
        verified++;
        int bad=0,at=-1;
        for (int i=0;i<size;i+=4) if (depth[0].getInt(i)!=depth[1].getInt(i)) { bad++; at=i/4; }
        if (bad==0) return;
        if (wrong++<20) System.out.println("TERRAIN_HOLE pixels="+bad+" of="+size/4+" at="+at%z.w+","+at/z.w
                +" depth="+depth[0].getFloat(at*4)+">"+depth[1].getFloat(at*4)+" eye="+view.eyeX+","+view.eyeY+","+view.eyeZ+" sections="+view.count);
    }

    /** Visible and stored sections, for the debug screen. */
    public static int shown(int pass) { return (pass==0?Commands.ground.solid:Commands.ground.water).sections; }

    String stats() {
        return "TERRAIN uploads="+uploads+" bytes="+bytes+" used="+space.used()+" top="+space.top()+" size="+buffer.length
                +" mapped="+(buffer.mapped!=null)+" grown="+grown+" frames="+frames+" rebuilds="+rebuilds
                +" commands="+(frames==0?0:commands/frames)+" quads="+(frames==0?0:quads/frames)+" maybe_hidden="+(frames==0?0:late/frames)+" cut_quads="+(frames==0?0:cuts/frames)+" cut_draws="+(frames==0?0:cutDraws/frames)+" boxes="+(frames==0?0:tests/frames)+(Backend.AUDIT?" verified="+verified+" wrong="+wrong:"")+TerrainView.MAIN.stats();
    }
}
