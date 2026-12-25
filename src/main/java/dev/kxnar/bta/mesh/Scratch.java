package dev.kxnar.bta.mesh;

import dev.kxnar.bta.site.Worker;
import java.util.Random;
import net.minecraft.client.render.LightingCache;
import net.minecraft.client.render.block.model.RenderBlocks;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.*;
import org.joml.*;

/**
 * Per-thread meshing state, including a private copy of every scratch object
 * that BTA's block models keep in shared fields. The class transformer in
 * {@link dev.kxnar.bta.site.Statics} routes a worker's field reads to these.
 */
public final class Scratch {
    /** Thrown on a worker when an answer would change the world. The section is built on the game thread. */
    static final class GameThreadOnly extends RuntimeException {
        GameThreadOnly() {
            super("needs the game thread", null, false, false);
        }
    }

    private static final GameThreadOnly DEFER = new GameThreadOnly();

    public static RuntimeException defer() {
        return DEFER;
    }

    public final RenderBlocks blocks = new RenderBlocks();
    public final LightingCache lighting = new LightingCache();
    public final TilePos cullPos = new TilePos(),
            slabPos = new TilePos(),
            layerPos = new TilePos(),
            portalPos = new TilePos();
    public final Vector3d vertex = new Vector3d();
    public final Vector3f face = new Vector3f();
    public final Vector2f uv = new Vector2f();
    public final Vector3d br = new Vector3d(),
            bl = new Vector3d(),
            tr = new Vector3d(),
            a = new Vector3d(),
            b = new Vector3d(),
            normal = new Vector3d();
    public final Random random = new Random();

    final SectionMesher mesher = new SectionMesher();
    /** The nine columns around the section being built. */
    Chunk[] near;

    int cx, cz;

    private static Scratch game;

    /** The state of the calling thread, or null if it has never built a section. */
    static Scratch current() {
        Worker w = Worker.current();
        return w == null ? game : (Scratch) w.mesher;
    }

    /** Call from a worker only. */
    public static Scratch of(Worker w) {
        var s = (Scratch) w.mesher;
        if (s == null) w.mesher = s = new Scratch();
        return s;
    }

    static Scratch game() {
        if (game == null) game = new Scratch();
        return game;
    }

    /** A column for a ChunkCache that is made during a build. */
    public static Chunk column(ChunkPosc at) {
        Scratch s = current();
        if (s == null || s.near == null) return null;
        int dx = at.x() - s.cx + 1, dz = at.z() - s.cz + 1;
        return dx < 0 || dx > 2 || dz < 0 || dz > 2 ? null : s.near[dz * 3 + dx];
    }
}
