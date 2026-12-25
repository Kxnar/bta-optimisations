package dev.kxnar.bta.mesh;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.client.render.block.model.generic.BlockModelGeneric;
import net.minecraft.client.render.tessellator.TessellatorTerrainImpl;
import net.minecraft.core.world.WorldSource;
import net.minecraft.core.world.pos.TilePosc;
import org.useless.dragonfly.data.block.mojang.CompiledBlockModelMojangData;
import org.useless.dragonfly.models.block.mojang.StaticBlockModelMojang;

/** The rotations of one model that have been drawn since models or textures last changed. */
public final class RotatedModels {
    private static final RotatedModel NONE = RotatedModel.none();

    public final long epoch;
    private final StaticBlockModelMojang owner;
    private final CompiledBlockModelMojangData data;
    /** Two bits for each axis and one for uvlock. */
    private final AtomicReferenceArray<RotatedModel> turned = new AtomicReferenceArray<>(128);

    /** The owner is null if its class changes how it is drawn. */
    public RotatedModels(long epoch, StaticBlockModelMojang owner, CompiledBlockModelMojangData data) {
        this.epoch = epoch;
        this.owner = owner;
        this.data = data;
    }

    private RotatedModel bake(int slot, int rx, int ry, int rz, boolean lock) {
        RotatedModel made = RotatedModel.of(owner, data, rx, ry, rz, lock);
        if (made == null) made = NONE;
        turned.set(slot, made);
        return made;
    }

    /** 0 = nothing visible, 1 = drawn, -1 = BTA has to draw this one. */
    public int draw(
            SectionQuadBuilder builder,
            BlockModelGeneric<?> source,
            TessellatorTerrainImpl out,
            WorldSource world,
            TilePosc pos,
            int rx,
            int ry,
            int rz,
            double x,
            double y,
            double z,
            boolean lock,
            boolean cull) {
        if (owner == null || ((rx | ry | rz) & ~3) != 0) return -1;
        int slot = rx | ry << 2 | rz << 4 | (lock ? 64 : 0);
        RotatedModel model = turned.get(slot);
        if (model == null) model = bake(slot, rx, ry, rz, lock);
        if (model == NONE) return -1;
        if (!RendererChoice.AUDIT) return builder.model(source, model, world, pos, x, y, z, cull, out);

        int from = out.data.getBuffer().position(), count = out.data.vertexCount;
        int r = builder.model(source, model, world, pos, x, y, z, cull, out);
        if (r < 0) return r;
        byte[] mine = new byte[out.data.getBuffer().position() - from];
        out.data.getBuffer().get(from, mine).position(from);
        out.data.vertexCount = count;
        builder.checking = true;
        try {
            owner.renderAttached(source, out, world, pos, rx, ry, rz, x, y, z, lock, cull, null);
        } finally {
            builder.checking = false;
        }
        byte[] theirs = new byte[out.data.getBuffer().position() - from];
        out.data.getBuffer().get(from, theirs);
        int at = Arrays.mismatch(mine, theirs);
        if (at >= 0)
            throw new AssertionError("model " + source.block.id() + " differs at byte " + at + " of " + theirs.length
                    + " mine " + mine.length + " turned " + slot + " at " + pos.x() + "," + pos.y() + "," + pos.z());
        if (checked.incrementAndGet() % 500000 == 0) System.out.println("AUDIT models=" + checked);
        return r;
    }

    private static final AtomicLong checked = new AtomicLong();
}
