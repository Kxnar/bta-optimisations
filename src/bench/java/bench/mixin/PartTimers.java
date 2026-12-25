package bench.mixin;

import static bench.Parts.Part.*;
import static bench.Parts.enter;
import static bench.Parts.leave;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.hud.HudIngame;
import net.minecraft.client.gui.toasts.GuiElementToastsHud;
import net.minecraft.client.render.LightmapHelper;
import net.minecraft.client.render.ParticleEngine;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.TextureManager;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.camera.ICamera;
import net.minecraft.client.render.window.GameWindowGLFW;
import net.minecraft.client.sound.SoundEngine;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.entity.Mob;
import net.minecraft.core.world.SpawnerMobs;
import net.minecraft.core.world.World;
import net.minecraft.core.world.config.spawning.SpawnerConfig;
import org.joml.Vector3d;
import org.spongepowered.asm.mixin.Mixin;

/** Measures the parts of a frame for {@link bench.Parts}. */
abstract class PartTimers {
    @Mixin(value = Minecraft.class, remap = false)
    abstract static class Game {
        @WrapMethod(method = "runTick")
        private void bench$tick(Operation<Void> run) {
            enter(TICK);
            run.call();
            leave(TICK);
        }
    }

    @Mixin(value = WorldClient.class, remap = false)
    abstract static class Tiles {
        @WrapMethod(method = "updateTileEntities")
        private void bench$tiles(Operation<Void> run) {
            enter(TILES);
            run.call();
            leave(TILES);
        }
    }

    @Mixin(value = World.class, remap = false)
    abstract static class Worlds {
        @WrapMethod(method = "updateEntities")
        private void bench$entities(Operation<Void> run) {
            enter(ENTITIES);
            run.call();
            leave(ENTITIES);
        }

        @WrapMethod(method = "tick")
        private void bench$world(Operation<Void> run) {
            enter(WORLD);
            run.call();
            leave(WORLD);
        }

        @WrapMethod(method = "tickPendingTicks")
        private boolean bench$pending(boolean all, Operation<Boolean> run) {
            enter(PENDING);
            boolean more = run.call(all);
            leave(PENDING);
            return more;
        }

        @WrapMethod(method = "updateBlocksAndPlayCaveSounds")
        private void bench$blocks(Operation<Void> run) {
            enter(BLOCKS);
            run.call();
            leave(BLOCKS);
        }

        @WrapMethod(method = "randomDisplayUpdates(III)V")
        private void bench$display(int x, int y, int z, Operation<Void> run) {
            enter(DISPLAY);
            run.call(x, y, z);
            leave(DISPLAY);
        }

        @WrapMethod(method = "updatingLighting")
        private boolean bench$light(Operation<Boolean> run) {
            enter(LIGHT);
            boolean more = run.call();
            leave(LIGHT);
            return more;
        }
    }

    @Mixin(value = SpawnerMobs.class, remap = false)
    abstract static class Spawns {
        @WrapMethod(method = "performSpawning")
        private static int bench$spawn(World world, SpawnerConfig config, Operation<Integer> run) {
            enter(SPAWN);
            int spawned = run.call(world, config);
            leave(SPAWN);
            return spawned;
        }
    }

    @Mixin(value = ParticleEngine.class, remap = false)
    abstract static class Particles {
        @WrapMethod(method = "tick")
        private void bench$particles(Operation<Void> run) {
            enter(PARTICLES);
            run.call();
            leave(PARTICLES);
        }
    }

    @Mixin(value = TextureManager.class, remap = false)
    abstract static class Pictures {
        @WrapMethod(method = "updateDynamicTextures")
        private void bench$pictures(boolean paused, Operation<Void> run) {
            enter(PICTURES);
            run.call(paused);
            leave(PICTURES);
        }
    }

    @Mixin(value = GameWindowGLFW.class, remap = false)
    abstract static class Windows {
        @WrapMethod(method = "update")
        private void bench$window(Operation<Void> run) {
            enter(WINDOW);
            run.call();
            leave(WINDOW);
        }
    }

    @Mixin(value = WorldRenderer.class, remap = false)
    abstract static class Scenes {
        @WrapMethod(method = "renderWorld")
        private void bench$scene(float partialTicks, long end, Operation<Void> run) {
            enter(SCENE);
            run.call(partialTicks, end);
            leave(SCENE);
        }
    }

    @Mixin(value = WorldRenderer.class, remap = false)
    abstract static class Draws {
        @WrapMethod(method = "updateCameraAndRender")
        private void bench$draw(float partialTicks, Operation<Void> run) {
            enter(DRAW);
            run.call(partialTicks);
            leave(DRAW);
        }
    }

    @Mixin(targets = "btaoptimisations.pacing.TickSlicer", remap = false)
    abstract static class Slices {
        @WrapMethod(method = "slice")
        private static void bench$slice(float partialTicks, float ticksPerSecond, Operation<Void> run) {
            enter(SLICE);
            run.call(partialTicks, ticksPerSecond);
            leave(SLICE);
        }
    }

    @Mixin(targets = "btaoptimisations.world.ChunkStreamer", remap = false)
    abstract static class Publish {
        @WrapMethod(method = "frame")
        private void bench$publish(Operation<Void> run) {
            enter(PUBLISH);
            run.call();
            leave(PUBLISH);
        }
    }

    @Mixin(targets = "btaoptimisations.vulkan.TerrainRenderer", remap = false)
    abstract static class Terrain {
        @WrapMethod(method = "solid(Lnet/minecraft/core/world/World;Lorg/joml/Vector3d;)I")
        private static int bench$terrain(World world, Vector3d eye, Operation<Integer> run) {
            enter(TERRAIN);
            int sections = run.call(world, eye);
            leave(TERRAIN);
            return sections;
        }
    }

    @Mixin(value = LightmapHelper.class, remap = false)
    abstract static class Glows {
        @WrapMethod(method = "update")
        private void bench$glow(float partialTicks, Operation<Void> run) {
            enter(GLOW);
            run.call(partialTicks);
            leave(GLOW);
        }
    }

    @Mixin(value = GuiElementToastsHud.class, remap = false)
    abstract static class Toasts {
        @WrapMethod(method = "render")
        private void bench$toasts(float partialTicks, Operation<Void> run) {
            enter(TOASTS);
            run.call(partialTicks);
            leave(TOASTS);
        }
    }

    @Mixin(value = RenderGlobal.class, remap = false)
    abstract static class Meshes {
        @WrapMethod(method = "updateDirtyChunks")
        private boolean bench$meshes(ICamera eye, Operation<Boolean> run) {
            enter(MESHES);
            boolean done = run.call(eye);
            leave(MESHES);
            return done;
        }
    }

    @Mixin(value = HudIngame.class, remap = false)
    abstract static class Huds {
        @WrapMethod(method = "renderGameOverlay")
        private void bench$hud(float partialTicks, boolean screen, int x, int y, Operation<Void> run) {
            enter(HUD);
            run.call(partialTicks, screen, x, y);
            leave(HUD);
        }
    }

    @Mixin(value = SoundEngine.class, remap = false)
    abstract static class Sounds {
        @WrapMethod(method = "updateListener")
        private void bench$sound(Mob ears, float partialTicks, Operation<Void> run) {
            enter(SOUND);
            run.call(ears, partialTicks);
            leave(SOUND);
        }
    }
}
