package dev.kxnar.bta.site;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.block.Block;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.block.material.Material;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.util.helper.NeighborUpdates;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.generate.chunk.ChunkGenerator;
import net.minecraft.core.world.pos.*;
import net.minecraft.core.world.save.LevelStorage;

/**
 * The world that BTA's own generators see while they run on a worker. It is a
 * real World with its own noise, biome provider, random stream and tick list,
 * looking at the nine columns the worker currently holds. Seed, settings and
 * save location are those of the parent. Nothing in here can reach the parent's
 * loaded chunks, entities, listeners or light queue.
 */
public final class SiteWorld extends World {
    final World parent;
    final Pipeline pipeline;
    final SiteProvider site;
    final ChunkGenerator generator;
    private final SiteHooks hooks=(SiteHooks)(Object)this;

    private SiteWorld(Pipeline pipeline,World parent) {
        super(parent.dimension,parent.getLevelStorage(),null,parent.getLevelData(),pipeline.dimensionData());
        this.parent=parent;
        this.pipeline=pipeline;
        site=(SiteProvider)getChunkProvider();
        site.bind(this);
        generator=getWorldType().createChunkGenerator(this);
    }

    /** World construction touches BTA registries that were only ever used from one thread. */
    static SiteWorld open(Pipeline pipeline) {
        synchronized (SiteWorld.class) { return new SiteWorld(pipeline,pipeline.world); }
    }

    /** The same steps as ChunkProviderThreaded.loadChunk for a column that was never saved. */
    Chunk generate(int x,int z) {
        site.leave();
        Chunk chunk;
        try { chunk=generator.generate(x,z); }
        finally { shaping=null; }
        chunk.fixMissingBlocks();
        return chunk;
    }

    /** ChunkProviderThreaded.decorate on the held 3x3. */
    void decorate(Chunk chunk) {
        hooks.btaopt$immediate().clear();
        chunk.isTerrainPopulated=true;
        try {
            generator.decorate(chunk);
        } finally { scheduledUpdatesAreImmediate=false; }
        chunk.setChunkModified();
        var weather=parent.getCurrentWeather();
        if (weather!=null) {
            var sky=parent.getWeatherManager();
            getWeatherManager().overrideWeather(weather,sky.getNextWeather(),sky.getWeatherDuration(),
                    sky.getWeatherIntensity(),sky.getWeatherPower());
            weather.doChunkLoadEffect(this,chunk);
        }
    }

    /**
     * BTA forgets an update whose surroundings are not loaded. Out here that means
     * not generated yet, for example under the far side of a lava lake, so the
     * update waits until the columns around it are live.
     */
    @Override public void scheduleBlockUpdate(TilePosc pos,Block<?> block,long delay) {
        if (areBlocksLoaded(pos,8)) {
            super.scheduleBlockUpdate(pos,block,delay);
            return;
        }
        var entry=new net.minecraft.core.NextTickListEntry(pos,block);
        if (hooks.btaopt$tickSet().add(entry)) hooks.btaopt$ticks().add(entry.setDelay(scheduledUpdatesAreImmediate?0:delay));
    }

    /** Hand over ticks that BTA scheduled instead of running on the spot. */
    List<net.minecraft.core.NextTickListEntry> drainTicks() {
        tileEntityList.clear();
        entities.clear();
        hooks.btaopt$immediate().clear();
        var ticks=hooks.btaopt$ticks();
        if (ticks.isEmpty()) return List.of();
        var result=new ArrayList<>(ticks);
        ticks.clear();
        hooks.btaopt$tickSet().clear();
        return result;
    }

    @Override protected ChunkProvider createChunkProvider(LevelStorage storage) { return new SiteProvider(); }
    @Override public void setLightningFlicker(int value) { lightningFlicker=value; }
    @Override public int renderDistance() { return parent.renderDistance(); }

    // The whole column is lit once, after every neighbour has been decorated.
    @Override public void scheduleLightingUpdate(LightLayer layer,TilePos pos) {}
    @Override public void scheduleLightingUpdate(LightLayer layer,TilePos min,TilePos max) {}
    @Override public boolean updatingLighting() { return false; }

    @Override public boolean entityJoinedWorld(Entity entity) {
        Chunk chunk=site.held(net.minecraft.core.util.helper.MathHelper.floor(entity.x/16.0),
                net.minecraft.core.util.helper.MathHelper.floor(entity.z/16.0));
        return chunk!=null && chunk.addEntity(entity);
    }

    // BTA shares one static set between all worlds here.
    @Override public void notifyBlocksOfNeighborChanges(TilePosc[] positions,Block<?> block) {
        if (noNeighborUpdate) return;
        var done=new it.unimi.dsi.fastutil.objects.ObjectOpenHashSet<TilePosc>();
        for (TilePosc pos:positions) NeighborUpdates.diamondD1(done,this,pos,block);
    }
    @Override public <T extends TilePosc> void notifyBlocksOfNeighborChanges(Iterable<T> positions,Block<?> block) {
        if (noNeighborUpdate) return;
        var done=new it.unimi.dsi.fastutil.objects.ObjectOpenHashSet<TilePosc>();
        for (TilePosc pos:positions) NeighborUpdates.diamondD1(done,this,pos,block);
    }

    // Straight array access for the calls that dominate feature placement.
    private static boolean outside(TilePosc p) {
        return (p.y()&~255)!=0 || p.x()<-32000000 || p.z()<-32000000 || p.x()>32000000 || p.z()>32000000;
    }

    private int id(TilePosc p) {
        if (outside(p)) return 0;
        int x=p.x(),y=p.y(),z=p.z();
        short[] blocks=site.column(x>>4,z>>4).getSection(y>>4).blocks;
        return blocks==null?0:blocks[(y&15)<<8|(z&15)<<4|x&15]&0x3fff;
    }

    @Override public Block<?> getBlockType(TilePosc p) { return Blocks.getBlock(id(p)); }
    @Override public Material getBlockMaterial(TilePosc p) { return getBlockType(p).getMaterial(); }
    @Override public int getHeightValue(int x,int z) {
        Chunk chunk=site.held(x>>4,z>>4);
        return chunk==null?0:chunk.heightMap[(z&15)<<4|x&15];
    }
    @Override public boolean isBlockLoaded(TilePosc p) { return !outside(p) && site.held(p.x()>>4,p.z()>>4)!=null; }
    @Override public boolean areBlocksLoaded(TilePosc a,TilePosc b) {
        return site.held(Math.min(a.x(),b.x())>>4,Math.min(a.z(),b.z())>>4)!=null
                && site.held(Math.max(a.x(),b.x())>>4,Math.max(a.z(),b.z())>>4)!=null;
    }
    @Override public Chunk getChunk(TilePosc p) { return site.column(p.x()>>4,p.z()>>4); }

    /** The biome planes of this column are complete from here on. */
    public void shape(Chunk chunk) { shaping=chunk; }
    private Chunk shaping;

    public void carve(net.minecraft.core.world.generate.LargeFeature feature,int x,int z,
                      net.minecraft.core.world.generate.chunk.ChunkGeneratorResult result) {
        Caves.generate(feature,this,x,z,result);
    }

    @Override public net.minecraft.core.world.biome.Biome getBlockBiome(TilePosc p) {
        Chunk chunk=shaping;
        if (chunk!=null && chunk.pos.x==p.x()>>4 && chunk.pos.z==p.z()>>4 && (p.y()&~255)==0) {
            int id=chunk.getSection(p.y()>>4).biome[(p.y()&8)<<5|(p.z()&15)<<4|p.x()&15];
            var biome=id<0?null:net.minecraft.core.data.registry.Registries.BIOMES.getItemByNumericId(id);
            if (biome!=null) return biome;
        }
        return super.getBlockBiome(p);
    }

    /** WorldFeatureOre.place. The random draws and the order of writes are BTA's. */
    public void vein(Random random,TilePosc at,int ore,int length,it.unimi.dsi.fastutil.ints.Int2IntArrayMap variants) {
        float angle=random.nextFloat()*(float)Math.PI;
        int x=at.x(),y=at.y(),z=at.z();
        double ax=(float)(x+8)+MathHelper.sin(angle)*(float)length/8.0f,bx=(float)(x+8)-MathHelper.sin(angle)*(float)length/8.0f;
        double az=(float)(z+8)+MathHelper.cos(angle)*(float)length/8.0f,bz=(float)(z+8)-MathHelper.cos(angle)*(float)length/8.0f;
        double ay=y+random.nextInt(3)+2,by=y-random.nextInt(3)+2;
        for (int l=0;l<=length;l++) {
            double cx=ax+(bx-ax)*(double)l/(double)length,cy=ay+(by-ay)*(double)l/(double)length,cz=az+(bz-az)*(double)l/(double)length;
            double spread=random.nextDouble()*(double)length/16.0;
            double size=(double)(MathHelper.sin((float)l*(float)Math.PI/(float)length)+1.0f)*spread+1.0,half=size/2.0;
            int x1=MathHelper.floor(cx+half),y1=MathHelper.floor(cy+half),z1=MathHelper.floor(cz+half);
            for (int i=MathHelper.floor(cx-half);i<=x1;i++) {
                double u=((double)i+0.5-cx)/half;
                if (u*u>=1.0) continue;
                for (int j=MathHelper.floor(cy-half);j<=y1;j++) {
                    double v=((double)j+0.5-cy)/half;
                    if (u*u+v*v>=1.0 || (j&~255)!=0) continue;
                    for (int k=MathHelper.floor(cz-half);k<=z1;k++) {
                        double w=((double)k+0.5-cz)/half;
                        if (u*u+v*v+w*w<1.0) replace(i,j,k,ore,variants);
                    }
                }
            }
        }
    }

    private static final int STONE=Blocks.STONE.id(),NETHER=Blocks.COBBLE_NETHERRACK.id(),BASALT=Blocks.BASALT.id(),
            LIMESTONE=Blocks.LIMESTONE.id(),GRANITE=Blocks.GRANITE.id();

    private void replace(int x,int y,int z,int ore,it.unimi.dsi.fastutil.ints.Int2IntArrayMap variants) {
        Chunk chunk=site.column(x>>4,z>>4);
        ChunkSection section=chunk.getSection(y>>4);
        if (section.blocks==null) return;
        int cell=(y&15)<<8|(z&15)<<4|x&15,id=section.blocks[cell]&0x3fff;
        if (id!=STONE && id!=NETHER && id!=BASALT && id!=LIMESTONE && id!=GRANITE
                && (variants==null || id==0 || !variants.containsKey(id))) return;
        if (variants!=null) {
            if (!variants.containsKey(id)) return;
            ore=variants.get(id);
        }
        if (!Traits.PLAIN[id] || !Traits.PLAIN[ore] || !site.exclusive(chunk)) {
            setBlockType(new TilePos(x,y,z),Blocks.blocksList[ore]);
            return;
        }
        section.blocks[cell]=(short)ore;
        if (section.data!=null) section.data.data[cell]=0;
        chunk.isModified=true;
        ((SiteChunk)(Object)chunk).btaopt$edited();
    }

    @Override public void updateTileEntityChunkAndSendToPlayer(TilePos pos,TileEntity entity) {
        Chunk chunk=site.held(pos.x>>4,pos.z>>4);
        if (chunk!=null) chunk.setChunkModified();
    }
}
