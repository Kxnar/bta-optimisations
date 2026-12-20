package dev.kxnar.bta.mixin;

import java.util.List;
import net.minecraft.client.render.terrain.VertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=VertexBuffer.class, remap=false)
abstract class VertexMixin {
    @Redirect(method="removeEntry", at=@At(value="INVOKE",
            target="Ljava/util/List;remove(Ljava/lang/Object;)Z"), allow=1)
    private boolean opt$remove(List<VertexBuffer.Entry<?>> entries, Object key) {
        if (entries.size() >= 64 && key instanceof VertexBuffer.Entry<?> entry
                && entry.getClass() == VertexBuffer.Entry.class) {
            int low = 0, high = entries.size() - 1;
            while (low <= high) {
                int mid = (low + high) >>> 1;
                var candidate = entries.get(mid);
                if (candidate == entry) {
                    entries.remove(mid);
                    return true;
                }
                if (candidate.position < entry.position) low = mid + 1;
                else high = mid - 1;
            }
        }
        return entries.remove(key);
    }
}
