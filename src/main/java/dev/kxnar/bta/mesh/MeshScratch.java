package dev.kxnar.bta.mesh;

import dev.kxnar.bta.threads.Worker;
import java.util.Random;
import net.minecraft.client.render.LightingCache;
import net.minecraft.client.render.block.model.RenderBlocks;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.ChunkPosc;
import net.minecraft.core.world.pos.TilePos;
import org.joml.Vector2f;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Per-thread meshing state, including a private copy of every scratch object
 * that BTA's block models keep in shared fields. {@link dev.kxnar.bta.threads.PerThreadState} hands them to BTA's code.
 */
public final class MeshScratch {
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

    public final RenderBlocks renderBlocks = new RenderBlocks();
    public final LightingCache lightingCache = new LightingCache();
    public final TilePos genericQuery = new TilePos(),
            slabQuery = new TilePos(),
            layerQuery = new TilePos(),
            portalQuery = new TilePos();
    public final Vector3d vertexPosition = new Vector3d();
    public final Vector3f faceVector = new Vector3f();
    public final Vector2f vertexUv = new Vector2f();
    public final Vector3d fluidBr = new Vector3d(),
            fluidBl = new Vector3d(),
            fluidTr = new Vector3d(),
            fluidA = new Vector3d(),
            fluidB = new Vector3d(),
            fluidNormal = new Vector3d();
    public final Random modelRandom = new Random();

    public final SectionMesher mesher = new SectionMesher();
    /** The nine columns around the section being built. */
    Chunk[] near;

    int cx, cz;

    private static MeshScratch game;

    /** The state of the calling thread, or null if it has never built a section. */
    static MeshScratch current() {
        Worker worker = Worker.current();
        return worker == null ? game : (MeshScratch) worker.meshScratch;
    }

    /** Call from a worker only. */
    public static MeshScratch of(Worker worker) {
        var scratch = (MeshScratch) worker.meshScratch;
        if (scratch == null) worker.meshScratch = scratch = new MeshScratch();
        return scratch;
    }

    static MeshScratch game() {
        if (game == null) game = new MeshScratch();
        return game;
    }

    /** A column for a ChunkCache that is made during a build. */
    public static Chunk column(ChunkPosc pos) {
        MeshScratch scratch = current();
        if (scratch == null || scratch.near == null) return null;
        int dx = pos.x() - scratch.cx + 1, dz = pos.z() - scratch.cz + 1;
        return dx < 0 || dx > 2 || dz < 0 || dz > 2 ? null : scratch.near[dz * 3 + dx];
    }
}
