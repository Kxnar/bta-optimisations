package bench;

import com.mojang.nbt.tags.CompoundTag;
import com.mojang.nbt.tags.ListTag;
import com.mojang.nbt.tags.Tag;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.entity.player.Player;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;

/**
 * Follows columns from the moment a world is left until some time after it is open
 * again. The world ticks once it is open: gravel lands, fire spreads, moss grows. So
 * blocks that differ at the end say nothing by themselves. Each column is copied when
 * it is left, when it is read from the region file and when it enters the world, and
 * every write is kept along with what caused it.
 */
public final class Reopen {
    private Reopen() {}

    private record Write(long column, int cell, int after, boolean live, String cause) {}

    /** Block and data of every cell, by section. */
    private static int[][] copy(Chunk chunk) {
        var all = new int[16][];
        for (int i = 0; i < 16; i++) {
            var section = chunk.getSection(i);
            short[] blocks = section.blocks;
            if (blocks == null) continue;
            byte[] data = section.data == null ? null : section.data.data;
            var page = all[i] = new int[4096];
            for (int k = 0; k < 4096; k++) page[k] = (blocks[k] & 0x3fff) << 8 | (data == null ? 0 : data[k] & 255);
        }
        return all;
    }
    /** Everything else that a column saves, in full: items, animals, falling blocks, chests with what is in them. */
    private static List<String> contents(Chunk chunk) {
        var all = new ArrayList<String>();
        for (int i = 0; i < 16; i++)
            for (var entity : List.copyOf(chunk.getSection(i).entities)) {
                var tag = new CompoundTag();
                if (!(entity instanceof Player) && entity.save(tag)) all.add(text(tag));
            }
        for (var t : List.copyOf(chunk.tileEntityMap.values())) {
            var tag = new CompoundTag();
            t.writeToNBT(tag);
            all.add(text(tag));
        }
        Collections.sort(all);
        return all;
    }
    /** BTA's own text leaves out long arrays and has no fixed order. */
    private static String text(Tag<?> tag) {
        Object value = tag.getValue();
        if (value instanceof Map<?, ?> map) {
            var sorted = new TreeMap<String, String>();
            for (var entry : map.entrySet()) sorted.put(entry.getKey().toString(), text((Tag<?>) entry.getValue()));
            // BTA drops full turns when it loads an entity.
            if (map.get("Rotation") instanceof ListTag turn)
                sorted.put(
                        "Rotation",
                        turn.getValue().stream()
                                .map(t -> t.getValue() instanceof Float f ? String.valueOf(f % 360) : text(t))
                                .toList()
                                .toString());
            return sorted.toString();
        }
        if (value instanceof List<?> list)
            return list.stream().map(t -> text((Tag<?>) t)).toList().toString();
        if (value instanceof byte[] a) return Arrays.toString(a);
        if (value instanceof short[] a) return Arrays.toString(a);
        if (value instanceof long[] a) return Arrays.toString(a);
        if (value instanceof double[] a) return Arrays.toString(a);
        return String.valueOf(value);
    }

    private static int cell(int[][] all, int at) {
        return all[at >> 12] == null ? 0 : all[at >> 12][at & 4095];
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    private static final Set<Long> tracked = ConcurrentHashMap.newKeySet();
    private static final Map<Long, int[][]> left = new ConcurrentHashMap<>(),
            read = new ConcurrentHashMap<>(),
            entered = new ConcurrentHashMap<>();
    private static final Map<Long, List<String>> held = new ConcurrentHashMap<>(), found = new ConcurrentHashMap<>();
    private static final Queue<Write> writes = new ConcurrentLinkedQueue<>();
    private static volatile World old;
    private static volatile long opened;

    /** Remember these columns. Nothing may change them any more. */
    static void leave(World world, List<Chunk> columns) {
        tracked.clear();
        left.clear();
        read.clear();
        entered.clear();
        writes.clear();
        held.clear();
        found.clear();
        for (Chunk chunk : columns) {
            left.put(key(chunk.pos.x, chunk.pos.z), copy(chunk));
            held.put(key(chunk.pos.x, chunk.pos.z), contents(chunk));
        }
        old = world;
        tracked.addAll(left.keySet());
    }

    // ---- Called by the mixins, on any thread.

    public static void read(World world, int x, int z, Chunk chunk) {
        if (world == old || !tracked.contains(key(x, z))) return;
        if (chunk != null) read.put(key(x, z), copy(chunk));
    }

    public static void entered(Chunk chunk) {
        long at = key(chunk.pos.x, chunk.pos.z);
        if (chunk.world == old || !tracked.contains(at)) return;
        if (entered.isEmpty()) opened = chunk.world.getLevelData().getTotalWorldTime();
        entered.put(at, copy(chunk));
        found.put(at, contents(chunk));
    }

    public static void write(Chunk chunk, int x, int y, int z, int id, int data) {
        long at = key(chunk.pos.x, chunk.pos.z);
        if (tracked.isEmpty() || !tracked.contains(at) || y < 0 || y > 255) return;
        var section = chunk.getSection(y >> 4);
        int k = (y & 15) << 8 | z << 4 | x;
        int before = section.blocks == null
                ? 0
                : (section.blocks[k] & 0x3fff) << 8
                        | (section.data == null || section.data.data == null ? 0 : section.data.data[k] & 255);
        int after = (id < 0 ? before >> 8 : id & 0x3fff) << 8 | data & 255;
        if (before == after) return;
        writes.add(new Write(at, y << 8 | z << 4 | x, after, chunk.world != old && entered.containsKey(at), cause()));
    }

    /** What BTA was doing, and the first thing outside of world and column that asked for the write. */
    private static String cause() {
        var frames = StackWalker.getInstance()
                .walk(s -> s.map(f -> {
                            String n = f.getClassName();
                            return n.substring(n.lastIndexOf('.') + 1) + "." + f.getMethodName();
                        })
                        .filter(f -> !f.startsWith("Reopen.") && !f.startsWith("Chunk.") && !f.contains("handler$"))
                        .toList());
        String by = "?", kind = null;
        for (String f : frames) {
            if (by.equals("?") && !f.startsWith("World.")) by = f;
            if (kind != null) continue;
            if (f.endsWith(".doEnvironmentUpdate")) kind = "weather";
            else if (f.equals("World.tickPendingTicks")) kind = "scheduled";
            else if (f.equals("World.updateBlocksAndPlayCaveSounds")) kind = "random";
            else if (f.equals("World.updateEntities")) kind = "entity";
            else if (f.equals("ChunkGenerator.decorate")) {
                kind = OUTSIDE;
                by = "decoration";
            }
        }
        return (kind == null ? OUTSIDE : kind) + " " + by;
    }
    /** Not part of a tick. BTA still decorates columns that were left before their neighbours existed. */
    private static final String OUTSIDE = "outside";

    // ----

    private static String name(int cell) {
        return Blocks.getBlock(cell >> 8).getKey() + ":" + (cell & 255);
    }

    /** Number of cells that differ, and what is known about the first few. */
    private static int differ(String what, Map<Long, int[][]> from, Map<Long, int[][]> to, Map<String, String> causes) {
        int n = 0;
        for (var entry : from.entrySet()) {
            int[][] a = entry.getValue(), b = to.get(entry.getKey());
            if (b == null) {
                n += 65536;
                System.out.println(
                        "BENCH " + what + " no column " + (entry.getKey() >> 32) + "," + (int) (long) entry.getKey());
                continue;
            }
            for (int at = 0; at < 65536; at++)
                if (cell(a, at) != cell(b, at) && n++ < 20)
                    System.out.println("BENCH " + what + " " + place(entry.getKey(), at) + " " + name(cell(a, at))
                            + " -> " + name(cell(b, at)) + " "
                            + causes.getOrDefault(place(entry.getKey(), at), "without a write"));
        }
        return n;
    }

    private static String place(long column, int at) {
        return ((int) (column >> 32) * 16 + (at & 15)) + "," + (at >> 8) + "," + ((int) column * 16 + (at >> 4 & 15));
    }

    /**
     * saving and loading are cells that changed on the way to and from the region
     * file, contents are columns whose entities or block entities did, and unexplained
     * are cells that are now different without a write. All of them have to be 0.
     * The world itself did the rest, which depends on how long it has been open.
     */
    static void compare(World world) {
        tracked.clear();
        var now = new HashMap<Long, int[][]>();
        for (long k : left.keySet()) now.put(k, copy(world.getChunkFromChunkCoords((int) (k >> 32), (int) k)));
        // Put the recorded writes on top of what entered the world. That must give what is there now.
        var expected = new HashMap<Long, int[][]>();
        for (var entry : entered.entrySet()) {
            var pages = new int[16][];
            for (int i = 0; i < 16; i++) if (entry.getValue()[i] != null) pages[i] = entry.getValue()[i].clone();
            expected.put(entry.getKey(), pages);
        }
        var causes = new HashMap<String, String>();
        for (Write w : writes) {
            causes.put(place(w.column, w.cell), w.cause);
            var pages = expected.get(w.column);
            if (!w.live || pages == null) continue;
            if (pages[w.cell >> 12] == null) pages[w.cell >> 12] = new int[4096];
            pages[w.cell >> 12][w.cell & 4095] = w.after;
        }
        int saving = differ("saving", left, read, causes), loading = differ("loading", read, entered, causes);
        int unexplained = differ("unexplained", expected, now, causes);
        int objects = 0, contents = 0;
        for (var entry : held.entrySet()) {
            var a = entry.getValue();
            var b = found.getOrDefault(entry.getKey(), List.of());
            objects += a.size();
            if (a.equals(b)) continue;
            contents++;
            System.out.println("BENCH contents " + (entry.getKey() >> 32) + "," + (int) (long) entry.getKey() + " " + a
                    + " -> " + b);
        }
        int changed = 0;
        var why = new TreeMap<String, Integer>();
        for (var entry : entered.entrySet())
            for (int at = 0; at < 65536; at++)
                if (cell(entry.getValue(), at) != cell(now.get(entry.getKey()), at)) {
                    changed++;
                    why.merge(causes.getOrDefault(place(entry.getKey(), at), "without a write"), 1, Integer::sum);
                }
        System.out.println("BENCH reopened columns=" + left.size() + " objects=" + objects + " saving=" + saving
                + " loading=" + loading + " contents=" + contents + " unexplained=" + unexplained);
        System.out.println("BENCH since then ticks=" + (world.getLevelData().getTotalWorldTime() - opened) + " changed="
                + changed + " " + why);
    }
}
