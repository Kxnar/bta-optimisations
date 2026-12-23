package dev.kxnar.bta.vk;

import dev.kxnar.bta.Slices;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.EntityRendererDispatcher;
import net.minecraft.client.render.TileEntityRenderDispatcher;
import net.minecraft.client.render.camera.ICamera;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.tessellator.TessellatorGeneral;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.world.World;

/** Extract one pose at the callback boundary. The renderer can change the
 * next entity or switch resources. Only the resulting immutable draws leave
 * this thread. A post-render callback receives the original pose. */
public final class FrameActors {
    static long models,tiles;
    private FrameActors() {}

    public static <T extends Entity> void actor(EntityRendererDispatcher dispatch,TessellatorGeneral mesh,T actor,float t) {
        t=Slices.entity(actor,t);
        double x=actor.xo+(actor.x-actor.xo)*t;
        double y=actor.yo+(actor.y-actor.yo)*t;
        double z=actor.zo+(actor.z-actor.zo)*t;
        float yaw=actor.yRotO+(actor.yRot-actor.yRotO)*t;
        GLRenderer.setLightmapCoord1i(actor.getLightIndex(t));
        GLRenderer.setColor3f(1,1,1);
        x-=EntityRendererDispatcher.renderPosX;
        y-=EntityRendererDispatcher.renderPosY;
        z-=EntityRendererDispatcher.renderPosZ;
        var model=dispatch.getRenderer(actor);
        if (model==null) return;
        model.render(mesh,actor,x,y,z,yaw,t);
        model.postRender(mesh,actor,x,y,z,yaw,t);
        models++;
    }

    public static <T extends TileEntity> void tile(TileEntityRenderDispatcher dispatch,TessellatorGeneral mesh,
                                                  ICamera camera,World world,T tile,float t) {
        t=Slices.tile(t);
        var model=TileEntityRenderDispatcher.instance.getRenderer(tile);
        if (model==null || tile.getDistanceFrom(dispatch.viewLerpPosX,dispatch.viewLerpPosY,dispatch.viewLerpPosZ)
                >4096.0*GameSettings.ENTITY_RENDER_DISTANCE.value || !model.isVisible(tile,camera,t)) return;
        var p=tile.tilePos;
        GLRenderer.setLightmapCoord1i(world.getLightmapCoord(p.x,p.y,p.z,0));
        GLRenderer.setColor3f(1,1,1);
        p=tile.tilePos;
        model.doRender(mesh,tile,p.x-TileEntityRenderDispatcher.renderPosX,
                p.y-TileEntityRenderDispatcher.renderPosY,p.z-TileEntityRenderDispatcher.renderPosZ,t);
        tiles++;
    }
}
