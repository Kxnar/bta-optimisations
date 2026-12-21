package dev.kxnar.bta.mixin;

import dev.kxnar.bta.vk.GameFrame;
import dev.kxnar.bta.vk.HudText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScreenPhotoMode;
import net.minecraft.client.gui.hud.HudIngame;
import net.minecraft.client.gui.hud.component.*;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.Lighting;
import net.minecraft.client.render.font.FontRenderer;
import net.minecraft.client.render.renderer.*;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.enums.HumanArmorShape;
import net.minecraft.core.util.helper.MathHelper;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=HudIngame.class,remap=false)
abstract class FrameHud implements GameFrame.Hud {
    @Shadow protected abstract void renderVignette(float intensity,int width,int height);
    @Shadow protected abstract void renderPumpkinBlur(int width,int height);
    @Shadow protected abstract void renderPortalOverlay(float intensity,int width,int height);
    @Shadow protected abstract void updateAcidOverlayForFrame(int width,int height,float partial);

    // Filled from the pinned diagnostic producer by Inspector.attach.
    @Unique private void opt$inspect(net.minecraft.core.lang.I18n locale,int width,int height) {
        throw new AssertionError("Missing debug overlay");
    }

    @Unique private static void opt$atlas(Minecraft mc,int width) {
        GLRenderer.pushFrame();
        GLRenderer.enableState(State.BLEND);
        GLRenderer.setBlendFunc(BlendFactor.SRC_ALPHA,BlendFactor.ONE_MINUS_SRC_ALPHA);
        var out=GLRenderer.getTessellator();
        var atlas=net.minecraft.client.render.texture.stitcher.TextureRegistry.worldAtlas;
        atlas.bind(atlas.idToLayerMap.get(mc.debugAtlasLayer));
        float scale=(float)(width-40)/atlas.getAtlasWidth();
        float right=20+atlas.getAtlasWidth()*scale,bottom=20+atlas.getAtlasHeight()*scale;
        out.startDrawingQuads();
        out.addVertexWithUV(20,bottom,0,0,1);
        out.addVertexWithUV(right,bottom,0,1,1);
        out.addVertexWithUV(right,20,0,1,0);
        out.addVertexWithUV(20,20,0,0,0);
        out.draw();
        GLRenderer.popFrame();
        GameFrame.atlases++;
    }

    public void frameHud(Minecraft mc,float t) {
        if (mc.currentScreen instanceof ScreenPhotoMode) return;
        HudIngame hud=(HudIngame)(Object)this;
        int w=mc.resolution.getScaledWidthScreenCoords(),h=mc.resolution.getScaledHeightScreenCoords();
        mc.worldRenderer.setupScaledResolution();
        GLRenderer.enableState(State.BLEND);
        GLRenderer.setBlendFunc(BlendFactor.SRC_ALPHA,BlendFactor.ONE_MINUS_SRC_ALPHA);
        if (GameSettings.IMMERSIVE_MODE.drawVignette() && GameSettings.VIGNETTE.value)
            renderVignette(mc.thePlayer.getBrightness(t),w,h);
        var head=mc.thePlayer.inventory.armorItemInSlot(HumanArmorShape.HEAD);
        if (GameSettings.THIRD_PERSON_VIEW.value==0 && head!=null &&
                (head.getItem()==Blocks.PUMPKIN_CARVED_IDLE.asItem() || head.getItem()==Blocks.PUMPKIN_REDSTONE.asItem()))
            renderPumpkinBlur(w,h);
        float portal=MathHelper.lerp(mc.thePlayer.prevTimeInPortal,mc.thePlayer.timeInPortal,t);
        if (portal>0) renderPortalOverlay(portal,w,h);
        updateAcidOverlayForFrame(w,h,t);
        var components=HudComponents.INSTANCE.getComponents();
        for (int i=0;i<components.size();i++) {
            var component=components.get(i);
            if (!component.isVisible()) continue;
            GLRenderer.pushFrame();
            component.renderScaled(hud,w,h,t);
            GLRenderer.popFrame();
        }
        GLRenderer.setColor4f(1,1,1,1);
        Lighting.disable();
        int sleep=mc.thePlayer.getSleepTimer();
        if (sleep>0) {
            GLRenderer.disableState(State.DEPTH_TEST);
            float alpha=sleep/100f;
            if (alpha>1) alpha=1-(sleep-100)/10f;
            hud.drawRect(0,0,w,h,(int)(220f*alpha)<<24|0x101020);
            GLRenderer.enableState(State.DEPTH_TEST);
        }
        if (GameSettings.IMMERSIVE_MODE.drawOverlays()) {
            hud.drawRecordPlayingOverlay(w,h,t);
            if (GameSettings.SHOW_DEBUG_SCREEN.value) {
                opt$inspect(net.minecraft.core.lang.I18n.getInstance(),w,h);
                GameFrame.inspectors++;
            } else hud.drawPlayerList(w,h);
        }
        if (GameSettings.KEY_TOGGLE_TEXTURE_ATLAS.isPressed()) opt$atlas(mc,w);
        GameFrame.huds++;
    }

    @Mixin(value=HudComponentInfoOverlay.class,remap=false)
    static abstract class Info {
        @Shadow protected StringBuilder[] lines;
        @Shadow protected int[] colors;
        @Shadow protected int lineIndex;
        @Shadow private void drawLines(int x,int y) { throw new AssertionError(); }
        @Unique private final HudText opt$info=new HudText();

        // The pinned component only fills string builders between start and
        // drawLines. Defer opening the font tessellator until an actual miss.
        @Redirect(method="render",at=@At(value="INVOKE",target="Lnet/minecraft/client/render/font/FontRenderer;startDrawingDeferred()V"),allow=1)
        private void opt$defer(FontRenderer font) { opt$info.start(font); }

        @Redirect(method="render",at=@At(value="INVOKE",target="Lnet/minecraft/client/gui/hud/component/HudComponentInfoOverlay;drawLines(II)V"),allow=1)
        private void opt$lines(HudComponentInfoOverlay info,int x,int y) {
            if (opt$info.prepare(lines,colors,lineIndex,x,y,info.getBaseXSize(),info.getBaseYSize())) drawLines(x,y);
        }

        @Redirect(method="render",at=@At(value="INVOKE",target="Lnet/minecraft/client/render/font/FontRenderer;draw(D)V"),allow=1)
        private void opt$finish(FontRenderer font,double z) { opt$info.render(font,z); }
    }
}
