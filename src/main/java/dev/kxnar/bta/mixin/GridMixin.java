package dev.kxnar.bta.mixin;

import dev.kxnar.bta.mesh.*;
import java.util.*;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.camera.ICamera;
import net.minecraft.client.render.terrain.ChunkRenderer;
import net.minecraft.client.world.WorldClient;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

/** Hands BTA's section grid to {@link Meshes}. */
@Mixin(value=RenderGlobal.class,remap=false)
abstract class GridMixin {
    @Shadow private ChunkRenderer[] chunkRenderers;
    @Shadow private WorldClient world;
    @Shadow private int xChunks,yChunks,zChunks;
    @Shadow @Final @Mutable private List<ChunkRenderer> dirtyChunks;
    @Unique private Meshes opt$meshes;

    @Inject(method="<init>",at=@At("RETURN"),allow=1)
    private void opt$start(CallbackInfo ci) {
        opt$meshes=new Meshes();
        dirtyChunks=new PendingSections(opt$meshes);
    }

    @Inject(method="resortChunks",at=@At("RETURN"),allow=1)
    private void opt$moved(int x,int y,int z,CallbackInfo ci) { opt$meshes.moved(); }

    @Inject(method="setDirty",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$dirty(int x0,int y0,int z0,int x1,int y1,int z1,CallbackInfo ci) {
        opt$meshes.touch(x0>>4,y0>>4,z0>>4,x1>>4,y1>>4,z1>>4);
        ci.cancel();
    }

    @Inject(method="updateDirtyChunks",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$update(ICamera camera,CallbackInfoReturnable<Boolean> cir) {
        boolean done=opt$meshes.frame(camera,world,chunkRenderers,xChunks,yChunks,zChunks);
        cir.setReturnValue(done);
    }
}
