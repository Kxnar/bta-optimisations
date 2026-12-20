package dev.kxnar.bta.mixin;

import dev.kxnar.bta.GapIndex;
import java.util.List;
import net.minecraft.client.render.terrain.VertexBuffer;
import net.minecraft.client.render.terrain.VertexData;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;

@Mixin(value=VertexBuffer.class, remap=false)
abstract class VertexMixin {
    @Shadow @Final public List<VertexBuffer.Entry<?>> entries;
    @Unique private final GapIndex opt$gaps = new GapIndex();
    @Unique private int opt$tracked;
    @Unique private static final boolean opt$audit = Boolean.getBoolean("btaopt.audit");

    @Unique private int opt$find(long position) {
        int low = 0, high = entries.size() - 1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            long key = entries.get(mid).position;
            if (key == position) return mid;
            if (key < position) low = mid + 1;
            else high = mid - 1;
        }
        return -1;
    }

    // Keep BTA's zero- and single-entry cases, final fit check, expansion and GL upload.
    // Only advance the initial loop cursor over gaps known not to fit.
    @ModifyVariable(method="addVertexData", at=@At("STORE"), index=3, allow=1)
    private int opt$firstGap(int initial, VertexData<?> data) {
        if (opt$tracked != entries.size() || data.getClass() != TessellatorTerrainImpl.TerrainVertexData.class)
            return initial;
        int bytes = data.getBuffer().position();
        long position = opt$gaps.firstFit(bytes);
        int start = position < 0 ? entries.size()-1 : opt$find(position);
        if (start < 0) return initial;
        if (opt$audit) {
            int stock = 0;
            while (stock < entries.size()-1) {
                var e = entries.get(stock);
                if (entries.get(stock+1).position - e.position - e.size > bytes) break;
                stock++;
            }
            if (stock != start) throw new AssertionError("VBO first fit");
        }
        return start;
    }

    @Unique private void opt$gap(int index) {
        if (index < 0) return;
        var left = entries.get(index);
        if (index + 1 < entries.size())
            opt$gaps.change(left.position, left.size, entries.get(index + 1).position);
        else opt$gaps.forget(left.position);
    }

    @Redirect(method="insertAtIndex", at=@At(value="INVOKE",
            target="Ljava/util/List;add(ILjava/lang/Object;)V"), allow=1)
    private void opt$add(List<Object> list, int index, Object entry) {
        list.add(index, entry);
        opt$tracked++;
        opt$gap(index-1);
        opt$gap(index);
    }

    @Redirect(method="removeEntry", at=@At(value="INVOKE",
            target="Ljava/util/List;remove(Ljava/lang/Object;)Z"), allow=1)
    private boolean opt$remove(List<VertexBuffer.Entry<?>> list, Object key) {
        int index = key instanceof VertexBuffer.Entry<?> e && e.getClass() == VertexBuffer.Entry.class
                ? opt$find(e.position) : -1;
        if (index < 0 || list.get(index) != key) index = list.indexOf(key);
        if (index < 0) return false;
        opt$gaps.forget(list.remove(index).position);
        opt$tracked--;
        opt$gap(index-1);
        return true;
    }
}
