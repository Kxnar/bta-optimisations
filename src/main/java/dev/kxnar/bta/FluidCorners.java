package dev.kxnar.bta;

import net.minecraft.core.block.*;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.*;

/** Only the current fluid block in the section rebuild owns these samples. */
public final class FluidCorners {
    public interface Source {
        FluidCorners btaopt$corners(boolean create);
    }

    private static final boolean AUDIT=Boolean.getBoolean("btaopt.audit");
    private static int checked,lightChecks;
    private BlockLogicFluid logic;
    private final float[] height=new float[4];
    private final byte[] light=new byte[9];
    private int x,y,z,ready,lit;
    private boolean sampling;

    public void start(BlockLogicFluid fluid,TilePosc cell) {
        logic=fluid;
        x=cell.x();
        y=cell.y();
        z=cell.z();
        ready=lit=0;
        sampling=true;
    }

    public void finish() { sampling=false; }
    public void clear() { sampling=false; logic=null; }

    private int index(TilePosc pos) {
        int dx=pos.x()-x, dz=pos.z()-z;
        return pos.y()==y && ((dx|dz)&~1)==0 ? dx | dz<<1 : -1;
    }

    public void record(BlockLogicFluid fluid,TilePosc pos,float value) {
        if (fluid!=logic || !sampling) return;
        int i=index(pos);
        if (i>=0) {
            height[i]=value;
            ready|=1<<i;
        }
    }

    public float height(BlockLogicFluid fluid,WorldSource source,TilePosc pos) {
        int i=index(pos);
        if (fluid!=logic || ready!=15 || sampling || i<0) return fluid.getFluidHeight(source,pos);
        if (AUDIT) {
            if (Float.floatToRawIntBits(height[i])!=Float.floatToRawIntBits(fluid.getFluidHeight(source,pos)))
                throw new AssertionError("fluid corner");
            if (++checked==256) System.out.println("AUDIT fluid corners=256");
        }
        return height[i];
    }

    public byte light(Block<?> block,WorldSource source,TilePosc pos) {
        int dx=pos.x()-x+1,dz=pos.z()-z+1;
        if (logic==null || block.getLogic()!=logic || pos.y()!=y+1 || dx<0 || dx>2 || dz<0 || dz>2)
            return block.getLightIndex(source,pos);
        int i=dz*3+dx;
        if ((lit&1<<i)==0) {
            light[i]=block.getLightIndex(source,pos);
            lit|=1<<i;
        } else if (AUDIT) {
            if (light[i]!=block.getLightIndex(source,pos)) throw new AssertionError("fluid light");
            if (++lightChecks==256) System.out.println("AUDIT fluid lights=256");
        }
        return light[i];
    }
}
