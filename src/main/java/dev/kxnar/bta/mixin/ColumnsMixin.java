package dev.kxnar.bta.mixin;

import dev.kxnar.bta.Columns;
import dev.kxnar.bta.ColumnStage;
import dev.kxnar.bta.Neighbourhood;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.lighting.LightingEngineLegacy;
import net.minecraft.core.world.pos.ChunkSectionTilePos;
import net.minecraft.core.world.pos.ChunkTilePosc;
import dev.kxnar.bta.BaseTerrain;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.chunk.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value=Chunk.class, remap=false)
abstract class ColumnsMixin implements BaseTerrain.Slot, ColumnStage.Slot {
    @Unique private ColumnStage opt$plan;
    public ColumnStage btaopt$plan() { return opt$plan; }
    public void btaopt$plan(ColumnStage plan) { opt$plan=plan; }

    @Inject(method="checkForLightGaps",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$preparedGaps(CallbackInfo ci) {
        var plan=opt$plan;
        if (plan==null) return;
        opt$plan=null;
        Chunk c=(Chunk)(Object)this;
        if (!plan.claim(c)) return;
        ci.cancel();
        for (int x=0;x<16;x++) {
            if (x==0 || x==15) {
                for (int z=0;z<16;z++) lightGaps(x,z);
                continue;
            }
            lightGaps(x,0);
            // Touch z=1 even when entirely flat, to restore the last
            // successful provider query after the previous edge.
            for (int mask=plan.rows(x)|2;mask!=0;mask&=mask-1)
                opt$gaps(c,x,Integer.numberOfTrailingZeros(mask));
            lightGaps(x,15);
        }
    }

    @Unique private BaseTerrain opt$job;
    public BaseTerrain btaopt$pending() { return opt$job; }
    public void btaopt$pending(BaseTerrain task) { opt$job = task; }

    @Shadow @Final protected ChunkSection[] sections;

    @Unique private static final boolean opt$auditGaps=Boolean.getBoolean("btaopt.audit");
    @Unique private static final ThreadLocal<ChunkSectionTilePos> opt$sectionPos=
            ThreadLocal.withInitial(ChunkSectionTilePos::new);

    // The four exact section accessors consume their cursor synchronously.
    // Only the world position can escape to a block's removal/placement code.
    @Redirect(method="setBlockIdData(Lnet/minecraft/core/world/pos/ChunkTilePosc;IIZ)Z",
            at=@At(value="NEW",target="(Lnet/minecraft/core/world/pos/ChunkTilePosc;)Lnet/minecraft/core/world/pos/ChunkSectionTilePos;"),
            require=4,allow=4)
    private ChunkSectionTilePos opt$writeCursor(ChunkTilePosc pos) {
        int section=pos.y()>>4;
        if (((Object)this).getClass()!=Chunk.class || section<0 || section>=sections.length
                || sections[section].getClass()!=ChunkSection.class) return new ChunkSectionTilePos(pos);
        return opt$sectionPos.get().set(pos);
    }

    @Shadow private void lightGaps(int x,int z) { throw new AssertionError(); }

    // All four height reads in an interior cross touch the same resident.
    // isBlockLoaded sets the provider's last key before getChunk, so this
    // operation must never trigger decoration. Boundaries retain the real walk.
    @Redirect(method={"checkForLightGaps","setBlockIdData(Lnet/minecraft/core/world/pos/ChunkTilePosc;IIZ)Z"},
            at=@At(value="INVOKE",target="Lnet/minecraft/core/world/chunk/Chunk;lightGaps(II)V"),
            require=2,allow=2)
    private void opt$gaps(Chunk c,int x,int z) {
        if (x<1 || x>14 || z<1 || z>14 || c.getClass()!=Chunk.class || c.world.getClass()!=WorldClient.class
                || c.pos.x < -2_000_000 || c.pos.x>=2_000_000 || c.pos.z < -2_000_000 || c.pos.z>=2_000_000
                || c.world.getLightingEngine().getClass()!=LightingEngineLegacy.class
                && !(c.world.getLightingEngine() instanceof dev.kxnar.bta.LocalLighting)
                || !(c.world.getChunkProvider() instanceof Neighbourhood provider) || provider.btaopt$hit(c.pos,true)!=c) {
            lightGaps(x,z);
            return;
        }
        int pos=x|(z<<4), y=c.heightMap[pos];
        int wx=(c.pos.x<<4)+x, wz=(c.pos.z<<4)+z;
        opt$gap(c,wx-1,wz,y,c.heightMap[pos-1]);
        opt$gap(c,wx+1,wz,y,c.heightMap[pos+1]);
        opt$gap(c,wx,wz-1,y,c.heightMap[pos-16]);
        opt$gap(c,wx,wz+1,y,c.heightMap[pos+16]);
    }

    @Unique private static void opt$gap(Chunk c,int x,int z,int y,int neighbour) {
        if (opt$auditGaps && neighbour!=c.world.getHeightValue(x,z)) throw new AssertionError("height drift");
        if (neighbour==y) return;
        c.world.getLightingEngine().scheduleLightingUpdate(LightLayer.Sky,x,Math.min(y,neighbour),z,x,Math.max(y,neighbour),z);
        c.isModified=true;
    }

    @Unique private boolean opt$ordinary() {
        if ((Object)this instanceof Chunk c && c.getClass() == Chunk.class) {
            for (ChunkSection section : sections) if (section.getClass() != ChunkSection.class) return false;
            return true;
        }
        return false;
    }

    @Inject(method="recalcHeightmapOnly", at=@At("HEAD"), cancellable=true, allow=1)
    private void opt$height(CallbackInfo ci) {
        if (!opt$ordinary()) return;
        Chunk c = (Chunk)(Object)this;
        c.averageBlockHeight = Columns.heights(sections, Blocks.lightBlock, c.heightMap);
        c.isModified = true;
        ci.cancel();
    }

    @Inject(method="recalcHeightmapAndLightmap", at=@At("HEAD"), cancellable=true, allow=1)
    private void opt$light(CallbackInfo ci) {
        if (!opt$ordinary()) return;
        Chunk c = (Chunk)(Object)this;
        c.recalcHeightmapOnly();
        if (!c.world.getWorldType().hasCeiling()) Columns.sky(sections, Blocks.lightBlock);
        c.isModified = true;
        ci.cancel();
    }
}
