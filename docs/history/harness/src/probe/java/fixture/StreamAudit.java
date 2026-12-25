package fixture;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;

/** Diagnostic only. Compare the world immediately around each between-tick adoption.
 * Independent game launches have different worker completion and RNG schedules. */
public final class StreamAudit {
    static final boolean ENABLED = Boolean.getBoolean("fixture.streamAudit");
    private static final List<String> rows = new ArrayList<>();
    private static World world;
    private static Thread owner;
    private static int ticks, joins, lights, calls, changes, populations, relights, randoms;
    private static State before;
    private static int depth, staged;
    private static Chunk staging;
    private static Object savedKey, savedChunk;
    private static boolean clearing, savedLight;
    private static int clears;

    public static void clear(boolean start) throws Exception {
        if (world == null) return;
        var provider = world.getChunkProvider();
        if (start) {
            if (clearing || staging != null || depth != 0 || Thread.currentThread() != owner)
                throw new AssertionError("invalid extra rebuild");
            clearing = true;
            savedKey = Scenario.field(provider, "lastQueriedChunkPos");
            savedChunk = Scenario.field(provider, "lastQueriedChunk");
            savedLight = Chunk.isLit;
            sample("clear", null);
        } else if (clearing) {
            String prior = rows.get(rows.size() - 1);
            sample("cleared", null);
            String after = rows.get(rows.size() - 1);
            if (!prior.substring(prior.indexOf(',')).equals(after.substring(after.indexOf(',')))
                    || savedKey != Scenario.field(provider, "lastQueriedChunkPos")
                    || savedChunk != Scenario.field(provider, "lastQueriedChunk")
                    || savedLight != Chunk.isLit) throw new AssertionError("extra rebuild changed live state");
            savedKey = savedChunk = null;
            clearing = false;
            clears++;
        }
    }

    // The frame publisher above audits live insertions. Staging is a
    // separate path and must leave every sampled field bit-identical.
    public static void stage(Chunk chunk, boolean start) throws Exception {
        if (world == null || chunk.world != world || Thread.currentThread() != owner) return;
        if (start) {
            if (staging != null || depth != 0) throw new AssertionError("nested staging");
            staging = chunk;
            sample("stage", chunk);
        } else {
            if (staging != chunk) throw new AssertionError("wrong staged column");
            String previous = rows.get(rows.size() - 1);
            sample("staged", chunk);
            String now = rows.get(rows.size() - 1);
            if (!previous.substring(previous.indexOf(',')).equals(now.substring(now.indexOf(','))))
                throw new AssertionError("staging changed live simulation " + previous + " / " + now);
            staging = null;
            staged++;
        }
    }

    static void start(World session) {
        world = session;
        owner = Thread.currentThread();
        rows.add(
                "event,tick,x,z,residents,populated,ordered_columns,light_steps,light_pending,joins,entities,ordered_entities,lcg,world_random");
    }

    public static void light(World w) {
        if (w == world && Thread.currentThread() == owner) lights++;
    }

    public static void join(World w) {
        if (w == world && Thread.currentThread() == owner) joins++;
    }

    public static void tick(Minecraft minecraft) throws Exception {
        if (world == null || minecraft.currentWorld != world) return;
        if (depth != 0 || Thread.currentThread() != owner) throw new AssertionError("nested tick during publication");
        ++ticks;
        sample("tick", null);
    }

    private record State(int count, int populated, int pending, String random) {}

    private static State sample(String event, Chunk column) throws Exception {
        var loaded = (Map<?, ?>) Scenario.field(world.getChunkProvider(), "loadedChunks");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        var data = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
        int count = 0, populated = 0;
        synchronized (loaded) {
            for (Object entry : loaded.values()) {
                var chunk = (Chunk) entry;
                ++count;
                if (chunk.isTerrainPopulated) ++populated;
                data.writeInt(chunk.pos.x);
                data.writeInt(chunk.pos.z);
                data.writeBoolean(chunk.isTerrainPopulated);
            }
        }
        String columns = HexFormat.of().formatHex(digest.digest());
        for (var entity : world.entities) {
            data.writeInt(entity.id);
            data.writeUTF(entity.getClass().getName());
        }
        String entities = HexFormat.of().formatHex(digest.digest());
        // Random.writeObject takes an atomic snapshot without consuming a draw.
        try (var output = new ObjectOutputStream(data)) {
            output.writeObject(world.rand);
        }
        String random = HexFormat.of().formatHex(digest.digest());
        int pending = world.getLightingEngine().pendingUpdates();
        String pos = column == null ? "," : column.pos.x + "," + column.pos.z;
        rows.add(event + "," + ticks + "," + pos + "," + count + "," + populated + "," + columns + "," + lights + ","
                + pending + "," + joins + "," + world.entities.size() + "," + entities + ","
                + Scenario.field(world, "updateLCG") + "," + random);
        return new State(count, populated, pending, random);
    }

    public static void begin(Chunk chunk) throws Exception {
        if (world == null || chunk.world != world || Thread.currentThread() != owner || depth++ != 0) return;
        // Count only the actual frame hook, excluding synchronous gameplay loads
        // and recursive neighbor requests made inside the same adoption.
        if (StackWalker.getInstance()
                .walk(s -> s.anyMatch(f -> f.getMethodName().equals("btaopt$publish"))))
            before = sample("before", chunk);
    }

    public static void end(Chunk chunk) throws Exception {
        if (world == null || chunk.world != world || Thread.currentThread() != owner || --depth != 0 || before == null)
            return;
        State after = sample("after", chunk);
        calls++;
        if (before.count != after.count) changes++;
        if (before.populated != after.populated) populations++;
        if (before.pending != after.pending) relights++;
        if (!before.random.equals(after.random)) randoms++;
        before = null;
    }

    static void finish() throws IOException {
        if (ticks == 0
                || lights == 0
                || depth != 0
                || before != null
                || staging != null
                || clearing
                || (calls > 0) != Boolean.getBoolean("btaopt.frameStreaming"))
            throw new AssertionError("incomplete stream audit");
        world = null;
        Files.write(Path.of("stream-audit.csv"), rows);
        System.out.println("STAGING_AUDIT pairs=" + staged);
        System.out.println("CLEAR_AUDIT pairs=" + clears);
        System.out.println("STREAM_AUDIT ticks=" + ticks + " lights=" + lights + " joins=" + joins + " calls=" + calls
                + " resident_changes=" + changes + " population_changes=" + populations
                + " light_changes=" + relights + " random_changes=" + randoms);
    }
}
