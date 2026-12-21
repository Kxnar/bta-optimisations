package dev.kxnar.bta.vk;

import java.nio.*;
import org.lwjgl.system.*;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK13.*;
import static org.lwjgl.vulkan.KHRPushDescriptor.*;
import static dev.kxnar.bta.vk.Device.*;

/**
 * Single-producer graphics stream. Capture resolved handles, offsets and raw
 * values. No callback, entity, buffer view or client object crosses to the
 * recording thread. Vertex data and uniforms already belong to a fenced slot.
 * State deltas are relative to earlier packets in the same command buffer.
 */
final class ScenePackets {
    static final boolean ENABLED=!Boolean.getBoolean("btaopt.disable.scenePackets")
            && !Boolean.getBoolean("btaopt.immediate");
    private static final int THRESHOLD=Math.max(1,Integer.getInteger("btaopt.recorderBatch",96));
    private static final int PIPE=1,VERTEX=2,SET=3,VIEW=4,RECT=5,BIAS=6,
            DRAW=7,INDEX=8,COUNT=9,MULTI=10,HEIGHT=11;
    private static final class Page {
        final long[] code=new long[8192];
        VkCommandBuffer cmd;
        long arena,layout;
        int cursor,draws,last=-1;
        void reset() { cursor=draws=0; last=-1; cmd=null; }
        void put(long v) { code[cursor++]=v; }
        void op(int op) { last=-1; put(op); }
    }
    private Page page=new Page(), spare=new Page();
    private final Object gate=new Object();
    private volatile Page flight;
    private Throwable failure;
    private Thread recorder;
    private boolean stop;
    private long offloaded,recorded,grouped,batches;
    private int next,limit;
    private long serial=-1;
    private final Encoder encoder=new Encoder();

    void init() {
        if (ENABLED && !Boolean.getBoolean("btaopt.disable.recorder")) {
            recorder=new Thread(null,this::run,"BTA Vulkan recorder",0,false);
            recorder.setDaemon(true);
            recorder.start();
        }
        gpu.cleanup.push(this::close);
    }
    private void run() {
        while (true) {
            Page p;
            synchronized (gate) {
                while (flight==null && !stop) {
                    try { gate.wait(); }
                    catch (InterruptedException ignored) { /* close always signals stop */ }
                }
                if (stop) return;
                p=flight;
            }
            try { encoder.encode(p); }
            catch (Throwable e) { failure=e; }
            finally {
                p.reset();
                synchronized (gate) {
                    spare=p;
                    flight=null;
                    gate.notifyAll();
                }
            }
        }
    }
    private void acquire() {
        if (flight!=null) {
            boolean interrupted=false;
            synchronized (gate) {
                while (flight!=null) try { gate.wait(); }
                catch (InterruptedException e) { interrupted=true; }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
        if (failure!=null) throw new IllegalStateException("Vulkan command recording failed",failure);
    }
    private void seal() {
        page.cmd=gpu.cmd;
        page.arena=gpu.slot.arena.id;
        page.layout=Commands.pipe.layout;
    }
    // Pass changes, transfers, readbacks, queries and queue submission all join
    // here. For a short tail the producer can reclaim recording ownership.
    void drain() {
        acquire();
        if (page.cursor==0) return;
        seal();
        encoder.encode(page);
        page.reset();
    }
    private void close() {
        if (recorder!=null) {
            synchronized (gate) { stop=true; gate.notifyAll(); }
            boolean interrupted=false;
            while (recorder.isAlive()) try { recorder.join(); }
            catch (InterruptedException e) { interrupted=true; }
            if (interrupted) Thread.currentThread().interrupt();
        }
        encoder.free();
    }
    String stats() {
        return "SCENE_PACKETS draws="+recorded+" merged="+grouped+" worker_draws="+offloaded+" pages="+batches;
    }
    private void finishDraw() {
        recorded++;
        int size=++page.draws;
        if (size<THRESHOLD && page.cursor<page.code.length-192) return;
        if (recorder==null) {
            if (page.cursor>=page.code.length-192) drain();
            return;
        }
        if (flight!=null && page.cursor<page.code.length-192) return;
        acquire();
        offloaded+=size;
        batches++;
        seal();
        synchronized (gate) {
            Page sent=page;
            page=spare;
            spare=null;
            flight=sent;
            gate.notifyAll();
        }
    }

    void pipeline(long handle) { page.op(PIPE);page.put(handle); }
    void index(long handle) { page.op(INDEX);page.put(handle); }
    void vertices(int first,int end,long[] buffers,int[] offsets) {
        page.op(VERTEX);page.put(first);page.put(end-first);
        for (int i=first;i<end;i++) { page.put(buffers[i]);page.put(offsets[i]); }
    }
    void descriptors(int mask,int[] offsets,int[] sizes,long[] views,long[] samplers,long storage) {
        page.op(SET);page.put(mask);
        for (int m=mask;m!=0;m&=m-1) {
            int i=Integer.numberOfTrailingZeros(m);
            if (i<4) { page.put(offsets[i]);page.put(sizes[i]); }
            else if (i==12) page.put(storage);
            else { page.put(views[i-4]);page.put(samplers[i-4]); }
        }
    }
    void viewport(int[] v,int height,boolean origin) {
        page.op(origin?HEIGHT:VIEW);page.put(height);
        for (int i=0;i<4;i++) page.put(v[i]);
    }
    void scissor(int x,int y,int w,int h) {
        page.op(RECT);page.put(x);page.put(y);page.put(w);page.put(h);
    }
    void bias(float units,float slope) {
        page.op(BIAS);page.put(Float.floatToRawIntBits(units));page.put(Float.floatToRawIntBits(slope));
    }
    void terrain(int at,int n,boolean indexed,boolean counted) {
        page.op(counted?COUNT:indexed?MULTI:DRAW);page.put(at);page.put(n);
        finishDraw();
    }

    // Contiguous commands share one indirect call only when no graphics
    // state changed. A draw-ID observing shader always gets a fresh run.
    void draw(int count,int instances,int start,boolean independent) {
        if (serial!=gpu.sent || next>=limit) {
            serial=gpu.sent;
            int bytes=Math.min(1024,(gpu.slot.arena.mapped.capacity()-gpu.slot.used-15)&-16);
            need(bytes>=16,"no space for scene commands");
            next=gpu.reserve(bytes,16);
            limit=next+bytes;
            gpu.upload-=bytes;
        }
        int pos=next; next+=16;
        gpu.upload+=16;
        gpu.slot.arena.mapped.putInt(pos,count).putInt(pos+4,instances).putInt(pos+8,start).putInt(pos+12,0);
        indirect(pos,independent);
    }
    void indirect(int pos,boolean independent) {
        int last=page.last;
        if (independent && last>=0 && page.code[last]+16*page.code[last+1]==pos) {
            page.code[last+1]++;
            grouped++;
        } else {
            page.op(DRAW);
            if (independent) page.last=page.cursor;
            page.put(pos);page.put(1);
        }
        finishDraw();
    }

    private static final class Encoder {
        private final LongBuffer ids=MemoryUtil.memAllocLong(8),offsets=MemoryUtil.memAllocLong(8);
        private final VkViewport.Buffer viewport=VkViewport.calloc(1);
        private final VkRect2D.Buffer clip=VkRect2D.calloc(1);
        private final VkWriteDescriptorSet.Buffer sets=VkWriteDescriptorSet.calloc(13);
        private final VkDescriptorBufferInfo.Buffer[] buffers=new VkDescriptorBufferInfo.Buffer[5];
        private final VkDescriptorImageInfo.Buffer[] images=new VkDescriptorImageInfo.Buffer[8];
        private final FloatBuffer origin=MemoryUtil.memAllocFloat(1);
        Encoder() {
            for (int i=0;i<5;i++) buffers[i]=VkDescriptorBufferInfo.calloc(1);
            for (int i=0;i<8;i++) images[i]=VkDescriptorImageInfo.calloc(1);
        }
        void free() {
            MemoryUtil.memFree(ids); MemoryUtil.memFree(offsets);MemoryUtil.memFree(origin);
            viewport.free();clip.free();sets.free();
            for (var b:buffers) b.free();
            for (var i:images) i.free();
        }
        void encode(Page page) {
            var cmd=page.cmd;
            long[] a=page.code;
            int i=0;
            while (i<page.cursor) {
                int op=(int)a[i++];
                switch (op) {
                    case PIPE -> vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,a[i++]);
                    case INDEX -> vkCmdBindIndexBuffer(cmd,a[i++],0,VK_INDEX_TYPE_UINT16);
                    case VERTEX -> {
                        int first=(int)a[i++],n=(int)a[i++];
                        ids.limit(n);offsets.limit(n);
                        for (int j=0;j<n;j++) { ids.put(j,a[i++]);offsets.put(j,a[i++]); }
                        vkCmdBindVertexBuffers(cmd,first,ids,offsets);
                    }
                    case SET -> {
                        sets.clear();
                        int n=0;
                        for (int mask=(int)a[i++];mask!=0;mask&=mask-1) {
                            int k=Integer.numberOfTrailingZeros(mask);
                            var w=sets.get(n++);
                            w.clear();w.sType$Default().dstBinding(k).descriptorCount(1);
                            if (k==12) {
                                buffers[4].get(0).set(a[i++],0,VK_WHOLE_SIZE);
                                w.descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(buffers[4]);
                            } else if (k<4) {
                                buffers[k].get(0).set(page.arena,a[i++],a[i++]);
                                w.descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).pBufferInfo(buffers[k]);
                            } else {
                                var image=images[k-4];
                                long view=a[i++];
                                image.get(0).set(a[i++],view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                                w.descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).pImageInfo(image);
                            }
                        }
                        vkCmdPushDescriptorSetKHR(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,page.layout,0,sets.limit(n));
                    }
                    case VIEW,HEIGHT -> {
                        int h=(int)a[i++],x=(int)a[i++],y=(int)a[i++],w=(int)a[i++],d=(int)a[i++];
                        viewport.get(0).set(x,h>0?h-y:y,w,h>0?-d:d,0,1);
                        vkCmdSetViewport(cmd,0,viewport);
                        if (op==HEIGHT)
                            vkCmdPushConstants(cmd,page.layout,VK_SHADER_STAGE_FRAGMENT_BIT,0,origin.put(0,h));
                    }
                    case RECT -> {
                        clip.get(0).offset().set((int)a[i++],(int)a[i++]);
                        clip.get(0).extent().set((int)a[i++],(int)a[i++]);
                        vkCmdSetScissor(cmd,0,clip);
                    }
                    case BIAS -> vkCmdSetDepthBias(cmd,Float.intBitsToFloat((int)a[i++]),0,Float.intBitsToFloat((int)a[i++]));
                    case DRAW,MULTI,COUNT -> {
                        int pos=(int)a[i++],n=(int)a[i++];
                        if (op==DRAW) vkCmdDrawIndirect(cmd,page.arena,pos,n,16);
                        else if (op==MULTI) vkCmdDrawIndexedIndirect(cmd,page.arena,pos,n,20);
                        else vkCmdDrawIndexedIndirectCount(cmd,page.arena,pos,page.arena,pos+n*20L,n,20);
                    }
                    default -> throw new AssertionError("invalid scene packet "+op);
                }
            }
        }
    }
}
