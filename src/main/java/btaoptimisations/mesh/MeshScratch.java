package btaoptimisations.mesh;

import btaoptimisations.threads.Worker;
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
 * What one thread needs to build meshes. Half of it are the objects that BTA's block models keep in static fields to
 * use them again and again. With several threads each needs its own: {@link btaoptimisations.threads.PerThreadState}
 * exchanges the fields for these.
 */
public final class MeshScratch {
    public final SectionMesher mesher = new SectionMesher();

    // ---- The columns that the current section may be built from.

    /** The column of the section and the ones around it, by z and then x. Null between two sections. */
    private Chunk[] neighbours;

    /** The chunk coordinates of the column in the middle. */
    private int chunkX, chunkZ;

    void begin(Chunk[] neighbours, int chunkX, int chunkZ) {
        this.neighbours = neighbours;
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
    }

    void end() {
        neighbours = null;
    }

    /** One of the columns that the calling thread builds a section from, or null if this is not one of them. */
    public static Chunk column(ChunkPosc pos) {
        var scratch = current();
        if (scratch == null || scratch.neighbours == null) return null;
        int x = pos.x() - scratch.chunkX + 1, z = pos.z() - scratch.chunkZ + 1;
        return x < 0 || x > 2 || z < 0 || z > 2 ? null : scratch.neighbours[z * 3 + x];
    }

    /** Thrown on a worker if a model needs something that only the game thread may do. */
    static final class NeedsGameThread extends RuntimeException {
        private NeedsGameThread() {
            // Without a stack trace, as this is no failure and can happen often.
            super("this section has to be built on the game thread", null, false, false);
        }
    }

    private static final NeedsGameThread NEEDS_GAME_THREAD = new NeedsGameThread();

    /** To be thrown on a worker. The game thread then builds the section instead. */
    public static RuntimeException needsGameThread() {
        return NEEDS_GAME_THREAD;
    }

    // ---- One of these for each thread.

    private static MeshScratch ofGameThread;

    static MeshScratch ofGameThread() {
        if (ofGameThread == null) ofGameThread = new MeshScratch();
        return ofGameThread;
    }

    /** To be called on that worker only. */
    public static MeshScratch of(Worker worker) {
        var scratch = (MeshScratch) worker.meshScratch;
        if (scratch == null) worker.meshScratch = scratch = new MeshScratch();
        return scratch;
    }

    /** That of the calling thread, or null if it has never built a section. */
    static MeshScratch current() {
        Worker worker = Worker.current();
        return worker == null ? ofGameThread : (MeshScratch) worker.meshScratch;
    }

    // ---- In place of BTA's static fields.

    public final RenderBlocks renderBlocks = new RenderBlocks();
    public final LightingCache lightingCache = new LightingCache();
    public final TilePos genericQuery = new TilePos();
    public final TilePos slabQuery = new TilePos();
    public final TilePos layerQuery = new TilePos();
    public final TilePos portalQuery = new TilePos();
    public final Vector3d vertexPosition = new Vector3d();
    public final Vector3f faceVector = new Vector3f();
    public final Vector2f vertexUv = new Vector2f();
    public final Vector3d fluidBr = new Vector3d();
    public final Vector3d fluidBl = new Vector3d();
    public final Vector3d fluidTr = new Vector3d();
    public final Vector3d fluidA = new Vector3d();
    public final Vector3d fluidB = new Vector3d();
    public final Vector3d fluidNormal = new Vector3d();
    public final Random modelRandom = new Random();
}
