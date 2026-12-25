package btaoptimisations.mixin.worldgen;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.core.world.generate.chunk.perlin.overworld.ChunkDecoratorOverworld;
import net.minecraft.core.world.generate.chunk.perlin.overworld.b173.ChunkDecoratorOverworldB173;
import net.minecraft.core.world.generate.chunk.perlin.overworld.retro.ChunkDecoratorOverworldRetro;
import net.minecraft.core.world.generate.feature.WorldFeatureDungeon;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * BTA tries to place a dungeon eight times in every column, and makes a new object with a list of all loot for each
 * try. Nearly all of them end up in solid stone and never look at it. The object has no memory, so one will do.
 */
@Mixin(
        value = {ChunkDecoratorOverworld.class, ChunkDecoratorOverworldB173.class, ChunkDecoratorOverworldRetro.class},
        remap = false)
abstract class DungeonMixin {
    /** One for each combination of walls and floor. */
    @Unique
    private final List<WorldFeatureDungeon> opt$dungeons = new ArrayList<>();

    @Redirect(
            method = "decorate",
            at =
                    @At(
                            value = "NEW",
                            target =
                                    "(IILjava/lang/String;)Lnet/minecraft/core/world/generate/feature/WorldFeatureDungeon;"))
    private WorldFeatureDungeon opt$reuse(int walls, int floor, String mob) {
        for (var dungeon : opt$dungeons)
            if (dungeon.blockIdWalls == walls
                    && dungeon.blockIdFloor == floor
                    && Objects.equals(dungeon.mobOverride, mob)) return dungeon;
        var dungeon = new WorldFeatureDungeon(walls, floor, mob);
        opt$dungeons.add(dungeon);
        return dungeon;
    }
}
