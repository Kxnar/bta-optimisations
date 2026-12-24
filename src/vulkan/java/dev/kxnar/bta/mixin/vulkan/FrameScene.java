package dev.kxnar.bta.mixin.vulkan;

import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.vulkan.ActorRecorder;
import dev.kxnar.bta.vulkan.FrameStats;
import dev.kxnar.bta.vulkan.FrameSubmitter;
import dev.kxnar.bta.vulkan.GameFrame;
import dev.kxnar.bta.vulkan.OpenGlOnVulkan;
import dev.kxnar.bta.vulkan.PrecipitationRenderer;
import java.util.List;
import java.util.Random;
import net.minecraft.client.Minecraft;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.EntityRendererDispatcher;
import net.minecraft.client.render.ParticleEngine;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.TileEntityRenderDispatcher;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.camera.EntityCamera;
import net.minecraft.client.render.camera.ICamera;
import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.client.render.particle.Particle;
import net.minecraft.client.render.renderer.BlendFactor;
import net.minecraft.client.render.renderer.CompareFunc;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.client.render.renderer.State;
import net.minecraft.client.render.tessellator.TessellatorParticleShader;
import net.minecraft.client.render.texture.stitcher.TextureRegistry;
import net.minecraft.client.render.window.GameWindowGLFW;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.util.helper.MathHelper;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = WorldRenderer.class, remap = false)
abstract class FrameScene implements GameFrame.Hooks {
    @Shadow
    public boolean zooming;

    @Shadow
    private float getFOVModifier(float t, boolean view) {
        throw new AssertionError();
    }

    @Shadow
    private float getZoomedFOV(float fov, float t) {
        throw new AssertionError();
    }

    @Shadow
    private int tick;

    @Shadow
    @Final
    private Random random;

    @Shadow
    private float zoomProgress;

    @Shadow
    private Matrix4f hurtCameraEffect(Matrix4f view, float t) {
        throw new AssertionError();
    }

    @Shadow
    private Matrix4f setupViewBobbing(Matrix4f view, float t, boolean hand) {
        throw new AssertionError();
    }

    @Unique
    private final PrecipitationRenderer opt$weather = new PrecipitationRenderer();

    @Unique
    private GameFrame opt$frame;

    public float frameFov(float t) {
        float fov = getFOVModifier(t, true);
        return zooming ? getZoomedFOV(fov, t) : fov;
    }

    public void frameWeather(Minecraft mc, float t) {
        opt$weather.draw(mc, tick, t, random);
    }

    public float handFov(float t) {
        float fov = getFOVModifier(t, false);
        if (zooming) return getZoomedFOV(fov, t);
        zoomProgress = 0;
        return fov;
    }

    public void hurt(Matrix4f view, float t) {
        hurtCameraEffect(view, t);
    }

    public void bob(Matrix4f view, float t, boolean hand) {
        setupViewBobbing(view, t, hand);
    }

    @Unique
    private GameFrame opt$scene() {
        if (opt$frame == null) opt$frame = new GameFrame((WorldRenderer) (Object) this);
        return opt$frame;
    }

    @Inject(method = "renderWorld", at = @At("HEAD"), cancellable = true, allow = 1)
    private void opt$world(float t, long end, CallbackInfo ci) {
        if (opt$scene().busy()) return;
        opt$scene().world(t, end);
        ci.cancel();
    }

    @Mixin(value = Minecraft.class, remap = false)
    abstract static class Present {
        @Inject(
                method = "run",
                at =
                        @At(
                                value = "INVOKE",
                                target = "Lnet/minecraft/client/Minecraft;screenshotListener()V",
                                shift = At.Shift.AFTER),
                allow = 1)
        private void opt$submit(CallbackInfo ci) {
            Minecraft mc = (Minecraft) (Object) this;
            if (mc.currentWorld != null
                    && mc.currentScreen == null
                    && !mc.skipRenderWorld
                    && !GameSettings.ENABLE_VSYNC.value
                    && GameSettings.CUSTOM_FPS_LIMIT.value == 0
                    && FrameSubmitter.useful(mc)) OpenGlOnVulkan.submitFrame();
        }
    }

    @Mixin(value = GameWindowGLFW.class, remap = false)
    abstract static class Input {
        @Inject(
                method = "update",
                at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwPollEvents()V"),
                allow = 1)
        private void opt$events(CallbackInfo ci) {
            FrameStats.mark(FrameStats.EVENTS);
        }

        @Inject(
                method = "update",
                at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwPollEvents()V", shift = At.Shift.AFTER),
                allow = 1)
        private void opt$keyboard(CallbackInfo ci) {
            FrameStats.mark(FrameStats.KEYS);
        }

        @Inject(method = "update", at = @At(value = "INVOKE", target = "Lorg/lwjgl/input/Mouse;poll()V"), allow = 1)
        private void opt$mouse(CallbackInfo ci) {
            FrameStats.mark(FrameStats.MOUSE);
        }

        @Inject(
                method = "update",
                at = @At(value = "INVOKE", target = "Lorg/lwjgl/input/Mouse;poll()V", shift = At.Shift.AFTER),
                allow = 1)
        private void opt$driver(CallbackInfo ci) {
            FrameStats.mark(FrameStats.DRIVER);
        }
    }

    @Mixin(value = WorldRenderer.class, remap = false)
    abstract static class Marks {
        @Inject(
                method = "updateCameraAndRender",
                at =
                        @At(
                                value = "FIELD",
                                ordinal = 0,
                                target =
                                        "Lnet/minecraft/client/Minecraft;resolution:Lnet/minecraft/client/ScaledResolution;"),
                require = 0)
        private void opt$setup(CallbackInfo ci) {
            FrameStats.mark(FrameStats.SETUP);
        }

        @Inject(
                method = "updateCameraAndRender",
                at =
                        @At(
                                value = "INVOKE",
                                shift = At.Shift.AFTER,
                                target = "Lnet/minecraft/client/render/WorldRenderer;renderWorld(FJ)V"),
                require = 0)
        private void opt$pace(CallbackInfo ci) {
            FrameStats.mark(FrameStats.PACE);
        }

        @Inject(
                method = "updateCameraAndRender",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/hud/HudIngame;renderGameOverlay(FZII)V"),
                require = 0)
        private void opt$hud(CallbackInfo ci) {
            FrameStats.mark(FrameStats.HUD);
        }

        @Inject(
                method = "updateCameraAndRender",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Screen;render(IIF)V"),
                require = 0)
        private void opt$screen(CallbackInfo ci) {
            FrameStats.mark(FrameStats.SCREEN);
        }

        @Inject(method = "updateCameraAndRender", at = @At("RETURN"), require = 0)
        private void opt$post(CallbackInfo ci) {
            FrameStats.mark(FrameStats.POST);
        }
    }

    @Mixin(value = Minecraft.class, remap = false)
    abstract static class Update {
        @Inject(
                method = "run",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/input/MouseInput;update()V"),
                allow = 1)
        private void opt$sample(CallbackInfo ci) {
            FrameStats.input();
        }

        @Inject(
                method = "run",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/world/WorldClient;updatingLighting()Z"),
                allow = 1)
        private void opt$light(CallbackInfo ci) {
            FrameStats.mark(FrameStats.LIGHT);
        }

        @Inject(
                method = "run",
                at =
                        @At(
                                value = "INVOKE",
                                target = "Lnet/minecraft/client/render/Renderer;endRenderGame(F)V",
                                shift = At.Shift.AFTER),
                allow = 1)
        private void opt$finish(CallbackInfo ci) {
            FrameStats.mark(FrameStats.UPDATE);
        }

        @Inject(
                method = "run",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;runTick()V"),
                allow = 1)
        private void opt$tick(CallbackInfo ci) {
            FrameStats.mark(FrameStats.TICKS);
        }

        @Inject(
                method = "run",
                at =
                        @At(
                                value = "INVOKE",
                                target =
                                        "Lnet/minecraft/client/sound/SoundEngine;updateListener(Lnet/minecraft/core/entity/Mob;F)V"),
                allow = 1)
        private void opt$listener(CallbackInfo ci) {
            FrameStats.mark(FrameStats.AUDIO);
        }

        @Inject(
                method = "run",
                at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/window/GameWindow;update()V"),
                allow = 1)
        private void opt$poll(CallbackInfo ci) {
            FrameStats.mark(FrameStats.POLL);
        }
    }

    @Mixin(value = RenderGlobal.class, remap = false)
    abstract static class Actors implements GameFrame.Actors {
        @Shadow
        private WorldClient world;

        @Shadow
        private int totalEntities, renderedEntities, culledEntities, noEntityRenderFrames;

        @Shadow
        public List<TileEntity> renderableTileEntities;

        public void frameActors(Minecraft mc, ICamera eye, float t) {
            if (noEntityRenderFrames > 0) {
                noEntityRenderFrames--;
                return;
            }
            var entities = EntityRendererDispatcher.instance;
            var tiles = TileEntityRenderDispatcher.instance;
            tiles.cacheActiveRenderInfo(eye, t);
            entities.cacheActiveRenderInfo(eye, t);
            renderedEntities = culledEntities = 0;
            double x = eye.getX(t), y = eye.getY(t), z = eye.getZ(t);
            TileEntityRenderDispatcher.renderPosX = EntityRendererDispatcher.renderPosX = x;
            TileEntityRenderDispatcher.renderPosY = EntityRendererDispatcher.renderPosY = y;
            TileEntityRenderDispatcher.renderPosZ = EntityRendererDispatcher.renderPosZ = z;
            var actors = world.getLoadedEntityList();
            totalEntities = actors.size();
            var mesh = GLRenderer.getTessellator();
            var point = eye.getPosition(t);
            var frustum = eye.getFrustum();
            var vehicle = mc.thePlayer.vehicle;
            float distScale = GameSettings.ENTITY_RENDER_DISTANCE.value;
            int maxY = world.getHeightBlocks() - 1;
            var hiddenCam = mc.activeCamera instanceof EntityCamera c && !c.showPlayer() ? c.mob : null;
            for (int i = 0; i < world.weatherEffects.size(); i++) {
                var e = world.weatherEffects.get(i);
                renderedEntities++;
                if ((e.shouldRender(point, 1.0) && frustum.isVisible(e.bb, t)) || vehicle == e)
                    ActorRecorder.actor(entities, mesh, e, t);
            }
            // Test and emit in place. A renderer is allowed to mutate entities
            // later in this list. The camera's own vehicle always draws.
            for (int i = 0; i < actors.size(); i++) {
                var e = actors.get(i);
                if (e == hiddenCam) continue;
                EntityRenderer model = null;
                if (vehicle != e) {
                    if (!e.shouldRender(point, distScale)) continue;
                    if (!e.ignoreFrustumCheck) {
                        model = entities.getRenderer(e);
                        if (!frustum.isVisible(model.entityViewBox(e), t)) continue;
                    }
                }
                int row = Math.max(0, Math.min(MathHelper.floor(e.y), maxY));
                if (vehicle != e && !world.isBlockLoaded(MathHelper.floor(e.x), row, MathHelper.floor(e.z))) continue;
                renderedEntities++;
                ActorRecorder.actor(model != null ? model : entities.getRenderer(e), mesh, e, t);
            }
            FrameStats.mark(FrameStats.TILES);
            double vx = tiles.viewLerpPosX, vy = tiles.viewLerpPosY, vz = tiles.viewLerpPosZ;
            double maxDist = 4096.0 * distScale;
            float tileT = TickSlicer.tile(t);
            for (int i = 0, n = renderableTileEntities.size(); i < n; i++) {
                var tile = renderableTileEntities.get(i);
                if (tile.getDistanceFrom(vx, vy, vz) <= maxDist)
                    ActorRecorder.tileNear(tiles, mesh, eye, world, tile, tileT);
            }
        }
    }

    @Mixin(value = ParticleEngine.class, remap = false)
    abstract static class Particles implements GameFrame.Particles {
        @Shadow
        @Final
        private List<Particle>[] particles;

        @Shadow
        @Final
        private TessellatorParticleShader shaderParticleTessellator;

        public void frameParticles(ICamera eye, float t, boolean lit) {
            var layer = particles[lit ? 1 : 0];
            if (lit) {
                if (layer.isEmpty()) return;
                double x = eye.getX(t), y = eye.getY(t), z = eye.getZ(t);
                for (int i = 0; i < layer.size(); i++) layer.get(i).renderLit(t, x, y, z);
                return;
            }
            GLRenderer.pushFrame();
            GLRenderer.setColor4f(1, 1, 1, 1);
            GLRenderer.setShader(Shaders.PARTICLE);
            GameFrame.layers();
            TextureRegistry.worldAtlas.bind();
            GLRenderer.enableState(State.BLEND);
            GLRenderer.setBlendFunc(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA);
            GLRenderer.enableState(State.DEPTH_TEST);
            GLRenderer.setDepthFunc(CompareFunc.LESS);
            var mesh = shaderParticleTessellator;
            mesh.setupParticleValues(eye, t);
            if (!layer.isEmpty()) {
                double x = eye.getX(t), y = eye.getY(t), z = eye.getZ(t);
                double radius = GameSettings.PARTICLE_RENDER_DISTANCE.value * 16.0;
                mesh.setTranslation(-x, -y, -z);
                mesh.startDrawingParticles();
                for (int i = 0; i < layer.size(); i++) {
                    var p = layer.get(i);
                    double dx = p.x - x, dy = p.y - y, dz = p.z - z;
                    if (dx * dx + dy * dy + dz * dz > radius * radius) continue;
                    p.render(mesh, TickSlicer.particle(t));
                }
                mesh.drawParticles();
            }
            mesh.setTranslation(0, 0, 0);
            GLRenderer.popFrame();
        }
    }
}
