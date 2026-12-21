package dev.kxnar.bta.mesh;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.nio.*;
import java.util.*;
import net.minecraft.client.render.renderer.FrontFace;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.terrain.VertexBuffer;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.BufferUtils;
import static org.lwjgl.opengl.GL45.*;

/** Render-thread owner. Logical entry offsets and BTA's visible HashSet order remain
 * authoritative. Arena offsets are private and independent of stock VBO growth. */
public final class ResidentTerrain {
    static final boolean NATIVE=System.getProperty("btaopt.vulkanReplay")!=null;
    static final int CAPACITY=64<<20;
    private static final int MAX_INDEXED_QUADS=16383;

    static final class Ranges {
        final TreeMap<Integer,Integer> free=new TreeMap<>();
        Ranges(int capacity) { free.put(0,capacity); }
        int allocate(int bytes) {
            for (var e:free.entrySet()) {
                int pos=e.getKey(),available=e.getValue();
                if (available<bytes) continue;
                free.remove(pos);
                if (available>bytes) free.put(pos+bytes,available-bytes);
                return pos;
            }
            return -1;
        }
        void release(int pos,int bytes) {
            var left=free.lowerEntry(pos);
            if (left!=null && left.getKey()+left.getValue()==pos) {
                pos=left.getKey();
                bytes+=free.remove(pos);
            }
            Integer right=free.remove(pos+bytes);
            free.put(pos,bytes+(right==null ? 0 : right));
        }
    }

    /** Per-program cached uniform state for the linked resident terrain shader. */
    public static final class UniformCache {
        private static final String[] NAMES={
            "uLightMapStrength","uAlphaTest","uCelestialAngle","uCurrentTick","uPartialTick",
            "frameTimeCounter","uLineWidth","uViewPortSize","uColor","lightModelAmbient",
            "lightSourcePosition1","lightSourcePosition2","lightSourceDiffuse1","lightSourceDiffuse2",
            "model","texture","normalTransform"
        };
        private final int program;
        private final int[] locs=new int[NAMES.length];
        private final float[] values=new float[NAMES.length*16];
        private final float[] next=new float[16];
        private final FloatBuffer matBuf=BufferUtils.createFloatBuffer(16);
        private final float[] auditBuf=Backend.AUDIT ? new float[16] : null;
        private int valid;
        private long auditCount;

        UniformCache(int program) {
            this.program=program;
            for (int i=0;i<NAMES.length;i++) locs[i]=glGetUniformLocation(program,NAMES[i]);
        }

        private static int slot(String name) {
            return switch (name) {
                case "uLightMapStrength" -> 0;
                case "uAlphaTest" -> 1;
                case "uCelestialAngle" -> 2;
                case "uCurrentTick" -> 3;
                case "uPartialTick" -> 4;
                case "frameTimeCounter" -> 5;
                case "uLineWidth" -> 6;
                case "uViewPortSize" -> 7;
                case "uColor" -> 8;
                case "lightModelAmbient" -> 9;
                case "lightSourcePosition1" -> 10;
                case "lightSourcePosition2" -> 11;
                case "lightSourceDiffuse1" -> 12;
                case "lightSourceDiffuse2" -> 13;
                case "model" -> 14;
                case "texture" -> 15;
                case "normalTransform" -> 16;
                default -> -1;
            };
        }

        private static boolean same(float a,float b) {
            return Float.floatToRawIntBits(a)==Float.floatToRawIntBits(b);
        }

        private void audit(int i,int width) {
            if (++auditCount>256 && (auditCount&255)!=0) return;
            if (glGetInteger(GL_CURRENT_PROGRAM)!=program) throw new AssertionError("terrain program");
            glGetUniformfv(program,locs[i],auditBuf);
            int base=i<<4;
            for (int j=0;j<width;j++)
                if (!same(auditBuf[j],values[base+j])) throw new AssertionError("terrain uniform "+i+"/"+j);
        }

        public boolean setFloat(String name,float x) {
            int i;
            if (name=="uLightMapStrength") i=0;
            else if (name=="uAlphaTest") i=1;
            else {
                i=slot(name);
                if (i<0 || i>=7) return false;
            }
            int loc=locs[i];
            if (loc<0) return true;
            if (boundProgram!=program) { valid&=~(1<<i); return false; }
            int base=i<<4,mask=1<<i;
            if (Float.isFinite(x) && (valid&mask)!=0 && same(values[base],x)) {
                if (Backend.AUDIT) audit(i,1);
                return true;
            }
            if (Float.isFinite(x)) { values[base]=x; valid|=mask; }
            else valid&=~mask;
            glUniform1f(loc,x);
            return true;
        }

        public boolean setVec2(String name,float x,float y) {
            if (name!="uViewPortSize" && !name.equals("uViewPortSize")) return false;
            int loc=locs[7];
            if (loc<0) return true;
            if (boundProgram!=program) { valid&=~(1<<7); return false; }
            int base=7<<4,mask=1<<7;
            if (Float.isFinite(x) && Float.isFinite(y) && (valid&mask)!=0
                    && same(values[base],x) && same(values[base+1],y)) {
                if (Backend.AUDIT) audit(7,2);
                return true;
            }
            if (Float.isFinite(x) && Float.isFinite(y)) {
                values[base]=x; values[base+1]=y; valid|=mask;
            } else valid&=~mask;
            glUniform2f(loc,x,y);
            return true;
        }

        public boolean setVec4(String name,float x,float y,float z,float w) {
            int i;
            if (name=="uColor") i=8;
            else if (name=="lightModelAmbient") i=9;
            else if (name=="lightSourcePosition1") i=10;
            else if (name=="lightSourcePosition2") i=11;
            else if (name=="lightSourceDiffuse1") i=12;
            else if (name=="lightSourceDiffuse2") i=13;
            else {
                i=slot(name);
                if (i<8 || i>=14) return false;
            }
            int loc=locs[i];
            if (loc<0) return true;
            if (boundProgram!=program) { valid&=~(1<<i); return false; }
            int base=i<<4,mask=1<<i;
            boolean finite=Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z) && Float.isFinite(w);
            if (finite && (valid&mask)!=0 && same(values[base],x) && same(values[base+1],y)
                    && same(values[base+2],z) && same(values[base+3],w)) {
                if (Backend.AUDIT) audit(i,4);
                return true;
            }
            if (finite) {
                values[base]=x; values[base+1]=y; values[base+2]=z; values[base+3]=w; valid|=mask;
            } else valid&=~mask;
            glUniform4f(loc,x,y,z,w);
            return true;
        }

        public boolean setMat4(String name,Matrix4fc matrix) {
            if (name=="texture") return locs[15]<0 || setMat4Slot(15,matrix);
            if (name=="model") return setMat4Slot(14,matrix);
            if (name=="normalTransform") return setMat4Slot(16,matrix);
            int i=slot(name);
            return i>=14 && setMat4Slot(i,matrix);
        }

        private boolean setMat4Slot(int i,Matrix4fc matrix) {
            int loc=locs[i];
            if (loc<0) return true;
            if (boundProgram!=program) { valid&=~(1<<i); return false; }
            int base=i<<4,mask=1<<i;
            if ((valid&mask)!=0 && (!same(matrix.m30(),values[base+12])
                    || !same(matrix.m31(),values[base+13]) || !same(matrix.m32(),values[base+14]))) {
                matrix.get(next);
                boolean finite=true;
                for (int j=0;j<16;j++) if (!Float.isFinite(next[j])) { finite=false; break; }
                if (finite) System.arraycopy(next,0,values,base,16);
                else valid&=~mask;
                glUniformMatrix4fv(loc,false,matrix.get(matBuf));
                return true;
            }
            matrix.get(next);
            boolean eq=(valid&mask)!=0;
            for (int j=0;j<16;j++) {
                float v=next[j];
                if (!Float.isFinite(v)) {
                    valid&=~mask;
                    glUniformMatrix4fv(loc,false,matrix.get(matBuf));
                    return true;
                }
                if (eq && !same(v,values[base+j])) eq=false;
            }
            if (eq) {
                if (Backend.AUDIT) audit(i,16);
                return true;
            }
            System.arraycopy(next,0,values,base,16);
            valid|=mask;
            matBuf.clear().put(next).flip();
            glUniformMatrix4fv(loc,false,matBuf);
            return true;
        }
    }

    private record Slice(Quads packet,int offset,int bytes,int quads,int minPacked,int extentDir,boolean solid) {}
    private final Ranges allocator=new Ranges(CAPACITY);
    private final Long2ObjectOpenHashMap<Slice> slices=new Long2ObjectOpenHashMap<>();
    private final Set<Batch> lists=Collections.newSetFromMap(new IdentityHashMap<>());
    private final CornerTable corners=new CornerTable();
    private final Quads.Encoder encoder=new Quads.Encoder();
    private final int[] boundsScratch=new int[2];
    private final Matrix4f mvScratch=new Matrix4f(),mvpScratch=new Matrix4f();
    private final float[] mvpArr=new float[16],planesArr=new float[24];
    private final ByteBuffer buffer=BufferUtils.createByteBuffer(2097152);
    private final ByteBuffer check=Backend.AUDIT ? BufferUtils.createByteBuffer(2097152) : null;
    private final int program,compute,arena,emptyVao,quadEbo;
    private final UniformCache uniforms;
    private final DepthHierarchy hierarchy=Backend.HIZ ? new DepthHierarchy() : null;
    private final int direction,eyeCullLoc;
    private float lastUniformEyeX=Float.NaN,lastUniformEyeY,lastUniformEyeZ,lastUniformEyeW;
    private VertexBuffer owner;
    private int ownerVao;
    private Quads staged;
    private ByteBuffer target;
    private long packed,other,bytes,original,merged,draws,builds,commands,restored;
    private long spilled,mirrored,live,peak,backup,peakBackup;
    private static ResidentTerrain active;
    private static int boundProgram;
    private static int uploadPass=-1;

    private ResidentTerrain(int program,int compute,int arena,int emptyVao,int quadEbo) {
        this.program=program;
        this.direction=glGetUniformLocation(program,"discardBackfaces");
        this.eyeCullLoc=glGetUniformLocation(program,"uEyeCull");
        this.compute=compute;
        this.arena=arena;
        this.emptyVao=emptyVao;
        this.quadEbo=quadEbo;
        this.uniforms=new UniformCache(program);
        allocator.allocate(16);
    }

    public static boolean running() { return active!=null; }
    public static void programBound(int id) { boundProgram=id; }
    public static void setUploadPass(int pass) { uploadPass=pass; }
    public static UniformCache uniforms() { return active==null ? null : active.uniforms; }

    public static void link(int program) {
        int compute=DrawShaders.program(new int[]{GL_COMPUTE_SHADER},DrawShaders.COMMANDS);
        if (compute==0) return;
        int id=storage(CAPACITY);
        if (id==0) { glDeleteProgram(compute); return; }
        int quadEbo=createQuadEbo();
        int emptyVao=quadEbo==0 ? 0 : glCreateVertexArrays();
        if (emptyVao==0) {
            if (quadEbo!=0) glDeleteBuffers(quadEbo);
            glDeleteBuffers(id);
            glDeleteProgram(compute);
            return;
        }
        glVertexArrayElementBuffer(emptyVao,quadEbo);
        active=new ResidentTerrain(program,compute,id,emptyVao,quadEbo);
        if (Backend.INTEROP) {
            LiveTerrain.link(program);
            if (!LiveTerrain.active()) {
                release(false);
                System.out.println("RESIDENT unsupported, stock terrain");
                return;
            }
        }
        System.out.println("RESIDENT backend="+Backend.REQUEST+" driver="+glGetString(GL_RENDERER));
    }

    private static int createQuadEbo() {
        int ebo=glCreateBuffers();
        if (ebo==0) return 0;
        int bytes=MAX_INDEXED_QUADS*6*2;
        ByteBuffer idx=BufferUtils.createByteBuffer(bytes);
        ShortBuffer s=idx.asShortBuffer();
        for (int q=0;q<MAX_INDEXED_QUADS;q++) {
            short b=(short)(q*4);
            s.put(b).put((short)(b+1)).put((short)(b+2)).put(b).put((short)(b+2)).put((short)(b+3));
        }
        glNamedBufferStorage(ebo,idx,0);
        if (glGetNamedBufferParameteri(ebo,GL_BUFFER_SIZE)==bytes) return ebo;
        glDeleteBuffers(ebo);
        return 0;
    }

    static int storage(int capacity) {
        int id=glCreateBuffers();
        if (id==0) return 0;
        glNamedBufferStorage(id,capacity,GL_DYNAMIC_STORAGE_BIT);
        if (glGetNamedBufferParameteri(id,GL_BUFFER_SIZE)==capacity) return id;
        glDeleteBuffers(id);
        return 0;
    }

    static boolean stage(MeshLane lane,ByteBuffer target) {
        var a=active;
        if (a==null || lane.size()==0 || target.position()!=0 || lane.size()>target.capacity()) return false;
        a.staged=Quads.fromLane(lane,a.buffer);
        if (a.staged==null) return false;
        a.target=target;
        if (Backend.AUDIT) lane.write(target);
        else target.position(lane.size());
        return true;
    }

    public static void upload(VertexBuffer owner,int binding,long position,ByteBuffer data,boolean terrain) {
        var a=active;
        if (a==null || !terrain || binding!=GL_ARRAY_BUFFER) {
            glBufferSubData(binding,position,data);
            return;
        }
        Quads packet=a.target==data ? a.staged : null;
        a.target=null;
        a.staged=null;
        boolean encodedInBuffer=false;
        boolean solid=uploadPass==0;
        boolean wantBounds=!Backend.GREEDY && !Backend.HIZ && !NATIVE;
        a.boundsScratch[0]=a.boundsScratch[1]=0;
        if (packet==null) {
            packet=a.corners.factor(data,a.buffer,wantBounds ? a.boundsScratch : null);
            encodedInBuffer=packet!=null;
        }
        if (packet==null) packet=Quads.freeForm(data);
        if (a.owner==null) { a.owner=owner; a.ownerVao=owner.getVao(); }
        if (packet!=null && a.owner==owner) {
            if (Backend.AUDIT) {
                packet.restore(a.check);
                if (a.check.flip().mismatch(data)!=-1) throw new AssertionError("quad round trip");
            }
            int count;
            if (encodedInBuffer) {
                count=packet.count;
            } else if (packet.cubes) {
                if (Backend.GREEDY) {
                    count=a.encoder.encodeGreedyCubes(packet,a.buffer);
                } else {
                    count=a.encoder.encodeCompactCubes(packet,a.buffer,wantBounds ? a.boundsScratch : null);
                }
            } else {
                count=Quads.Encoder.encodeFreeForm(packet,a.buffer);
            }
            int size=a.buffer.position();
            int alloc=(size+15)&~15;
            if (alloc>size) {
                while (a.buffer.position()<alloc) a.buffer.put((byte)0);
                size=alloc;
            }
            int offset=a.allocator.allocate(size);
            if (offset>=0) {
                glNamedBufferSubData(a.arena,offset,a.buffer.flip());
                if (Backend.INTEROP) LiveTerrain.upload(a.arena,offset,size);
                if (Backend.AUDIT) {
                    glGetNamedBufferSubData(a.arena,offset,a.check.clear().limit(size));
                    if (a.check.mismatch(a.buffer)!=-1) throw new AssertionError("resident upload");
                }
                if (a.slices.put(position,new Slice(packet,offset,size,Backend.GREEDY ? count : packet.count,
                        a.boundsScratch[0],a.boundsScratch[1],solid))!=null)
                    throw new IllegalStateException("Duplicate terrain allocation");
                a.live+=size;
                a.peak=Math.max(a.peak,a.live);
                a.backup+=packet.source.length;
                a.peakBackup=Math.max(a.peakBackup,a.backup);
                if (packet.cubes) a.packed++; else a.other++;
                a.bytes+=size;
                a.original+=data.remaining();
                a.merged+=packet.count-count;
                if (!Backend.AUDIT) return;
                a.mirrored+=data.remaining();
                glBufferSubData(binding,position,data);
                return;
            } else if (packet.cubes && !Backend.AUDIT) {
                packet.restore(data);
                data.flip();
            }
        } else if (packet!=null && packet.cubes && !Backend.AUDIT) {
            packet.restore(data);
            data.flip();
        }
        a.spilled+=data.remaining();
        glBufferSubData(binding,position,data);
    }

    public static void remove(VertexBuffer owner,long position) {
        var a=active;
        if (a==null || a.owner!=owner) return;
        Slice slice=a.slices.remove(position);
        if (slice!=null) {
            a.allocator.release(slice.offset,slice.bytes);
            a.live-=slice.bytes;
            a.backup-=slice.packet.source.length;
            if (a.slices.isEmpty()) a.owner=null;
        }
    }

    public static final class Batch {
        private int source,indirect,capacity,count;
        private boolean valid,complete,indexed,allSolid,hasBounds;
        private final LiveTerrain.Cull cull=Backend.INTEROP ? new LiveTerrain.Cull() : null;
        private boolean deferred;
        private int lastCullFlags;
        private float lastEyeX,lastEyeY,lastEyeZ;
        private FrontFace lastFrontFace;
        private final float[] lastMvp=new float[16];
        private boolean hasLastMvp;
        private ByteBuffer upload;

        public void invalidate() { valid=false; }

        public void empty() {
            if (active!=null && active.lists.remove(this)) delete();
        }

        private void delete() {
            if (source!=0) glDeleteBuffers(source);
            if (indirect!=0) glDeleteBuffers(indirect);
            source=indirect=capacity=count=0;
            upload=null;
            valid=allSolid=hasBounds=hasLastMvp=false;
        }

        private boolean ensureCapacity(int n) {
            if (n<=capacity) return true;
            delete();
            capacity=Math.max(64,Integer.highestOneBit(n-1)<<1);
            source=storage(capacity*16);
            indirect=storage(capacity*20);
            if (source==0 || indirect==0) { delete(); return false; }
            upload=BufferUtils.createByteBuffer(capacity*16);
            return true;
        }

        private void candidates(ResidentTerrain a,IntBuffer first,IntBuffer sizes,int n) {
            complete=true;
            indexed=!NATIVE && !Backend.HIZ && !glIsEnabled(GL_PRIMITIVE_RESTART) && !glIsEnabled(GL_PRIMITIVE_RESTART_FIXED_INDEX);
            allSolid=true;
            hasBounds=false;
            upload.clear();
            int fPos=first.position(),sPos=sizes.position();
            for (int i=0;i<n;i++) {
                int start=first.get(fPos+i),sz=sizes.get(sPos+i);
                Slice s=a.slices.get(28L*start);
                if (s==null) {
                    complete=false;
                    indexed=false;
                    allSolid=false;
                    upload.putInt(start).putInt(sz).putLong(0L);
                } else {
                    if (s.quads>MAX_INDEXED_QUADS) indexed=false;
                    if (!s.solid) allSolid=false;
                    if ((s.extentDir&(1<<22))!=0) hasBounds=true;
                    int type=s.packet.cubes ? 0 : s.packet.table ? 0x40000000 : Integer.MIN_VALUE;
                    int addr=((s.offset>>>4)+1)|type;
                    upload.putInt(s.minPacked).putInt(s.quads*6).putInt(addr)
                            .putInt(Backend.HIZ ? s.packet.bounds() : s.extentDir);
                }
            }
        }

        private static boolean setPlane(float[] dst,int idx,float a,float b,float c,float d) {
            float len=(float)Math.sqrt((double)a*a+(double)b*b+(double)c*c);
            if (!(len>1e-6f) || !Float.isFinite(len) || !Float.isFinite(d)) return false;
            float inv=1.0f/len;
            int o=idx*4;
            dst[o]=a*inv; dst[o+1]=b*inv; dst[o+2]=c*inv; dst[o+3]=d*inv;
            return true;
        }

        private void refreshView(ResidentTerrain a) {
            if (!indexed) {
                setEyeUniform(a,0f,0f,0f,0f);
                return;
            }
            Matrix4f proj=GLRenderer.projectionM4f();
            Matrix4f mv=a.mvScratch.set(GLRenderer.viewM4f()).mul(GLRenderer.modelM4f());
            Matrix4f mvp=a.mvpScratch.set(proj).mul(mv);
            mvp.get(a.mvpArr);
            FrontFace ff=GLRenderer.getFrontFace();
            if (hasLastMvp && ff==lastFrontFace && !Backend.AUDIT && mvpSame(a) && ((lastCullFlags&2)!=0)==canCullFaces()) {
                setEyeUniform(a,lastEyeX,lastEyeY,lastEyeZ,(lastCullFlags&2)!=0 ? 1.0f : 0.0f);
                return;
            }
            int flags=computeViewFrom(a,proj,mv,mvp,ff);
            float ex=(flags&2)!=0 ? a.mvScratch.m30() : 0f;
            float ey=(flags&2)!=0 ? a.mvScratch.m31() : 0f;
            float ez=(flags&2)!=0 ? a.mvScratch.m32() : 0f;
            lastEyeX=ex; lastEyeY=ey; lastEyeZ=ez; lastFrontFace=ff;
            setEyeUniform(a,ex,ey,ez,(flags&2)!=0 ? 1.0f : 0.0f);
            if (hasBounds && (flags!=lastCullFlags || (flags!=0 && !mvpSame(a)))) {
                dispatchCompute(a,count,ex,ey,ez,flags);
            } else {
                System.arraycopy(a.mvpArr,0,lastMvp,0,16);
                hasLastMvp=true;
                lastCullFlags=flags;
            }
        }

        private int computeView(ResidentTerrain a) {
            Matrix4f proj=GLRenderer.projectionM4f();
            Matrix4f mv=a.mvScratch.set(GLRenderer.viewM4f()).mul(GLRenderer.modelM4f());
            Matrix4f mvp=a.mvpScratch.set(proj).mul(mv);
            mvp.get(a.mvpArr);
            FrontFace ff=GLRenderer.getFrontFace();
            int flags=computeViewFrom(a,proj,mv,mvp,ff);
            lastEyeX=(flags&2)!=0 ? a.mvScratch.m30() : 0f;
            lastEyeY=(flags&2)!=0 ? a.mvScratch.m31() : 0f;
            lastEyeZ=(flags&2)!=0 ? a.mvScratch.m32() : 0f;
            lastFrontFace=ff;
            return flags;
        }

        // Returns bitmask: bit 0 = frustum planes valid, bit 1 = solid perspective backface eye valid.
        private static boolean canCullFaces() {
            return glIsEnabled(GL_CULL_FACE) && glGetInteger(GL_FRONT_FACE)==GL_CCW
                    && glGetInteger(GL_CULL_FACE_MODE)==GL_BACK && glGetInteger(GL_CLIP_ORIGIN)==GL_LOWER_LEFT;
        }

        private int computeViewFrom(ResidentTerrain a,Matrix4f proj,Matrix4f mv,Matrix4f mvp,FrontFace ff) {
            int flags=0;
            float m00=mvp.m00(),m10=mvp.m10(),m20=mvp.m20(),m30=mvp.m30();
            float m01=mvp.m01(),m11=mvp.m11(),m21=mvp.m21(),m31=mvp.m31();
            float m02=mvp.m02(),m12=mvp.m12(),m22=mvp.m22(),m32=mvp.m32();
            float m03=mvp.m03(),m13=mvp.m13(),m23=mvp.m23(),m33=mvp.m33();
            if (setPlane(a.planesArr,0,m03+m00,m13+m10,m23+m20,m33+m30)
                    && setPlane(a.planesArr,1,m03-m00,m13-m10,m23-m20,m33-m30)
                    && setPlane(a.planesArr,2,m03+m01,m13+m11,m23+m21,m33+m31)
                    && setPlane(a.planesArr,3,m03-m01,m13-m11,m23-m21,m33-m31)
                    && setPlane(a.planesArr,4,m03+m02,m13+m12,m23+m22,m33+m32)
                    && setPlane(a.planesArr,5,m03-m02,m13-m12,m23-m22,m33-m32)) {
                flags|=1;
            }
            if (allSolid && a.direction<0 && ff==FrontFace.CCW
                    && proj.m33()==0.0f && proj.m23()==-1.0f && proj.m00()>0.0f && proj.m11()>0.0f
                    && proj.m32()<0.0f && proj.m01()==0.0f && proj.m02()==0.0f
                    && proj.m10()==0.0f && proj.m12()==0.0f
                    && mv.m03()==0.0f && mv.m13()==0.0f && mv.m23()==0.0f && mv.m33()==1.0f
                    && mv.determinant()>0.0f) {
                mv.invertAffine();
                float ex=mv.m30(),ey=mv.m31(),ez=mv.m32();
                if (Float.isFinite(ex) && Float.isFinite(ey) && Float.isFinite(ez)
                        && canCullFaces()) {
                    flags|=2;
                }
            }
            return flags;
        }

        private void setEyeUniform(ResidentTerrain a,float ex,float ey,float ez,float ew) {
            if (a.eyeCullLoc<0) return;
            if (Float.floatToRawIntBits(ex)==Float.floatToRawIntBits(a.lastUniformEyeX)
                    && Float.floatToRawIntBits(ey)==Float.floatToRawIntBits(a.lastUniformEyeY)
                    && Float.floatToRawIntBits(ez)==Float.floatToRawIntBits(a.lastUniformEyeZ)
                    && Float.floatToRawIntBits(ew)==Float.floatToRawIntBits(a.lastUniformEyeW)) return;
            glUniform4f(a.eyeCullLoc,ex,ey,ez,ew);
            a.lastUniformEyeX=ex; a.lastUniformEyeY=ey; a.lastUniformEyeZ=ez; a.lastUniformEyeW=ew;
        }

        private boolean mvpSame(ResidentTerrain a) {
            if (!hasLastMvp) return false;
            float[] cur=a.mvpArr;
            for (int i=0;i<16;i++)
                if (Float.floatToRawIntBits(cur[i])!=Float.floatToRawIntBits(lastMvp[i])) return false;
            return true;
        }

        private void dispatchCompute(ResidentTerrain a,int cmdCount,float ex,float ey,float ez,int cullFlags) {
            if (Backend.INTEROP) {
                cull.flags=cullFlags;
                cull.source=source;
                cull.x=ex; cull.y=ey; cull.z=ez;
                System.arraycopy(a.planesArr,0,cull.planes,0,24);
                deferred=complete && LiveTerrain.active() && !Backend.AUDIT;
            }
            if (!deferred) dispatchGL(a,cmdCount,ex,ey,ez,cullFlags,a.planesArr);
            System.arraycopy(a.mvpArr,0,lastMvp,0,16);
            hasLastMvp=true;
            lastCullFlags=cullFlags;
            a.builds++;
        }

        private void dispatchGL(ResidentTerrain a,int cmdCount,float ex,float ey,float ez,int cullFlags,float[] planes) {
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,5,source);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,6,indirect);
            glUseProgram(a.compute);
            glUniform1ui(0,cmdCount);
            glUniform1ui(1,indexed ? 1 : 0);
            glUniform3f(2,ex,ey,ez);
            glUniform1ui(3,cullFlags);
            if ((cullFlags&1)!=0) glUniform4fv(4,planes);
            glDispatchCompute((cmdCount+63)>>6,1,1);
            glMemoryBarrier(GL_COMMAND_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
            glUseProgram(a.program);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,5,0);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,6,0);
        }

        private void auditIndirect(ResidentTerrain a,int n,float ex,float ey,float ez,int cullFlags) {
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
            int stride=indexed ? 20 : 16;
            ByteBuffer result=a.check.clear().limit(n*stride);
            glGetNamedBufferSubData(indirect,0,result);
            for (int i=0;i<n;i++) {
                int src=i*16,dst=i*stride;
                if (indexed) {
                    int expectedCount=upload.getInt(src+4);
                    int r0=upload.getInt(src),r3=upload.getInt(src+12);
                    if (cullFlags!=0 && (r3&(1<<22))!=0) {
                        float bx0=r0&1023,by0=(r0>>>10)&511,bz0=(r0>>>19)&1023;
                        float bx1=bx0+(r3&31),by1=by0+((r3>>>5)&31),bz1=bz0+((r3>>>10)&31);
                        boolean out=false;
                        for (int p=0;p<6;p++) {
                            int o=p*4;
                            float px=a.planesArr[o],py=a.planesArr[o+1],pz=a.planesArr[o+2],pw=a.planesArr[o+3];
                            float vx=px>=0 ? bx1 : bx0,vy=py>=0 ? by1 : by0,vz=pz>=0 ? bz1 : bz0;
                            if (px*vx+py*vy+pz*vz+pw<-1.0f) { out=true; break; }
                        }
                        if (!out && (cullFlags&2)!=0) {
                            int mask=(r3>>>15)&127;
                            if ((mask&64)==0) {
                                boolean anyVis=((mask&1)!=0 && ex<=bx1+0.5f)
                                        || ((mask&2)!=0 && ex>=bx0-0.5f)
                                        || ((mask&4)!=0 && ey<=by1+0.5f)
                                        || ((mask&8)!=0 && ey>=by0-0.5f)
                                        || ((mask&16)!=0 && ez<=bz1+0.5f)
                                        || ((mask&32)!=0 && ez>=bz0-0.5f);
                                if (!anyVis) out=true;
                            }
                        }
                        if (out) expectedCount=0;
                    }
                    if (result.getInt(dst)!=expectedCount || result.getInt(dst+4)!=1
                            || result.getInt(dst+8)!=0 || result.getInt(dst+12)!=0
                            || result.getInt(dst+16)!=(upload.getInt(src+8)|0x20000000))
                        throw new AssertionError("indirect indexed command "+i);
                } else if (result.getInt(dst)!=upload.getInt(src+4) || result.getInt(dst+4)!=1
                        || result.getInt(dst+8)!=(upload.getInt(src+8)==0 ? upload.getInt(src) : 0)
                        || result.getInt(dst+12)!=upload.getInt(src+8))
                    throw new AssertionError("indirect command "+i);
            }
        }

        private boolean prepare(ResidentTerrain a,IntBuffer first,IntBuffer sizes) {
            int n=first.remaining();
            if (glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,5)!=0
                    || glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,6)!=0) return false;
            if (!ensureCapacity(n)) return false;
            a.lists.add(this);
            candidates(a,first,sizes,n);
            glNamedBufferSubData(source,0,upload.flip());
            a.commands+=upload.remaining();
            int flags=indexed ? computeView(a) : 0;
            float ex=(flags&2)!=0 ? a.mvScratch.m30() : 0f;
            float ey=(flags&2)!=0 ? a.mvScratch.m31() : 0f;
            float ez=(flags&2)!=0 ? a.mvScratch.m32() : 0f;
            dispatchCompute(a,n,ex,ey,ez,hasBounds ? flags : 0);
            if (Backend.AUDIT) auditIndirect(a,n,ex,ey,ez,hasBounds ? flags : 0);
            this.count=n;
            return valid=true;
        }

        public boolean fastDraw(VertexBuffer vbo) {
            if (!valid || !indexed || Backend.AUDIT || Backend.INTEROP) return false;
            var a=active;
            if (a==null || vbo!=a.owner || boundProgram!=a.program || a.direction>=0 || !auditDrawState(a,vbo)
                    || glIsEnabled(GL_PRIMITIVE_RESTART) || glIsEnabled(GL_PRIMITIVE_RESTART_FIXED_INDEX)) return false;
            refreshView(a);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,7,a.arena);
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,indirect);
            glBindVertexArray(a.emptyVao);
            glMultiDrawElementsIndirect(GL_TRIANGLES,GL_UNSIGNED_SHORT,0L,count,0);
            glBindVertexArray(a.ownerVao);
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,0);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,7,0);
            a.draws++;
            return true;
        }

        private static boolean auditDrawState(ResidentTerrain a,VertexBuffer vbo) {
            return glGetInteger(GL_CURRENT_PROGRAM)==a.program
                    && glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING)==0
                    && glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING)==0
                    && glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING,7)==0
                    && glGetInteger(GL_VERTEX_ARRAY_BINDING)==vbo.getVao();
        }

        public boolean draw(VertexBuffer vbo,int mode,IntBuffer first,IntBuffer sizes) {
            var a=active;
            if (a==null || vbo!=a.owner || a.slices.isEmpty()) return false;
            if (Backend.INTEROP && !LiveTerrain.active()) { unlink(); return false; }
            int n=first.remaining();
            if (indexed && (glIsEnabled(GL_PRIMITIVE_RESTART) || glIsEnabled(GL_PRIMITIVE_RESTART_FIXED_INDEX))) valid=false;
            if (mode!=GL_TRIANGLES || n!=sizes.remaining() || n==0
                    || boundProgram!=a.program
                    || !auditDrawState(a,vbo)
                    || (!valid && !prepare(a,first,sizes))) {
                unlink();
                return false;
            }
            refreshView(a);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,7,a.arena);
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,indirect);
            if (Backend.INTEROP && complete && LiveTerrain.draw(indirect,count,indexed,allSolid,cull)) {
                glBindBuffer(GL_DRAW_INDIRECT_BUFFER,0);
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER,7,0);
                a.draws++;
                return true;
            }
            if (Backend.INTEROP) {
                LiveTerrain.flush();
                if (deferred) {
                    dispatchGL(a,count,cull.x,cull.y,cull.z,cull.flags,cull.planes);
                    deferred=false;
                }
                glBindBufferBase(GL_SHADER_STORAGE_BUFFER,7,a.arena);
            }
            if (a.direction>=0) setDirection(a);
            if (indexed) {
                glBindVertexArray(a.emptyVao);
                glMultiDrawElementsIndirect(mode,GL_UNSIGNED_SHORT,0L,count,0);
                glBindVertexArray(a.ownerVao);
            } else {
                drawArrays(a,mode,n);
            }
            if (a.direction>=0) glUniform1i(a.direction,0);
            glBindBuffer(GL_DRAW_INDIRECT_BUFFER,0);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,7,0);
            a.draws++;
            return true;
        }

        private static void setDirection(ResidentTerrain a) {
            glUniform1i(a.direction,glIsEnabled(GL_CULL_FACE) && glGetInteger(GL_FRONT_FACE)==GL_CCW
                    && glGetInteger(GL_CULL_FACE_MODE)==GL_BACK && glGetInteger(GL_CLIP_ORIGIN)==GL_LOWER_LEFT ? 1 : 0);
        }

        private void drawArrays(ResidentTerrain a,int mode,int n) {
            if (NATIVE) VulkanReplay.begin(a.program,a.arena,indirect,n,complete);
            if (a.hierarchy!=null && a.hierarchy.usable(n))
                a.hierarchy.draw(n,source,a.program);
            else glMultiDrawArraysIndirect(mode,0L,n,0);
            if (NATIVE) VulkanReplay.compare();
        }
    }

    public static void unlink() { release(true); }
    public static void shutdown() { release(false); }
    private static void release(boolean restore) {
        var a=active;
        if (a==null) return;
        if (Backend.INTEROP) LiveTerrain.flush();
        active=null;
        if (Backend.INTEROP) LiveTerrain.close();
        // A shader pack may unlink without rebuilding any section. Recreate every
        // logical VBO range before returning control to a different shader.
        if (restore) for (var e:a.slices.long2ObjectEntrySet()) {
            e.getValue().packet.restore(a.buffer);
            glNamedBufferSubData(a.owner.getVbo(),e.getLongKey(),a.buffer.flip());
            a.restored+=a.buffer.remaining();
        }
        for (Batch list:a.lists) list.delete();
        if (a.hierarchy!=null) {
            System.out.println("HIZ passes="+a.hierarchy.passes+" audited_rejections="+a.hierarchy.rejected);
            a.hierarchy.close();
        }
        glDeleteVertexArrays(a.emptyVao);
        glDeleteBuffers(a.quadEbo);
        glDeleteBuffers(a.arena);
        glDeleteProgram(a.compute);
        System.out.println("RESIDENT draws="+a.draws+" dispatches="+a.builds+" cubes="+a.packed+" other="+a.other
                +" merged="+a.merged+" bytes="+a.bytes+"/"+a.original+" commands="+a.commands+" restored="+a.restored
                +MeshBatch.owner().stats()+" spill="+a.spilled+" mirror="+a.mirrored+" peak_gpu="+a.peak
                +" peak_backup="+a.peakBackup);
    }
}
