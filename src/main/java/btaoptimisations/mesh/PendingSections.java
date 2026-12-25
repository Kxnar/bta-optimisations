package btaoptimisations.mesh;

import java.util.AbstractList;
import java.util.Collections;
import java.util.Iterator;
import net.minecraft.client.render.terrain.ChunkRenderer;

/**
 * Stands in for BTA's list of dirty sections. BTA only adds to it and shows its size, and {@link MeshScheduler} keeps
 * track by itself.
 */
public final class PendingSections extends AbstractList<ChunkRenderer> {
    private final MeshScheduler meshes;

    public PendingSections(MeshScheduler meshes) {
        this.meshes = meshes;
    }

    @Override
    public int size() {
        return meshes.outdatedSections();
    }

    @Override
    public ChunkRenderer get(int i) {
        throw new IndexOutOfBoundsException(i);
    }

    @Override
    public boolean add(ChunkRenderer r) {
        meshes.blocksChanged(r);
        return true;
    }

    @Override
    public boolean remove(Object r) {
        return false;
    }

    @Override
    public boolean contains(Object r) {
        return true;
    }

    @Override
    public void clear() {}

    @Override
    public Iterator<ChunkRenderer> iterator() {
        return Collections.emptyIterator();
    }
}
