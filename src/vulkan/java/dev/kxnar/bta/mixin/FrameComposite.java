package dev.kxnar.bta.mixin;

import dev.kxnar.bta.vk.Commands;
import dev.kxnar.bta.vk.GameFrame;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.LightmapHelper;
import net.minecraft.client.render.shader.*;
import net.minecraft.client.render.shader.framebuffer.FrameBuffer;
import static net.minecraft.client.render.shader.framebuffer.FrameBuffer.AttachmentType.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Frame targets are still owned by the live pack. Resolve the current
 * attachments every pass, including after resize, MSAA and shader reload. */
@Mixin(value=ShadersRenderer.class,remap=false)
abstract class FrameComposite {
    @Shadow public Minecraft mc;
    @Shadow protected FrameBuffer worldFrameBuffer,gameFrameBuffer;
    @Shadow @Final protected Shader postShader,finalShader;
    @Shadow public int fbWidth,fbHeight,renderWidth,renderHeight;
    @Shadow public abstract void setupFramebuffer();

    @Unique private boolean opt$supported() {
        var type=((Object)this).getClass();
        return type==ShadersRenderer.class || type==PhotoModeRenderer.class;
    }

    @Unique private void opt$destination() {
        if (finalShader.isEnabled()) gameFrameBuffer.bind();
        else gameFrameBuffer.unbind();
    }

    @Inject(method="beginRenderGame",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$game(float t,CallbackInfo ci) {
        if (!opt$supported()) return;
        ci.cancel();
        setupFramebuffer();
        opt$destination();
        Commands.useProgram(0);
        Commands.viewport(0,0,fbWidth,fbHeight);
    }

    @Inject(method="beginRenderWorld",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$world(float t,CallbackInfo ci) {
        if (!opt$supported()) return;
        ci.cancel();
        setupFramebuffer();
        worldFrameBuffer.bind();
        Commands.viewport(0,0,renderWidth,renderHeight);
        Commands.useProgram(0);
    }

    @Unique private void opt$resolve(FrameBuffer input,Shader shader,float t,boolean world) {
        input.blit();
        var output=input.getOutputBuffer();
        if (shader.isEnabled()) {
            shader.bind();
            Commands.activeTexture(33984);
            output.getAttachment(COLOR).bindForOutput();
            shader.uniformInt("colortex0",0);
            if (world) {
                Commands.activeTexture(33985);
                output.getAttachment(DEPTH).bindForOutput();
                shader.uniformInt("depthtex0",1);
                Commands.activeTexture(33984);
                mc.ppm.enabled=true;
            }
            try { ShaderHelper.setUniforms(mc,shader,t); }
            finally { if (world) mc.ppm.enabled=false; }
        } else {
            Commands.useProgram(0);
            output.getAttachment(COLOR).bindForOutput();
        }
        if (world) opt$destination();
        Commands.viewport(0,0,fbWidth,fbHeight);
        ShaderHelper.drawFullscreenRect();
        if (world) LightmapHelper.instance.enableLightmapRendering();
        Commands.useProgram(0);
    }

    @Inject(method="endRenderWorld",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$post(float t,CallbackInfo ci) {
        if (!opt$supported()) return;
        ci.cancel();
        opt$resolve(worldFrameBuffer,postShader,t,true);
        GameFrame.composites++;
    }

    @Inject(method="endRenderGame",at=@At("HEAD"),cancellable=true,allow=1)
    private void opt$final(float t,CallbackInfo ci) {
        if (!opt$supported()) return;
        ci.cancel();
        opt$resolve(gameFrameBuffer,finalShader,t,false);
        GameFrame.finals++;
    }
}
