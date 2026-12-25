package dev.kxnar.bta.mixin.vulkan;

import dev.kxnar.bta.vulkan.CloudRenderer;
import dev.kxnar.bta.vulkan.GameFrame;
import dev.kxnar.bta.vulkan.GammaCurve;
import java.awt.Color;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScreenPhotoMode;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.option.enums.CloudQuality;
import net.minecraft.client.render.Lighting;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.camera.ICamera;
import net.minecraft.client.render.renderer.BlendFactor;
import net.minecraft.client.render.renderer.DrawMode;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.client.render.renderer.State;
import net.minecraft.client.render.tessellator.RenderBuffer;
import net.minecraft.client.render.tessellator.TessellatorShader;
import net.minecraft.client.render.worldtype.WorldTypeFX;
import net.minecraft.client.render.worldtype.WorldTypeFXDispatcher;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.world.pos.ChunkPos;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.season.Seasons;
import net.minecraft.core.world.weather.Weathers;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** Keep mesh lifetime on the scene. Pack textures, wind, biome and time
 * remain live inputs, including the two accumulating brightness filters. */
@Mixin(value = RenderGlobal.class, remap = false)
abstract class SkyMixin implements GameFrame.Environment {
    @Shadow
    @Final
    private Minecraft mc;

    @Shadow
    private WorldClient world;

    @Shadow
    @Final
    private RenderBuffer skyBuffer;

    @Shadow
    private RenderBuffer starBuffer, cloudBuffer, auroraBuffer;

    @Shadow
    private int cachedRadius;

    @Shadow
    private double rainbowBrightness, auroraBrightness, targetAuroraBrightness;
    @Shadow
    private float lastCloudOffsetX, lastCloudOffsetZ, cloudOffsetX, cloudOffsetZ;

    @Shadow
    private RenderBuffer meshFancyClouds(float h, float scale, byte radius) {
        throw new AssertionError();
    }

    @Unique
    private static void opt$alpha() {
        GLRenderer.enableState(State.BLEND);
        GLRenderer.setBlendFunc(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA);
    }

    @Unique
    private static void opt$disk(TessellatorShader out, int radius, boolean above) {
        int z = above ? -radius : radius, y = above ? 100 : -100, u = above ? 0 : 1;
        out.addVertexWithUV(-radius, y, z, u, u);
        out.addVertexWithUV(radius, y, z, 1 - u, u);
        out.addVertexWithUV(radius, y, -z, 1 - u, 1 - u);
        out.addVertexWithUV(-radius, y, -z, u, 1 - u);
    }

    @Unique
    private static final Matrix4f opt$clip = new Matrix4f();

    @Unique
    private static final Vector4f opt$corner = new Vector4f();

    /** Whether any of what {@link #opt$disk} draws can be in the picture. */
    @Unique
    private static boolean opt$seen(int radius, boolean above) {
        opt$clip.set(GLRenderer.projectionM4f()).mul(GLRenderer.viewM4f()).mul(GLRenderer.modelM4f());
        int outside = 31;
        for (int i = 0; i < 4; i++) {
            var c = opt$clip.transform(opt$corner.set(
                    (i & 1) == 0 ? -radius : radius, above ? 100 : -100, (i & 2) == 0 ? -radius : radius, 1));
            outside &= (c.x < -c.w ? 1 : 0)
                    | (c.x > c.w ? 2 : 0)
                    | (c.y < -c.w ? 4 : 0)
                    | (c.y > c.w ? 8 : 0)
                    | (c.z < -c.w ? 16 : 0);
        }
        return outside == 0;
    }

    @Unique
    private void opt$rainbow(TessellatorShader out, float partialTick, float degrees) {
        if (world.rainbowTicks <= 0 && !(rainbowBrightness > 0)) {
            rainbowBrightness = 0;
            return;
        }
        float half = world.startingRainbowTicks * .5f;
        double d = MathHelper.deltaAngle(degrees, degrees >= 0 && degrees < 180 ? 80.0 : 280.0);
        float sun = Math.max(0f, 1f - (float) (Math.sqrt(d * d) / 90) - .5555556f) * 2.25f;
        GammaCurve.overlap("rainbow");
        var blocked = world.getBlockBiome(new TilePos(mc.thePlayer)).blockedWeathers;
        double goal = blocked.contains(world.getWeatherManager().getLastWeather())
                ? 0
                : sun * (1 - Math.abs(world.rainbowTicks + partialTick - half) / half);
        if (Double.isNaN(rainbowBrightness)) rainbowBrightness = goal;
        rainbowBrightness += (goal - rainbowBrightness) / 100 * partialTick;
        mc.textureManager
                .loadTexture("/assets/minecraft/textures/terrain/rainbow.png")
                .bind();
        out.startDrawingQuads();
        for (int band = 0; band < 10; band++) {
            int tint = Color.HSBtoRGB(band / 10f, 1, (float) (.3f * rainbowBrightness));
            float a = (float) ((.35f - .15f * Math.abs(band - 5) / 5) * rainbowBrightness);
            out.setColor4f((tint >> 16 & 255) / 255f, (tint >> 8 & 255) / 255f, (tint & 255) / 255f, a);
            opt$disk(out, 200 - 4 * band, false);
        }
        out.draw();
    }

    @Unique
    private static void opt$dawn(TessellatorShader out, float angle, float[] rgba) {
        GLRenderer.pushFrame();
        GLRenderer.setDepthMask(false);
        GLRenderer.setShader(Shaders.COLOR);
        GLRenderer.modelM4f()
                .rotateY(org.joml.Math.toRadians(-90f))
                .rotateX(org.joml.Math.toRadians(90f))
                .rotateZ(org.joml.Math.toRadians(angle <= .5f ? 0f : 180f));
        out.startDrawing(DrawMode.TRIANGLE_FAN);
        out.setColor4f(rgba[0], rgba[1], rgba[2], rgba[3]);
        out.addVertex(0, 100, 0);
        out.setColor4f(rgba[0], rgba[1], rgba[2], 0);
        for (int i = 0; i <= 16; i++) {
            float theta = i * (float) Math.PI / 8, cos = MathHelper.cos(theta);
            out.addVertex(120 * MathHelper.sin(theta), 120 * cos, -40 * cos * rgba[3]);
        }
        out.draw();
        GLRenderer.popFrame();
    }

    public void sky(float partialTick) {
        var effects = WorldTypeFXDispatcher.getInstance().getDispatch(world.getWorldType());
        if (!effects.hasSky()) return;
        GameFrame.skies++;
        float angle = world.getCelestialAngle(partialTick);
        GLRenderer.pushFrame();
        mc.worldRenderer.fogManager.setupFog(
                -1, mc.worldRenderer.farPlaneDistance, partialTick, GLRenderer.getFogState());
        GLRenderer.setShader(Shaders.COLOR_WORLD);
        var color = world.getSkyColor(mc.activeCamera, partialTick);
        GLRenderer.setDepthMask(false);
        GLRenderer.setColor3f(color.x(), color.y(), color.z());
        GLRenderer.render(skyBuffer);
        GLRenderer.popFrame();

        GLRenderer.pushFrame();
        GLRenderer.getFogState().disable();
        GLRenderer.setAlphaTest(0);
        opt$alpha();
        Lighting.disable();
        var out = GLRenderer.getTessellator();
        var sunrise = effects.getSunriseColor(angle, partialTick);
        GammaCurve.apart(true);
        if (sunrise != null) opt$dawn(out, angle, sunrise);
        GLRenderer.popFrame();

        GLRenderer.pushFrame();
        GLRenderer.setDepthMask(false);
        GLRenderer.enableState(State.BLEND);
        GLRenderer.setBlendFunc(BlendFactor.SRC_ALPHA, BlendFactor.ONE);
        float alpha = 1;
        if (world.getCurrentWeather() != null && world.getCurrentWeather() != Weathers.OVERWORLD_CLEAR) {
            var w = world.getWeatherManager();
            alpha -= w.getWeatherIntensity() * w.getWeatherPower() * 1.5f;
        }
        float degrees = angle * 360;
        GLRenderer.modelM4f().translate(0, 0, 0).rotateZ(org.joml.Math.toRadians(degrees));
        for (int i = 0; i < 2; i++) {
            boolean sun = i == 0;
            mc.textureManager
                    .loadTexture(
                            sun
                                    ? "/assets/minecraft/textures/terrain/sun.png"
                                    : "/assets/minecraft/textures/terrain/moon.png")
                    .bind();
            GLRenderer.setColor4f(1, 1, 1, alpha);
            if (opt$seen(sun ? 30 : 20, sun)) {
                out.startDrawingQuads();
                opt$disk(out, sun ? 30 : 20, sun);
                out.draw();
            }
            if (sun) opt$rainbow(out, partialTick, degrees);
        }
        float stars = world.getStarBrightness(partialTick) * alpha * alpha * alpha;
        if (stars > 0) {
            mc.textureManager
                    .loadTexture("/assets/minecraft/textures/colormap/stars/default.png")
                    .bind();
            GLRenderer.setColor4f(stars, stars, stars, stars);
            GLRenderer.render(starBuffer);
        }
        GammaCurve.apart(false);
        GLRenderer.popFrame();
    }

    public void aurora(ICamera camera, float partialTick) {
        if (world.getCelestialAngle(partialTick) < .25f) return;
        var pos = camera.getTilePos(partialTick);
        double y = camera.getY(partialTick), heat = world.getBlockTemperature(pos);
        float target = 0;
        if ((heat <= .4f || world.getSeasonManager().getCurrentSeason() == Seasons.OVERWORLD_WINTER_ENDLESS)
                && world.isChunkLoaded(new ChunkPos(pos))) {
            heat = 1 - heat / .4f;
            target = (float) heat;
        }
        double level = world.getWorldType().getYPercentage(world, (int) y);
        if ((heat <= .6f
                        || world.getSeasonManager().getCurrentSeason() == Seasons.OVERWORLD_WINTER
                        || world.getSeasonManager().getCurrentSeason() == Seasons.OVERWORLD_WINTER_ENDLESS)
                && level >= .8f) {
            level -= .8f;
            target += (level > .1f ? .1 : level);
        }
        target = Math.max(0, Math.min(1, target));
        if (Double.isNaN(targetAuroraBrightness)) auroraBrightness = target;
        targetAuroraBrightness = target;
        auroraBrightness += (target - auroraBrightness) / 100 * partialTick;
        if (auroraBrightness <= 0) return;
        GameFrame.auroras++;
        GammaCurve.overlap("aurora");
        GLRenderer.globalSetLightEnabled(false);
        GLRenderer.pushFrame();
        GLRenderer.setColor4f(1, 1, 1, (float) auroraBrightness);
        GLRenderer.setShader(Shaders.AURORA);
        var p = GLRenderer.projectionM4f();
        float fov = p.perspectiveFov();
        p.identity()
                .perspective(fov, (float) mc.gameWindow.getWidthPixels() / mc.gameWindow.getHeightPixels(), .05f, 2000);
        GLRenderer.modelM4f().translate(0, (float) -y, 0);
        GLRenderer.getFogState().disable();
        GLRenderer.setAlphaTest(0);
        opt$alpha();
        GLRenderer.disableState(State.CULL_FACE);
        GLRenderer.disableState(State.DEPTH_TEST);
        if (auroraBuffer != null) {
            mc.textureManager.bindTexture(
                    mc.textureManager.loadTexture("/assets/minecraft/textures/environment/aurora.png"));
            GLRenderer.render(auroraBuffer);
        }
        GLRenderer.popFrame();
        GLRenderer.globalSetLightEnabled(false);
    }

    @Unique
    private static double opt$wrap(double p) {
        return p - MathHelper.floor(p / 2048) * 2048;
    }

    public void clouds(float partialTick) {
        WorldTypeFX effects = WorldTypeFXDispatcher.getInstance().getDispatch(world.getWorldType());
        if (!effects.hasClouds() || mc.currentScreen instanceof ScreenPhotoMode) return;
        GameFrame.clouds++;
        boolean mesh = GameSettings.CLOUD_QUALITY.value == CloudQuality.FANCY;
        GLRenderer.pushFrame();
        if (!mesh) GLRenderer.setShader(Shaders.CLOUDS);
        GLRenderer.setLightmapCoord2i(15, 15);
        if (mesh) {
            mc.renderer.beginRenderClouds(partialTick);
            opt$volume(effects, partialTick);
        } else opt$plane(effects, partialTick);
        GLRenderer.popFrame();
        if (mesh) mc.renderer.endRenderClouds(partialTick);
    }

    @Unique
    private void opt$plane(WorldTypeFX effects, float partialTick) {
        GLRenderer.disableState(State.CULL_FACE);
        var camera = mc.activeCamera;
        float eye = (float) camera.getY(partialTick);
        var out = GLRenderer.getTessellator();
        mc.textureManager
                .loadTexture("/assets/minecraft/textures/environment/clouds.png")
                .bind();
        opt$alpha();
        var color = world.getDimensionColor(camera, partialTick);
        float u = (float) (opt$wrap(camera.getX(partialTick)
                        + org.joml.Math.lerp(lastCloudOffsetX, cloudOffsetX, partialTick) * .03f)
                / 2048);
        float v = (float) (opt$wrap(camera.getZ(partialTick)
                        + org.joml.Math.lerp(lastCloudOffsetZ, cloudOffsetZ, partialTick) * .03f)
                / 2048);
        float y = effects.getCloudHeight(world) - eye + .33f + GameSettings.CLOUD_HEIGHT.value * 128;
        out.startDrawingQuads();
        out.setColor4f(color.x(), color.y(), color.z(), .8f);
        int a = -256, b = a + 32 * (int) (512 * GameSettings.CLOUD_RENDER_DISTANCE.value);
        out.addVertexWithUV(a, y, b, a / 2048f + u, b / 2048f + v);
        out.addVertexWithUV(b, y, b, b / 2048f + u, b / 2048f + v);
        out.addVertexWithUV(b, y, a, b / 2048f + u, a / 2048f + v);
        out.addVertexWithUV(a, y, a, a / 2048f + u, a / 2048f + v);
        out.draw();
        GLRenderer.disableState(State.BLEND);
        GLRenderer.enableState(State.CULL_FACE);
    }

    @Unique
    private void opt$volume(WorldTypeFX effects, float partialTick) {
        var sun = effects.getSunriseColor(world.getCelestialAngle(partialTick), partialTick);
        var tint = world.getDimensionColor(mc.activeCamera, partialTick);
        float r = tint.x(), g = tint.y(), b = tint.z(), a = sun == null ? 0 : sun[3] * .5f;
        if (sun != null) {
            r += (sun[0] - r) * a;
            g += (sun[1] - g) * a;
            b += (sun[2] - b) * a;
        }
        GLRenderer.disableState(State.CULL_FACE);
        var camera = mc.activeCamera;
        float eye = (float) camera.getY(partialTick);
        float dx = (lastCloudOffsetX + (cloudOffsetX - lastCloudOffsetX) * partialTick) * .03f;
        float dz = (lastCloudOffsetZ + (cloudOffsetZ - lastCloudOffsetZ) * partialTick) * .03f;
        float u = (float) opt$wrap((camera.getX(partialTick) + dx) / 12);
        float v = (float) opt$wrap((camera.getZ(partialTick) + dz) / 12 + .33);
        float y = effects.getCloudHeight(world) - eye + .33f + GameSettings.CLOUD_HEIGHT.value * 128;
        if (y <= -5 || y > 5) GLRenderer.enableState(State.CULL_FACE);
        mc.textureManager
                .loadTexture("/assets/minecraft/textures/environment/clouds.png")
                .bind();
        opt$alpha();
        byte radius = (byte) Math.max(1f, 3 * GameSettings.CLOUD_RENDER_DISTANCE.value);
        if (cloudBuffer == null || cachedRadius != radius) {
            if (cloudBuffer != null) cloudBuffer.delete();
            cloudBuffer = meshFancyClouds(4, 1 / 256f, radius);
            cachedRadius = radius;
        }
        GLRenderer.modelM4f().translate(0, y, 0).scale(12, 1, 12);
        GLRenderer.setShader(Shaders.CLOUDS);
        GLRenderer.globalSetUniforms(Shaders.CLOUDS);
        GLRenderer.getShader().uniformFloat("xOffset", u);
        GLRenderer.getShader().uniformFloat("zOffset", v);
        GLRenderer.setColor3f(r, g, b);
        // Only the faces in front, as depth comes first.
        GammaCurve.apart(true);
        if (!(y <= -5 || y > 5) || !CloudRenderer.draw(u, v, radius, y < 0)) {
            GLRenderer.setColorMask(false, false, false, true);
            GLRenderer.render(cloudBuffer);
            GLRenderer.setColorMask(true, true, true, true);
            GLRenderer.render(cloudBuffer);
        }
        GammaCurve.apart(false);
    }
}
