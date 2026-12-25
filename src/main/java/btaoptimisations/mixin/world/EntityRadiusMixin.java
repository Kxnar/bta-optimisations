package btaoptimisations.mixin.world;

import btaoptimisations.world.ChunkStreamer;
import java.util.List;
import net.minecraft.client.world.WorldClient;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.world.World;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The entities within a distance, which limits how many mobs there can be. BTA counts blocks where it means
 * columns, so for a radius of 128 it asks for each of 66,049 columns whether it is loaded. This goes through the
 * loaded columns instead and keeps those that BTA would have come across, in the same order.
 */
@Mixin(value = World.class, remap = false)
abstract class EntityRadiusMixin {
    @Shadow
    @Final
    private List<Entity> entityBuffer;

    @Inject(method = "getEntitiesWithinRadius", at = @At("HEAD"), cancellable = true, allow = 1)
    @SuppressWarnings("unchecked")
    private <T extends Entity> void opt$onlyLoadedColumns(
            Class<T> type, double x, double y, double z, double radius, CallbackInfoReturnable<List<T>> cir) {
        World world = (World) (Object) this;
        if (world.getClass() != WorldClient.class
                || !(world.getChunkProvider() instanceof ChunkStreamer stream)
                || !(radius >= 16 && radius <= 4096)
                || Math.abs(x) > 32000000
                || Math.abs(z) > 32000000) return;
        int x0 = MathHelper.floor(x - radius), z0 = MathHelper.floor(z - radius);
        int x1 = MathHelper.ceil(x + radius), z1 = MathHelper.ceil(z + radius);
        var positions = stream.positionsIfFewerThan((long) (x1 - x0 + 1) * (z1 - z0 + 1));
        if (positions == null) return;
        List<T> result = (List<T>) (List<?>) entityBuffer;
        result.clear();
        for (var pos : positions) {
            if (pos.x < x0 || pos.x > x1 || pos.z < z0 || pos.z > z1 || !world.isChunkLoaded(pos.x, pos.z)) continue;
            world.getChunkFromChunkCoords(pos.x, pos.z).getEntitiesWithinRadius(type, x, y, z, radius, result);
        }
        cir.setReturnValue(result);
    }
}
