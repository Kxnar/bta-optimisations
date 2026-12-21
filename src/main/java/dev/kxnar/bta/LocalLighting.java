package dev.kxnar.bta;

import net.minecraft.core.block.Blocks;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.LightIndexHelper;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.lighting.LightingEngineLegacy;

/** Local lighting owner. Keep the same LIFO, merge window, recursion guards,
 * 64-box budget checkpoints, listener calls and asymmetric neighbor order. */
public final class LocalLighting extends LightingEngineLegacy {
    private final LightStack.Queue lightingToUpdate=new LightStack.Queue();
    private int scheduling,processing;
    private static final boolean AUDIT=Boolean.getBoolean("btaopt.audit");
    private static int reads,stencils,neighbors;
    private long boxes,cells,changed;

    public LocalLighting(World world) { super(world); }

    public String stats() {
        return "LOCAL_LIGHT boxes="+boxes+" cells="+cells+" writes="+changed+" peak="+lightingToUpdate.peak()+SharedLight.stats();
    }

    @Override public int pendingUpdates() { return lightingToUpdate.size(); }

    @Override public void scheduleLightingUpdate(LightLayer layer,int x,int y,int z,int x1,int y1,int z1) {
        if (layer==LightLayer.Sky && world.getWorldType().hasCeiling()) return;
        scheduling++;
        try {
            if (scheduling==50) return;
            int cx=(x+x1)/2,cz=(z+z1)/2;
            if (!world.isBlockLoaded(cx,0,cz) || world.getChunkFromBlockCoords(cx,cz).isChunkEmpty()) return;
            int size=lightingToUpdate.size(),limit=Math.max(0,size-12);
            for (int i=size-1;i>=limit;i--) {
                var b=lightingToUpdate.get(i);
                if (b.layer==layer && b.expandToContain(x,y,z,x1,y1,z1)) return;
            }
            lightingToUpdate.push(layer,x,y,z,x1,y1,z1);
            if (lightingToUpdate.size()>1_000_000) {
                System.getLogger("BTA Optimisations").log(System.Logger.Level.WARNING,"Lighting queue overflow");
                lightingToUpdate.subList(0,500_000).clear();
            }
        } finally { --scheduling; }
    }

    @Override public boolean updatingLighting() {
        if (processing>=50) return false;
        processing++;
        try {
            long start=System.nanoTime();
            int n=0;
            while (!lightingToUpdate.isEmpty()) {
                stepOne();
                if ((++n&63)==0 && System.nanoTime()-start>3_000_000L) return true;
            }
            return false;
        } finally { --processing; }
    }

    /** Exposed for the per-step diagnostic, which also inspects the pending boxes. */
    public void stepOne() {
        LightUpdate b=lightingToUpdate.remove(lightingToUpdate.size()-1);
        boxes++;
        int height=world.getHeightBlocks();
        int volume=(b.maxX-b.minX+1)*(b.maxY-b.minY+1)*(b.maxZ-b.minZ+1);
        if (volume>256*height || height>256 || b.layer==null || !(world.getChunkProvider() instanceof StreamProvider)) {
            b.performLightUpdate(this,world);
        } else {
            int first=Math.max(0,b.minY),last=Math.min(height-1,b.maxY);
            for (int x=b.minX;x<=b.maxX;x++) for (int z=b.minZ;z<=b.maxZ;z++) {
                if (!world.isBlockLoaded(x,0,z)) continue;
                Chunk c=world.getChunkFromBlockCoords(x,z);
                if (c.isChunkEmpty()) continue;
                boolean inside=(x&15)>0 && (x&15)<15 && (z&15)>0 && (z&15)<15
                        && c.getClass()==Chunk.class && c.isAtLocation(x>>4,z>>4);
                for (int y=first;y<=last;y++) {
                    boolean local=inside && y>0 && y+1<height;
                    int update=relax(c,b.layer,x,y,z,local);
                    if (update<0) continue;
                    changed++;
                    world.setLightValue(b.layer,x,y,z,update);
                    int value=Math.max(0,update-1);
                    propagate(b.layer,x-1,y,z,value);
                    propagate(b.layer,x,y-1,z,value);
                    propagate(b.layer,x,y,z-1,value);
                    if (x+1>=b.maxX) propagate(b.layer,x+1,y,z,value);
                    if (y+1>=last) propagate(b.layer,x,y+1,z,value);
                    if (z+1>=b.maxZ) propagate(b.layer,x,y,z+1,value);
                    // A listener can change the provider cursor. Re-establish
                    // the positive match before reusing direct section reads.
                    if (inside && y<last) inside=world.isBlockLoaded(x,0,z) && world.getChunkFromBlockCoords(x,z)==c;
                }
            }
        }
        lightingToUpdate.recycle(b);
    }

    private int saved(Chunk c,LightLayer layer,int x,int y,int z) {
        byte[] bytes=c.getSection(y>>4).lightData;
        int at=(y&15)<<8 | (z&15)<<4 | (x&15);
        byte pair=bytes==null?0:bytes[at];
        int value=layer==LightLayer.Sky ? LightIndexHelper.skyLightFromIndex(pair) : LightIndexHelper.blockLightFromIndex(pair);
        if (AUDIT) {
            if (world.getSavedLightValue(layer,x,y,z)!=value) throw new AssertionError("packed light mismatch at "+x+","+y+","+z+" for "+c.pos);
            if (++reads==10000) System.out.println("AUDIT exact light reads=10000");
        }
        return value;
    }

    private int relax(Chunk c,LightLayer layer,int x,int y,int z,boolean local) {
        cells++;
        int present=local?saved(c,layer,x,y,z):world.getSavedLightValue(layer,x,y,z);
        int id=local?Blocks.getBlock(Cells.blockLocal(c,x&15,y,z&15)).id():world.getBlockId(x,y,z);
        int opacity=Math.max(1,Blocks.lightBlock[id]);
        boolean sky=layer==LightLayer.Sky;
        int emission=sky?((local?y>=c.heightMap[(x&15)|(z&15)<<4]:world.canExistingBlockSeeTheSky(x,y,z))?15:0)
                :Blocks.lightEmission[id];
        if (local && AUDIT && (id!=world.getBlockId(x,y,z) ||
                sky && (emission==15)!=world.canExistingBlockSeeTheSky(x,y,z)))
            throw new AssertionError("light source mismatch "+x+","+y+","+z+" from "+c.pos+" block="+id+" live="+world.getBlockId(x,y,z)+" sky="+sky+" source="+emission+" visible="+world.canExistingBlockSeeTheSky(x,y,z)+" current="+world.getChunkFromBlockCoords(x,z).pos);
        int value=emission;
        // With a full emitter, six reads in the same local column group
        // cannot affect the output or the provider cursor.
        if (local && opacity<15 && emission!=15) {
            int m=Math.max(saved(c,layer,x-1,y,z),saved(c,layer,x+1,y,z));
            m=Math.max(m,Math.max(saved(c,layer,x,y-1,z),saved(c,layer,x,y+1,z)));
            m=Math.max(m,Math.max(saved(c,layer,x,y,z-1),saved(c,layer,x,y,z+1)));
            value=Math.max(emission,m-opacity);
            if (AUDIT && ++stencils==10000) System.out.println("AUDIT interior lighting=10000");
        } else if (!local && (opacity<15 || emission!=0)) {
            int m=Math.max(world.getSavedLightValue(layer,x-1,y,z),world.getSavedLightValue(layer,x+1,y,z));
            m=Math.max(m,Math.max(world.getSavedLightValue(layer,x,y-1,z),world.getSavedLightValue(layer,x,y+1,z)));
            m=Math.max(m,Math.max(world.getSavedLightValue(layer,x,y,z-1),world.getSavedLightValue(layer,x,y,z+1)));
            value=Math.max(emission,m-opacity);
        }
        return present==value?-1:value;
    }

    private void propagate(LightLayer layer,int x,int y,int z,int expected) {
        if (layer==LightLayer.Sky && world.getWorldType().hasCeiling() || !world.isBlockLoaded(x,y,z)) return;
        if (layer==LightLayer.Sky) {
            if (world.canExistingBlockSeeTheSky(x,y,z)) expected=15;
        } else expected=Math.max(expected,Blocks.lightEmission[world.getBlockId(x,y,z)]);
        int value=world.getSavedLightValue(layer,x,y,z);
        if (AUDIT && y>=0 && y<256 && world.getChunkProvider() instanceof Neighbourhood area) {
            Chunk c=area.btaopt$hit(new net.minecraft.core.world.pos.ChunkPos(x>>4,z>>4),true);
            if (c!=null && c.getClass()==Chunk.class) {
                if (saved(c,layer,x,y,z)!=value) throw new AssertionError("neighbor mismatch");
                if (++neighbors==1000) System.out.println("AUDIT exact neighbour requests=1000");
            }
        }
        if (value!=expected) scheduleLightingUpdate(layer,x,y,z,x,y,z);
    }
}
