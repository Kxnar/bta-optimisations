package btaoptimisations.mixin.world;

import btaoptimisations.pacing.TickSlicer;
import btaoptimisations.startup.Audit;
import btaoptimisations.world.ChunkHooks;
import btaoptimisations.world.ChunkStreamer;
import btaoptimisations.world.RandomTickBands;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Random;
import java.util.stream.IntStream;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.data.gamerule.GameRules;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.sound.SoundCategory;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.weather.Weather;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Random ticks, which make grass spread and crops grow. BTA draws three cells for each of the 16 sections of
 * 361 columns in every tick, and looks up the block in each of these 17,328 cells. Here only cells within the
 * {@link RandomTickBands} of a column are looked up, and each column is looked for once and not many times.
 *
 * <p>Every random number is still drawn, in BTA's order, because all later ones depend on it.
 */
@Mixin(value = World.class, remap = false)
abstract class RandomTicksMixin {
    @Shadow
    @Final
    private LongOpenHashSet positionsToUpdate;

    @Shadow
    @Final
    private ChunkProvider chunkProvider;

    @Shadow
    protected int updateLCG;

    @Shadow
    private int caveSoundCounter;

    @Shadow
    public boolean findingSpawnPoint;

    @Shadow
    public Random rand;

    /** {@link RandomTickBands#reachableFrom} each section. */
    @Unique
    private static final long[] opt$REACHABLE =
            IntStream.range(0, 16).mapToLong(RandomTickBands::reachableFrom).toArray();

    @Unique
    private final TilePos opt$tickedPos = new TilePos();

    /** After BTA has collected the columns around the players, in place of its loop over them. */
    @Inject(
            method = "updateBlocksAndPlayCaveSounds",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;iterator()Lit/unimi/dsi/fastutil/longs/LongIterator;"),
            cancellable = true,
            allow = 1)
    private void opt$tickColumns(CallbackInfo ci) {
        World world = (World) (Object) this;
        if (world.getClass() != WorldClient.class
                || findingSpawnPoint
                || !(chunkProvider instanceof ChunkStreamer stream)
                || !stream.onGameThread()) return;
        ci.cancel();
        int ticksPerSection = world.getGameRuleValue(GameRules.RANDOM_TICK_SPEED);
        for (LongIterator positions = positionsToUpdate.iterator(); positions.hasNext(); ) {
            long position = positions.nextLong();
            TickSlicer.yieldPoint();
            int chunkX = (int) position, chunkZ = (int) (position >> 32);
            Chunk chunk = stream.find(chunkX, chunkZ);
            if (chunk == null) continue;
            int random = opt$draw();
            if (caveSoundCounter == 0) opt$playCaveSound(world, chunk, random);
            Weather weather = world.getCurrentWeather();
            if (weather != null) {
                random = opt$draw();
                weather.doEnvironmentUpdate(
                        world, rand, chunk.pos.x * 16 + (random & 15), chunk.pos.z * 16 + (random / 256 & 15));
            }
            opt$tickBlocks(world, chunk, ticksPerSection);
        }
    }

    /**
     * BTA's own random numbers for this. The callers take a few bits from different places of the number for each
     * coordinate, where dividing by 256 and by 4,096 leaves out the lowest 8 and 12 bits.
     */
    @Unique
    private int opt$draw() {
        updateLCG = updateLCG * 3 + 1013904223;
        return updateLCG >> 2;
    }

    @Unique
    private void opt$playCaveSound(World world, Chunk chunk, int random) {
        int x = random & 15, y = random / 65536 & 255, z = random / 256 & 15;
        if (chunk.getBlockID(x, y, z) != 0) return;
        x += chunk.pos.x * 16;
        z += chunk.pos.z * 16;
        if (world.getFullBlockLightValue(x, y, z) > rand.nextInt(8)
                || world.getSavedLightValue(LightLayer.Sky, x, y, z) > 0) return;
        Player player = world.getClosestPlayer(x + 0.5, y + 0.5, z + 0.5, 8);
        if (player == null || player.distanceToSqr(x + 0.5, y + 0.5, z + 0.5) <= 4) return;
        world.playSoundEffect(
                null,
                SoundCategory.CAVE_SOUNDS,
                x + 0.5,
                y + 0.5,
                z + 0.5,
                "ambient.cave.cave",
                0.7F,
                0.8F + rand.nextFloat() * 0.2F);
        caveSoundCounter = rand.nextInt(12000) + 6000;
    }

    @Unique
    private void opt$tickBlocks(World world, Chunk chunk, int ticksPerSection) {
        ChunkHooks hooks = ChunkHooks.of(chunk);
        for (int section = 0; section < 16; section++) {
            boolean nothingReacts = (hooks.btaopt$tickBands() & opt$REACHABLE[section]) == 0;
            for (int i = 0; i < ticksPerSection; i++) {
                int random = opt$draw();
                if (nothingReacts && !Audit.ON) continue;
                // Looks wrong, but has to be the same as in BTA. Java adds before it applies &, so this is not a height
                // within the section. RandomTickBands.reachableFrom has the heights that it gives.
                int y = random / 4096 & 15 + section * 16;
                boolean mayReact = (hooks.btaopt$tickBands() & RandomTickBands.bandOf(y)) != 0;
                if (!mayReact && !Audit.ON) continue;
                int x = random & 15, z = random / 256 & 15;
                int id = chunk.getBlockID(x, y, z);
                if (!Blocks.shouldTick[id]) continue;
                if (!mayReact) throw new AssertionError("missing tick band at " + y);
                opt$tickedPos.set(x + chunk.pos.x * 16, y, z + chunk.pos.z * 16);
                Blocks.blocksList[id].updateTick(world, opt$tickedPos, rand, true);
            }
        }
    }
}
