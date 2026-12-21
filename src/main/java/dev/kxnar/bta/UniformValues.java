package dev.kxnar.bta;

import java.util.Arrays;
import net.minecraft.client.render.shader.Shader;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL41;

/** One link of one built-in program. Shader deletion drops the entire table. */
public final class UniformValues {
    public interface Source {
        UniformValues btaopt$uniforms();
    }

    private static final boolean AUDIT=Boolean.getBoolean("btaopt.audit");
    private static long hits, checks, matrices;
    private final Thread owner=Thread.currentThread();
    private final int[] locations=new int[17];
    private final float[] values=new float[17*16], next=new float[16];
    private final float[] read=AUDIT ? new float[16] : null;
    private int valid;

    public UniformValues() {
        Arrays.fill(locations,-2);
    }

    public static UniformValues of(Shader shader) {
        UniformValues cache=((Source)shader).btaopt$uniforms();
        return cache!=null && cache.owner==Thread.currentThread() ? cache : null;
    }

    private static int slot(String name) {
        if (name=="model") return 14;
        if (name=="texture") return 15;
        if (name=="normalTransform") return 16;
        if (name=="uColor") return 8;
        if (name=="uLightMapStrength") return 0;
        if (name=="uAlphaTest") return 1;
        if (name=="uViewPortSize") return 7;
        if (name=="lightModelAmbient") return 9;
        if (name=="lightSourcePosition1") return 10;
        if (name=="lightSourcePosition2") return 11;
        if (name=="lightSourceDiffuse1") return 12;
        if (name=="lightSourceDiffuse2") return 13;
        if (name=="uCelestialAngle") return 2;
        if (name=="uCurrentTick") return 3;
        if (name=="uPartialTick") return 4;
        if (name=="frameTimeCounter") return 5;
        if (name=="uLineWidth") return 6;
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

    private static boolean same(float x,float y) {
        return Float.floatToRawIntBits(x)==Float.floatToRawIntBits(y);
    }

    boolean repeat(int i,float x,float y,float z,float w) {
        int offset=i<<4, mask=1<<i;
        if (!(Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z) && Float.isFinite(w))) {
            valid&=~mask;
            return false;
        }
        if ((valid&mask)!=0 && same(values[offset],x) && same(values[offset+1],y)
                && same(values[offset+2],z) && same(values[offset+3],w)) return true;
        values[offset]=x;
        values[offset+1]=y;
        values[offset+2]=z;
        values[offset+3]=w;
        valid|=mask;
        return false;
    }

    boolean repeat(int i,Matrix4fc matrix) {
        int offset=i<<4, mask=1<<i;
        if ((valid&mask)!=0 && (!same(matrix.m30(),values[offset+12])
                || !same(matrix.m31(),values[offset+13]) || !same(matrix.m32(),values[offset+14]))) {
            matrix.get(next);
            for (int j=0;j<16;j++) if (!Float.isFinite(next[j])) { valid&=~mask; return false; }
            System.arraycopy(next,0,values,offset,16);
            return false;
        }
        matrix.get(next);
        boolean equal=(valid&mask)!=0;
        for (int j=0;j<16;j++) {
            float v=next[j];
            if (!Float.isFinite(v)) {
                valid&=~mask;
                return false;
            }
            if (equal && !same(v,values[offset+j])) equal=false;
        }
        if (!equal) {
            System.arraycopy(next,0,values,offset,16);
            valid|=mask;
        }
        return equal;
    }

    private int location(Shader shader,String name,int i) {
        int loc=locations[i];
        if (loc==-2) locations[i]=loc=shader.getUniform(name);
        return loc;
    }

    public boolean unchanged(Shader shader,String name,float x,float y,float z,float w) {
        int i=slot(name);
        if (i<0 || i>=14) return false;
        if (location(shader,name,i)<0) return true;
        if (!repeat(i,x,y,z,w)) return false;
        if (AUDIT) verify(shader,i,i<7 ? 1 : i==7 ? 2 : 4);
        return true;
    }

    public boolean unchanged(Shader shader,String name,Matrix4fc matrix) {
        int i=slot(name);
        if (i<14) return false;
        if (location(shader,name,i)<0) return true;
        if (!repeat(i,matrix)) return false;
        if (AUDIT) verify(shader,i,16);
        return true;
    }

    private void verify(Shader shader,int i,int width) {
        if (++hits>512 && (hits&255)!=0) return;
        if (GL41.glGetInteger(GL41.GL_CURRENT_PROGRAM)!=shader.id()) throw new AssertionError("wrong program");
        GL41.glGetUniformfv(shader.id(),locations[i],read);
        for (int j=0;j<width;j++)
            if (!same(read[j],values[(i<<4)+j])) throw new AssertionError("stale uniform "+i+"/"+j);
        if (width==16) matrices++;
        if (++checks==512 || (checks&4095)==0)
            System.out.println("AUDIT uniforms hits="+hits+" checks="+checks+" matrices="+matrices);
    }
}
