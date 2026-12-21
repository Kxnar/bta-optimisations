package dev.kxnar.bta.vk;

import java.nio.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.shader.ShaderHelper;
import net.minecraft.core.util.helper.Color;
import org.joml.*;

/** A layout belongs to exactly one linked material. Nothing survives relink.
 * Look up names at link time and serialize only fields the shader declares. */
public final class Materials {
    private final Program program;
    private final int model,texture,normal,strength,alpha,color,angle,tick,partial,time,line,viewport;
    private final int ambient,pos1,pos2,diffuse1,diffuse2;
    private final FloatBuffer data;
    private final float[] values=new float[16];
    static long writes;

    Materials(Program p) {
        program=p;
        data=p.data.asFloatBuffer();
        model=offset("model"); texture=offset("texture"); normal=offset("normalTransform");
        strength=offset("uLightMapStrength"); alpha=offset("uAlphaTest"); color=offset("uColor");
        angle=offset("uCelestialAngle"); tick=offset("uCurrentTick"); partial=offset("uPartialTick");
        time=offset("frameTimeCounter"); line=offset("uLineWidth"); viewport=offset("uViewPortSize");
        ambient=offset("lightModelAmbient");
        pos1=offset("lightSourcePosition1"); pos2=offset("lightSourcePosition2");
        diffuse1=offset("lightSourceDiffuse1"); diffuse2=offset("lightSourceDiffuse2");
    }
    private int offset(String name) {
        int n=program.locations.getOrDefault(name,-1);
        return n<0 || n>=program.bytes ? -1 : n>>2;
    }
    private void matrix(int slot,Matrix4fc m) {
        if (slot>=0) data.put(slot,m.get(values),0,16);
    }
    private void vector(int slot,Vector4fc v) {
        if (slot>=0) data.put(slot,v.x()).put(slot+1,v.y()).put(slot+2,v.z()).put(slot+3,v.w());
    }
    private void fill(int slot,float value) {
        if (slot>=0) data.put(slot,value).put(slot+1,value).put(slot+2,value).put(slot+3,value);
    }
    public static boolean upload() {
        Program p=Commands.programs.get(Commands.program);
        if (p==null || p.material==null) return false;
        p.material.populate(Minecraft.getMinecraft());
        writes++;
        return true;
    }
    private void populate(Minecraft mc) {
        program.dirty=true;
        matrix(model,GLRenderer.modelM4f());
        matrix(texture,GLRenderer.textureM4f());
        if (strength>=0) data.put(strength,GLRenderer.getLightMapStrength());
        if (alpha>=0) data.put(alpha,GLRenderer.getAlphaTest());
        if (color>=0) {
            int rgb=GLRenderer.getColor();
            data.put(color,Color.redFromInt(rgb)/255f).put(color+1,Color.greenFromInt(rgb)/255f)
                    .put(color+2,Color.blueFromInt(rgb)/255f).put(color+3,Color.alphaFromInt(rgb)/255f);
        }
        float pt=mc.timer.partialTicks;
        float sun=mc.currentWorld==null?0:mc.currentWorld.getCelestialAngle(pt);
        if (angle>=0) data.put(angle,sun);
        if (tick>=0) data.put(tick,mc.ticksRan+pt);
        if (partial>=0) data.put(partial,pt);
        if (time>=0) data.put(time,ShaderHelper.getFrameTimeCounter());
        if (line>=0) data.put(line,GLRenderer.getLineWidth());
        if (viewport>=0) {
            double scale=(float)GameSettings.RENDER_SCALE.value.scale;
            data.put(viewport,(int)(scale*mc.gameWindow.getWidthPixels()));
            data.put(viewport+1,(int)(scale*mc.gameWindow.getHeightPixels()));
        }
        matrix(normal,GLRenderer.globalGetNormalTransformMatrix());
        var a=GLRenderer.globalGetLight0();
        var b=GLRenderer.globalGetLight1();
        vector(pos1,a.position);
        vector(pos2,b.position);
        if (GLRenderer.globalGetLightEnabled()) {
            vector(ambient,GLRenderer.globalGetLightModelAmbient());
            vector(diffuse1,a.diffuse);
            vector(diffuse2,b.diffuse);
        } else {
            fill(ambient,1);
            fill(diffuse1,0);
            fill(diffuse2,0);
        }
    }
}
