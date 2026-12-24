package dev.kxnar.bta.mixin.worldgen;

import net.minecraft.core.world.generate.chunk.perlin.overworld.ChunkDecoratorOverworld;
import net.minecraft.core.world.generate.chunk.perlin.overworld.b173.ChunkDecoratorOverworldB173;
import net.minecraft.core.world.generate.chunk.perlin.overworld.retro.ChunkDecoratorOverworldRetro;
import net.minecraft.core.world.generate.feature.WorldFeatureDungeon;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Reuse WorldFeatureDungeon instances per decorator. Constructing one allocates a full
 * WeightedRandomBag of loot stacks, CompoundTags and Randoms even though ~99.9% of calls fail
 * the room check without touching loot.
 */
@Mixin(
        value = {ChunkDecoratorOverworld.class, ChunkDecoratorOverworldB173.class, ChunkDecoratorOverworldRetro.class},
        remap = false)
abstract class DungeonMixin {
    @Unique
    private final WorldFeatureDungeon[] opt$dungeons = new WorldFeatureDungeon[6];

    @Unique
    private int opt$dungeonCount;

    @Redirect(
            method = "decorate",
            at =
                    @At(
                            value = "NEW",
                            target =
                                    "(IILjava/lang/String;)Lnet/minecraft/core/world/generate/feature/WorldFeatureDungeon;"))
    private WorldFeatureDungeon opt$dungeon(int walls, int floor, String mob) {
        if (mob == null) {
            for (int i = 0; i < opt$dungeonCount; i++) {
                WorldFeatureDungeon dungeon = opt$dungeons[i];
                if (dungeon.blockIdWalls == walls && dungeon.blockIdFloor == floor) return dungeon;
            }
            if (opt$dungeonCount < opt$dungeons.length) {
                WorldFeatureDungeon dungeon = new WorldFeatureDungeon(walls, floor, null);
                opt$dungeons[opt$dungeonCount++] = dungeon;
                return dungeon;
            }
        }
        return new WorldFeatureDungeon(walls, floor, mob);
    }
}
