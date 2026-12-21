package dev.kxnar.bta.mixin;

import dev.kxnar.bta.vk.RegionPlan;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.terrain.*;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.core.util.helper.MathHelper;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(value=TerrainRendererMultiDraw.class,remap=false)
abstract class FrameTerrain {
    @Shadow @Final private int[] drawCalls;
    @Shadow @Final private Vector3d renderPos,prevSort;
    @Shadow @Final private TessellatorTerrainImpl.TerrainVertexConfig vertexConfig;
    @Shadow @Final public VertexBuffer vertexBuffer;
    @Shadow @Final public RegionBuffer<TessellatorTerrainImpl.TerrainVertexConfig> regionBuffer;
    @Shadow private boolean forceResort;
    @Unique private final RegionPlan opt$opaque=new RegionPlan(), opt$water=new RegionPlan();

    @Inject(method="renderSolidTerrain",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$opaque(float t,CallbackInfo ci) {
        Minecraft mc=Minecraft.getMinecraft();
        mc.activeCamera.getPosition(t,renderPos);
        double x=renderPos.x-prevSort.x,y=renderPos.y-prevSort.y,z=renderPos.z-prevSort.z;
        if (forceResort || org.joml.Math.fma(x,x,org.joml.Math.fma(y,y,z*z))>64.0) {
            forceResort=false;
            prevSort.set(renderPos);
            mc.renderGlobal.resortChunks(MathHelper.floor(renderPos.x),MathHelper.floor(renderPos.y),MathHelper.floor(renderPos.z));
        }
        drawCalls[1]=0;
        vertexConfig.enable(vertexBuffer.getVao(),vertexBuffer.getVbo());
        drawCalls[0]=opt$opaque.draw(regionBuffer,renderPos,0);
        vertexConfig.disable();
        ci.cancel();
    }

    @Inject(method="renderTranslucentTerrain",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$translucent(float t,CallbackInfo ci) {
        vertexConfig.enable(vertexBuffer.getVao(),vertexBuffer.getVbo());
        boolean depth=GameSettings.TRANSPARENCY_DEPTH_CHECK.value;
        if (depth) GLRenderer.setColorMask(false,false,false,false);
        drawCalls[1]+=opt$water.draw(regionBuffer,renderPos,1);
        if (depth) {
            GLRenderer.setColorMask(true,true,true,true);
            if (drawCalls[1]>0) drawCalls[1]+=opt$water.draw(regionBuffer,renderPos,1);
        }
        vertexConfig.disable();
        ci.cancel();
    }

    @Mixin(value=RenderList.class,remap=false)
    static abstract class Entries {
        @Shadow private boolean visibleEntriesUpdated;
        @Inject(method={"add","remove"},at=@At("RETURN"),require=4,allow=4)
        private void opt$changed(CallbackInfoReturnable<?> cir) { RegionPlan.invalidate(); }

        @Inject(method="setVisible",at=@At("RETURN"),allow=1)
        private void opt$changedVisibility(CallbackInfo ci) {
            if (visibleEntriesUpdated) RegionPlan.invalidate();
        }
    }
}
