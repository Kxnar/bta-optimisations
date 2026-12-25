package dev.kxnar.bta.mixin.world;

import dev.kxnar.bta.pacing.TickSlicer;
import dev.kxnar.bta.world.BlockCells;
import dev.kxnar.bta.world.ChunkStreamer;
import dev.kxnar.bta.world.RandomTickBands;
import dev.kxnar.bta.world.StableTickArea;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.data.gamerule.GameRules;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.sound.SoundCategory;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.chunk.provider.ChunkProvider;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.weather.Weather;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = World.class, remap = false)
abstract class RandomTicksMixin {
    @Shadow
    @Final
    public List<Player> players;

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

    @Unique
    private final StableTickArea opt$centre = new StableTickArea();

    @Unique
    private boolean opt$reuse;

    @Unique
    private final TilePos opt$tickPos = new TilePos();

    @Unique
    private static final boolean opt$auditBands = Boolean.getBoolean("btaopt.audit");

    @Unique
    private static final long[] opt$sectionReach = new long[16];

    static {
        for (int s = 0; s < 16; s++) opt$sectionReach[s] = RandomTickBands.sectionReach(s);
    }

    @Redirect(
            method = "updateBlocksAndPlayCaveSounds",
            at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;clear()V"),
            allow = 1)
    private void opt$begin(LongOpenHashSet positions) {
        if (players.getClass() == ObjectArrayList.class && players.size() == 1) {
            Player player = players.get(0);
            opt$reuse = opt$centre.reuse(
                    MathHelper.floor(player.x / 16.0), MathHelper.floor(player.z / 16.0), positions.size());
        } else {
            opt$centre.invalidate();
            opt$reuse = false;
        }
        if (!opt$reuse) positions.clear();
    }

    // Skip only the fill loop. The original iterator, loaded tests, LCG and all callbacks still run.
    @Redirect(
            method = "updateBlocksAndPlayCaveSounds",
            at = @At(value = "INVOKE", target = "Ljava/util/List;size()I"),
            allow = 1)
    private int opt$fillCount(List<?> list) {
        return opt$reuse ? 0 : list.size();
    }

    // Single chunk lookup per column, O(1) LCG skip for empty tick-band sections, and direct block reads.
    @Inject(
            method = "updateBlocksAndPlayCaveSounds",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lit/unimi/dsi/fastutil/longs/LongOpenHashSet;iterator()Lit/unimi/dsi/fastutil/longs/LongIterator;"),
            cancellable = true,
            allow = 1)
    private void opt$randomTicks(CallbackInfo ci) {
        if (((Object) this).getClass() != WorldClient.class
                || this.findingSpawnPoint
                || !(chunkProvider instanceof ChunkStreamer stream)
                || !stream.onGameThread()
                || Blocks.shouldTick[0]) return;
        World self = (World) (Object) this;
        int randomTicks = self.getGameRuleValue(GameRules.RANDOM_TICK_SPEED);
        boolean[] shouldTick = Blocks.shouldTick;
        var blocksList = Blocks.blocksList;
        TilePos tileQueryPos = opt$tickPos;
        LongIterator it = positionsToUpdate.iterator();
        while (it.hasNext()) {
            long packed = it.nextLong();
            int cX = (int) packed;
            int cZ = (int) (packed >> 32);
            TickSlicer.yieldPoint();
            Chunk chunk = stream.find(cX, cZ);
            if (chunk == null) continue;
            int chunkBlockX = cX << 4;
            int chunkBlockZ = cZ << 4;
            int lcg = this.updateLCG * 3 + 1013904223;
            this.updateLCG = lcg;
            if (this.caveSoundCounter == 0) {
                int randVal = lcg >> 2;
                int blockX = randVal & 15;
                int blockZ = randVal / 256 & 15;
                int blockY = randVal / 65536 & 0xFF;
                int id = chunk.getBlockID(blockX, blockY, blockZ);
                blockX += chunkBlockX;
                blockZ += chunkBlockZ;
                if (id == 0
                        && self.getFullBlockLightValue(blockX, blockY, blockZ) <= this.rand.nextInt(8)
                        && self.getSavedLightValue(LightLayer.Sky, blockX, blockY, blockZ) <= 0) {
                    Player closestPlayer = self.getClosestPlayer(blockX + 0.5, blockY + 0.5, blockZ + 0.5, 8.0);
                    if (closestPlayer != null
                            && closestPlayer.distanceToSqr(blockX + 0.5, blockY + 0.5, blockZ + 0.5) > 4.0) {
                        self.playSoundEffect(
                                null,
                                SoundCategory.CAVE_SOUNDS,
                                blockX + 0.5,
                                blockY + 0.5,
                                blockZ + 0.5,
                                "ambient.cave.cave",
                                0.7F,
                                0.8F + this.rand.nextFloat() * 0.2F);
                        this.caveSoundCounter = this.rand.nextInt(12000) + 6000;
                    }
                }
            }
            Weather weather = self.getCurrentWeather();
            if (weather != null) {
                lcg = this.updateLCG * 3 + 1013904223;
                this.updateLCG = lcg;
                int randVal = lcg >> 2;
                int wx = randVal & 15;
                int wz = randVal / 256 & 15;
                weather.doEnvironmentUpdate(self, this.rand, chunkBlockX + wx, chunkBlockZ + wz);
            }
            if (randomTicks <= 0) continue;
            boolean plain = chunk.getClass() == Chunk.class;
            long bands = plain && chunk instanceof RandomTickBands tb ? tb.btaopt$bands() : -1L;
            lcg = this.updateLCG;
            for (int s = 0; s < 16; s++) {
                if ((bands & opt$sectionReach[s]) == 0L) {
                    if (opt$auditBands) {
                        int tmp = lcg;
                        int yMask = 15 + (s << 4);
                        for (int i = 0; i < randomTicks; i++) {
                            tmp = tmp * 3 + 1013904223;
                            int rv = tmp >> 2;
                            int id = chunk.getBlockID(rv & 15, rv / 4096 & yMask, rv / 256 & 15);
                            if (shouldTick[id]) throw new AssertionError("section tick band false negative");
                        }
                    }
                    if (randomTicks == 3) lcg = RandomTickBands.skip3(lcg);
                    else for (int i = 0; i < randomTicks; i++) lcg = lcg * 3 + 1013904223;
                    continue;
                }
                int yMask = 15 + (s << 4);
                for (int i = 0; i < randomTicks; i++) {
                    lcg = lcg * 3 + 1013904223;
                    int rv = lcg >> 2;
                    int y = rv / 4096 & yMask;
                    if ((bands & 1L << (y >> 2)) == 0L) continue;
                    int x = rv & 15;
                    int z = rv / 256 & 15;
                    int id;
                    if (plain) {
                        ChunkSection sec = chunk.getSection(y >> 4);
                        if (sec.getClass() == ChunkSection.class) {
                            short[] ids = sec.blocks;
                            id = BlockCells.id(ids, (y & 15) << 8 | z << 4 | x);
                        } else {
                            id = chunk.getBlockID(x, y, z);
                        }
                    } else {
                        id = chunk.getBlockID(x, y, z);
                    }
                    if (shouldTick[id]) {
                        this.updateLCG = lcg;
                        blocksList[id].updateTick(
                                self, tileQueryPos.set(x + chunkBlockX, y, z + chunkBlockZ), this.rand, true);
                        lcg = this.updateLCG;
                        if (plain && chunk instanceof RandomTickBands tb) bands = tb.btaopt$bands();
                    }
                }
            }
            this.updateLCG = lcg;
        }
        ci.cancel();
    }
}
