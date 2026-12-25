package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.FrameStats.*;

import dev.kxnar.bta.world.ChunkStreamer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScreenPhotoMode;
import net.minecraft.client.gui.modelviewer.ScreenModelViewer;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.Lighting;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.camera.EntityCamera;
import net.minecraft.client.render.camera.EntityCameraFirstPerson;
import net.minecraft.client.render.camera.ICamera;
import net.minecraft.client.render.colorizer.Colorizers;
import net.minecraft.client.render.culling.CameraFrustum;
import net.minecraft.client.render.renderer.BlendFactor;
import net.minecraft.client.render.renderer.CompareFunc;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.client.render.renderer.State;
import net.minecraft.client.render.texture.stitcher.TextureRegistry;
import net.minecraft.client.render.worldtype.WorldTypeFXDispatcher;
import net.minecraft.core.util.debug.Debug;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.util.phys.HitResult;
import org.joml.Math;
import org.joml.Matrix4f;

/** Game-thread renderer. Input and lightmap updates finish before extraction.
 * Keep live callbacks at their pass boundary. A callback can replace the camera,
 * target, screen or pack, so never schedule a second speculative traversal. */
public final class GameFrame {
    public interface Hooks {
        float frameFov(float partialTick);

        void frameWeather(Minecraft minecraft, float partialTick);

        float handFov(float partialTick);

        void hurt(Matrix4f view, float partialTick);

        void bob(Matrix4f view, float partialTick, boolean hand);
    }

    public interface Environment {
        void sky(float partialTick);

        void clouds(float partialTick);

        void aurora(ICamera camera, float partialTick);
    }

    public interface Actors {
        void frameActors(Minecraft minecraft, ICamera eye, float partialTick);
    }

    public interface Particles {
        void frameParticles(ICamera eye, float partialTick, boolean lit);
    }

    private final WorldRenderer renderer;
    private final Hooks hooks;
    private final Minecraft mc;
    private boolean entered;
    public static long worlds, hands, overlays, composites, finals, rain, skies, clouds, auroras;

    public GameFrame(WorldRenderer renderer) {
        this.renderer = renderer;
        this.hooks = (Hooks) renderer;
        this.mc = renderer.mc;
    }

    // A nested preview keeps BTA's original camera traversal.
    public boolean busy() {
        return entered;
    }

    private static float cameraTime(ICamera eye, float partialTick) {
        return eye instanceof EntityCamera camera && camera.mob.isRemoved() ? 1f : partialTick;
    }

    private static void blend() {
        GLRenderer.setBlendFunc(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA);
    }

    private void fog(int mode, float partialTick) {
        renderer.fogManager.setupFog(mode, renderer.farPlaneDistance, partialTick, GLRenderer.getFogState());
    }

    public void world(float partialTick, long deadline) {
        entered = true;
        boolean prev = ChunkStreamer.neverWait;
        ChunkStreamer.neverWait = true;
        try {
            scene(partialTick, deadline);
        } finally {
            ChunkStreamer.neverWait = prev;
            entered = false;
        }
    }

    private void scene(float partialTick, long deadline) {
        worlds++;
        GLRenderer.pushFrame();
        GLRenderer.setShader(Shaders.WORLD);
        Debug.push("misc");
        Colorizers.update(false);
        RenderGlobal scene = mc.renderGlobal;
        var particles = (Particles) (Object) mc.particleEngine;
        GLRenderer.enableState(State.CULL_FACE);
        GLRenderer.enableState(State.DEPTH_TEST);
        if (mc.activeCamera == null) mc.activeCamera = new EntityCameraFirstPerson(mc, mc.thePlayer);
        renderer.getMouseOver(partialTick);
        if (mc.activeCamera instanceof EntityCamera camera) {
            var e = camera.mob;
            // The pinned client truncates toward zero before converting to a column.
            int x = MathHelper.floor_float((int) (e.xo + (e.x - e.xo) * partialTick)) >> 4;
            int z = MathHelper.floor_float((int) (e.zo + (e.z - e.zo) * partialTick)) >> 4;
            mc.currentWorld.getChunkProvider().setCurrentChunkOver(x, z);
        }
        renderer.fogManager.updateFogColor(partialTick);
        Debug.change("post");
        mc.renderer.beginRenderWorld(partialTick);
        OpenGlOnVulkan.open();
        GLRenderer.enableState(State.CULL_FACE);
        float viewTime = cameraTime(mc.activeCamera, partialTick);
        renderer.getProjectionMatrix(GLRenderer.projectionM4f(), viewTime);
        renderer.getViewMatrix(GLRenderer.viewM4f(), viewTime);
        CameraFrustum.recalcFrustrum();
        mark(SKY);
        Debug.change("sky");
        if (GameSettings.RENDER_DISTANCE.value > 4 && !(mc.currentScreen instanceof ScreenModelViewer)) {
            OpenGlOnVulkan.aside(true);
            ((Environment) (Object) scene).sky(partialTick);
            OpenGlOnVulkan.aside(false);
        }
        Debug.change("misc");
        fog(0, partialTick);
        mark(VISIBILITY);
        mc.renderGlobal.cull(mc.activeCamera.getFrustum(), partialTick);
        Debug.change("aurora");
        if (GameSettings.AURORA.value
                && WorldTypeFXDispatcher.getInstance()
                        .getDispatch(mc.currentWorld.getWorldType())
                        .hasAurora()) {
            OpenGlOnVulkan.aside(true);
            ((Environment) (Object) scene).aurora(mc.activeCamera, partialTick);
            OpenGlOnVulkan.aside(false);
        }
        Debug.change("update");
        mark(REBUILD);
        int loops = GameSettings.KEY_LOAD_CHUNKS_QUICKLY.isPressed() ? 40 : 1;
        for (int i = 0; i < loops; i++) {
            while (!mc.renderGlobal.updateDirtyChunks(mc.activeCamera) && deadline != 0) {
                long left = deadline - System.nanoTime();
                if (left < 0 || left > 1_000_000_000L) break;
            }
        }
        mark(OPAQUE);
        solid(partialTick);
        mark(SKY);
        OpenGlOnVulkan.behind();
        mark(ENTITIES);
        Debug.change("entities");
        blend();
        ((Actors) (Object) scene).frameActors(mc, mc.activeCamera, partialTick);
        mark(PARTICLES);
        Debug.change("particles");
        // Next to all of their pixels are either solid or empty.
        GammaCurve.apart(true);
        GLRenderer.disableState(State.BLEND);
        particles.frameParticles(mc.activeCamera, partialTick, true);
        Lighting.disable();
        fog(0, partialTick);
        GLRenderer.pushFrame();
        GLRenderer.setLightMapStrength(1f);
        mc.renderer.beginRenderParticles(partialTick);
        particles.frameParticles(mc.activeCamera, partialTick, false);
        mc.renderer.endRenderParticles(partialTick);
        GammaCurve.apart(false);
        GLRenderer.popFrame();
        renderer.lightmapHelper.disableLightmapRendering();
        mark(OUTLINE);
        outline(scene, partialTick, true);
        Debug.change("debugoverlays");
        if (GameSettings.SHOW_COLLISION_BOXES.value) scene.drawDebugEntityOutlines(mc.activeCamera, partialTick);
        if (GameSettings.SHOW_CHUNK_BORDERS.value) scene.drawDebugChunkBorders(mc.activeCamera, partialTick);
        mark(WATER);
        translucent(partialTick);
        mark(OUTLINE);
        outline(scene, partialTick, false);
        mark(WEATHER);
        Debug.change("weather");
        GLRenderer.setDepthMask(true);
        GLRenderer.enableState(State.CULL_FACE);
        GLRenderer.disableState(State.BLEND);
        hooks.frameWeather(mc, partialTick);
        if (GameSettings.CLOUDS.value) clouds(scene, partialTick, viewTime);
        Debug.change("misc");
        fog(1, partialTick);
        mark(HAND);
        hand(cameraTime(mc.activeCamera, partialTick));
        Debug.pop();
        GLRenderer.popFrame();
    }

    private boolean awake() {
        return GameSettings.THIRD_PERSON_VIEW.value == 0
                && mc.activeCamera instanceof EntityCamera eye
                && !eye.mob.isPlayerSleeping();
    }

    private void hand(float partialTick) {
        hands++;
        var projection = GLRenderer.projectionM4f().identity();
        renderer.farPlaneDistance = 16 * GameSettings.RENDER_DISTANCE.value;
        float fov = hooks.handFov(partialTick);
        float ratio = (float) mc.gameWindow.getWidthPixels() / mc.gameWindow.getHeightPixels();
        projection
                .translate(0, 0, -1)
                .scale(1, 1, .1f)
                .perspective(Math.toRadians(fov), ratio, .05f, 2 * renderer.farPlaneDistance);
        var view = GLRenderer.viewM4f().identity();
        GLRenderer.modelM4f().identity();
        GLRenderer.pushFrame();
        hooks.hurt(view, partialTick);
        if (GameSettings.VIEW_BOBBING.value) hooks.bob(view, partialTick, true);
        if (awake() && !(mc.currentScreen instanceof ScreenPhotoMode) && GameSettings.IMMERSIVE_MODE.drawHand()) {
            renderer.lightmapHelper.enableLightmapRendering();
            if (!renderer.zooming) renderer.itemRenderer.renderItemInFirstPerson(partialTick);
            renderer.lightmapHelper.disableLightmapRendering();
        }
        GLRenderer.popFrame();
        Debug.change("post");
        mark(POST);
        mc.renderer.endRenderWorld(partialTick);
        mark(OVERLAY);
        if (awake()) {
            overlays++;
            renderer.itemRenderer.renderOverlays(partialTick);
            hooks.hurt(view, partialTick);
        }
        if (GameSettings.VIEW_BOBBING.value) hooks.bob(view, partialTick, false);
    }

    public static void layers() {
        var images = TextureRegistry.worldAtlas.layerTextureMap;
        OpenGlOnVulkan.activeTexture(33986);
        images.get("emissive").bind();
        OpenGlOnVulkan.activeTexture(33987);
        images.get("maskColor").bind();
        OpenGlOnVulkan.activeTexture(33984);
    }

    private void solid(float partialTick) {
        fog(0, partialTick);
        TextureRegistry.worldAtlas.bind();
        Debug.change("terrain");
        Lighting.enableLight();
        GLRenderer.pushFrame();
        GLRenderer.setDepthFunc(CompareFunc.LESS_EQUAL);
        layers();
        GLRenderer.setShader(Shaders.TERRAIN);
        GLRenderer.globalSetUniforms(Shaders.TERRAIN);
        renderer.lightmapHelper.enableLightmapRendering();
        mc.terrainRenderer.renderSolidTerrain(partialTick);
        GLRenderer.popFrame();
    }

    private void translucent(float partialTick) {
        blend();
        fog(0, partialTick);
        GLRenderer.enableState(State.BLEND);
        GLRenderer.enableState(State.CULL_FACE);
        TextureRegistry.worldAtlas.bind();
        Lighting.enableLight();
        Debug.change("water");
        renderer.lightmapHelper.enableLightmapRendering();
        GLRenderer.pushFrame();
        GLRenderer.enableState(State.BLEND);
        GLRenderer.disableState(State.CULL_FACE);
        blend();
        GLRenderer.setShader(Shaders.WORLD);
        GLRenderer.globalSetUniforms(Shaders.WORLD);
        mc.terrainRenderer.renderTranslucentTerrain(partialTick);
        GLRenderer.popFrame();
        renderer.lightmapHelper.disableLightmapRendering();
        Lighting.disable();
    }

    private void outline(RenderGlobal scene, float partialTick, boolean breaking) {
        Debug.change("outline");
        // Its lines only meet at the corners.
        GammaCurve.apart(true);
        if (mc.objectMouseOver != null) {
            if (breaking && mc.objectMouseOver instanceof HitResult.Tile block)
                scene.drawBlockBreaking(mc.activeCamera, block, partialTick);
            scene.drawSelectionBox(mc.activeCamera, mc.objectMouseOver, partialTick);
        } else if (mc.canBridge && GameSettings.EASY_BRIDGE_OUTLINE.value)
            scene.drawTileSelectionBox(mc.activeCamera, mc.bridgePos, partialTick);
        GammaCurve.apart(false);
    }

    private void clouds(RenderGlobal scene, float partialTick, float viewTime) {
        Debug.change("clouds");
        GLRenderer.pushFrame();
        float scale = GameSettings.CLOUD_RENDER_DISTANCE.value;
        float aspect = (float) mc.gameWindow.getWidthPixels() / mc.gameWindow.getHeightPixels();
        GLRenderer.projectionM4f()
                .identity()
                .perspective(
                        Math.toRadians(hooks.frameFov(viewTime)), aspect, .05f, renderer.farPlaneDistance * 2f * scale);
        renderer.fogManager.setupFog(-1, renderer.farPlaneDistance * scale, partialTick, GLRenderer.getFogState());
        ((Environment) (Object) scene).clouds(partialTick);
        GLRenderer.popFrame();
    }
}
