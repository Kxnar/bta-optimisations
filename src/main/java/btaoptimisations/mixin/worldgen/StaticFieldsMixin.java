package btaoptimisations.mixin.worldgen;

import org.spongepowered.asm.mixin.Mixin;

/**
 * BTA keeps some of its working memory in static fields, so two threads must never run the same code. These
 * patches are empty. They only name the classes in which {@link btaoptimisations.startup.StaticFieldRewriter} gives
 * every thread a copy of such fields. The first half is for making worlds on several threads, the second for
 * making meshes.
 */
final class StaticFieldsMixin {
    private StaticFieldsMixin() {}

    @Mixin(
            targets = {
                "net.minecraft.core.block.BlockLogicFallingBlock",
                "net.minecraft.core.block.BlockLogicLeavesBase",
                "net.minecraft.core.block.BlockLogicFluidFlowing",
                "net.minecraft.core.block.BlockLogicThermalVent",
                "net.minecraft.core.NextTickListEntry",
                "net.minecraft.core.entity.Entity",
                "net.minecraft.core.world.chunk.Chunk",
                "net.minecraft.core.world.generate.chunk.ChunkFeatureDecorator",
                "net.minecraft.core.world.generate.chunk.perlin.overworld.ChunkDecoratorOverworld",
                "net.minecraft.core.world.generate.chunk.perlin.overworld.b173.ChunkDecoratorOverworldB173",
                "net.minecraft.core.world.generate.chunk.perlin.overworld.retro.ChunkDecoratorOverworldRetro",
                "net.minecraft.core.world.generate.chunk.perlin.nether.b173.ChunkDecoratorNetherB173"
            },
            remap = false)
    abstract static class World {}

    @Mixin(
            targets = {
                "net.minecraft.client.render.block.model.BlockModelRail",
                "net.minecraft.client.render.block.model.BlockModelAxisAligned",
                "net.minecraft.client.render.block.model.BlockModelFenceThin",
                "net.minecraft.client.render.block.model.BlockModelFenceGate",
                "net.minecraft.client.render.block.model.BlockModelFluid",
                "net.minecraft.client.render.block.model.BlockModelStairs",
                "net.minecraft.client.render.block.model.BlockModelVeryRotatable",
                "net.minecraft.client.render.block.model.BlockModelFence",
                "net.minecraft.client.render.block.model.BlockModelTrapDoor",
                "net.minecraft.client.render.block.model.BlockModelCrossedSquares",
                "net.minecraft.client.render.block.model.BlockModelFullyRotatable",
                "net.minecraft.client.render.block.model.BlockModelFire",
                "net.minecraft.client.render.block.model.BlockModelCrossedSquaresRotatable",
                "net.minecraft.client.render.block.model.BlockModelStandard",
                "net.minecraft.client.render.block.model.BlockModelWireRedstone",
                "net.minecraft.client.render.block.model.BlockModelDoor",
                "net.minecraft.client.render.block.model.BlockModelLeaves",
                "net.minecraft.client.render.block.model.generic.BlockModelGeneric",
                "net.minecraft.client.render.block.model.generic.BlockModelGenericSlab",
                "net.minecraft.client.render.block.model.generic.BlockModelGenericLayer",
                "net.minecraft.client.render.block.model.generic.BlockModelGenericMatcher",
                "net.minecraft.client.render.block.model.generic.BlockModelGenericPortal",
                "org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang"
            },
            remap = false)
    abstract static class Meshes {}
}
