package dev.kxnar.bta.vulkan;

import java.util.Random;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.renderer.BlendFactor;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.client.render.renderer.State;
import net.minecraft.client.render.tessellator.TessellatorShader;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.weather.IPrecipitation;

/** One ordered stream of crossed planes, using the live per-column heights,
 * biome and light. The renderer's random stream is observable by effects. */
public final class PrecipitationRenderer {
    private final TilePos cursor = new TilePos();

    public void draw(Minecraft minecraft, int tick, float t, Random rng) {
        var world = minecraft.currentWorld;
        if (world == null) return;
        var weather = world.getCurrentWeather();
        if (!(weather instanceof IPrecipitation rain)) return;
        var camera = minecraft.activeCamera;
        int x0 = MathHelper.floor(camera.getX()), z0 = MathHelper.floor(camera.getZ());
        int y = MathHelper.floor(camera.getY());
        var sink = GLRenderer.getTessellator();
        var state = world.getWeatherManager();
        GLRenderer.pushFrame();
        GLRenderer.setShader(Shaders.WORLD);
        GLRenderer.setLightmapCoord2i(15, 15);
        GLRenderer.disableState(State.CULL_FACE);
        GLRenderer.enableState(State.BLEND);
        GLRenderer.setBlendFunc(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA);
        minecraft
                .textureManager
                .loadTexture(rain.getPrecipitationTexturePath(state.getWeatherPower(), state.getWeatherIntensity()))
                .bind();
        double cx = camera.getX(t), cy = camera.getY(t), cz = camera.getZ(t);
        sink.startDrawingQuads();
        for (int x = x0 - 10; x <= x0 + 10; x++)
            for (int z = z0 - 10; z <= z0 + 10; z++) {
                int floor = Math.max(0, world.findTopSolidBlock(x, z));
                cursor.set(x, floor, z);
                if (world.getBlockBiome(cursor).blockedWeathers.contains(weather) || floor >= y + 10) continue;
                long seed = (x * x) * 3121L + x * 45238971L + (z * z) * 418711L + z * 13761L;
                rng.setSeed(seed);
                double dx = x + .5 - cx, dz = z + .5 - cz;
                float distance = MathHelper.sqrt(dx * dx + dz * dz) / 10f;
                float fade = 1f - distance * distance;
                float brightness = minecraft.fullbright ? 1f : world.getLightBrightness(cursor);
                float u = 0, v = 0, scroll, alpha;
                var kind = rain.getPrecipitationType();
                switch (kind) {
                    case SNOW_LIKE -> {
                        float time = tick + t;
                        scroll = ((tick & 511) + t) / 512f;
                        u = rng.nextFloat() + time * .01f * (float) rng.nextGaussian();
                        v = rng.nextFloat() + time * (float) rng.nextGaussian() * .001f;
                        alpha = (fade * .3f + .5f) * state.getWeatherIntensity() * state.getWeatherPower();
                    }
                    case RAIN_LIKE, INVERTED_RAIN_LIKE -> {
                        scroll = (((seed + tick) & 31L) + t) / 32f * (3f + rng.nextFloat());
                        if (kind == IPrecipitation.Type.INVERTED_RAIN_LIKE) scroll = -scroll;
                        alpha = (fade * .5f + .5f)
                                * Math.max(state.getWeatherIntensity() - .1f, 0f)
                                * state.getWeatherPower();
                    }
                    default -> throw new IllegalStateException("Unknown precipitation " + kind);
                }
                sink.setColor4f(brightness, brightness, brightness, alpha);
                sink.setTranslation(-cx, -cy, -cz);
                int low = Math.max(y - 10, floor), high = y + 10;
                double bottom = low * .25 + scroll + v, top = high * .25 + scroll + v;
                plane(sink, x, z + .5, x + 1.0, z + .5, low, high, u, bottom, top);
                plane(sink, x + .5, z, x + .5, z + 1.0, low, high, u, bottom, top);
                sink.setTranslation(0, 0, 0);
            }
        sink.draw();
        GameFrame.rain++;
        GLRenderer.popFrame();
    }

    private static void plane(
            TessellatorShader out,
            double x,
            double z,
            double a,
            double b,
            int low,
            int high,
            double u,
            double bottom,
            double top) {
        out.addVertexWithUV(x, low, z, u, bottom);
        out.addVertexWithUV(a, low, b, u + 1, bottom);
        out.addVertexWithUV(a, high, b, u + 1, top);
        out.addVertexWithUV(x, high, z, u, top);
    }
}
