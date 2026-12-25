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
import net.minecraft.core.world.chunk.ChunkSection;

/**
 * Follows columns from the moment a world is left until some time after it is open
 * again. The world ticks once it is open: gravel lands, fire spreads, moss grows. So
 * blocks that differ at the end say nothing by themselves. Each column is copied when
 * it is left, when it is read from the region file and when it enters the world, and
 * every write is kept along with what caused it.
 */
public final class Reopen {
    private Reopen() {}

    /**
     * @param position in the column, see {@link #positionOf}
     * @param after the new cell, see {@link #cellOf}
     * @param isInNewWorld false if it was still in the world that is being left, or before the column was finished
     */
    private record Write(long column, int position, int after, boolean isInNewWorld, String cause) {}

    private static final int CELLS_OF_SECTION = 4096, CELLS_OF_COLUMN = 16 * CELLS_OF_SECTION;

    /** The lowest 14 bits of what BTA stores for a block. */
    private static final int ID_MASK = 0x3fff;

    // Numbers put next to each other in the bits of one. A cell has the block data in its lowest 8 bits and the block
    // id above. A position in a column is yyyyyyyyzzzzxxxx, so its upper 4 bits say which section it is in and the
    // lower 12 which cell of the section. The key of a column has x in the upper half of a long and z in the lower.

    private static int cellOf(ChunkSection section, int index) {
        if (section.blocks == null) return 0;
        int data = section.data == null || section.data.data == null ? 0 : section.data.data[index] & 255;
        return (section.blocks[index] & ID_MASK) << 8 | data;
    }

    private static int positionOf(int x, int y, int z) {
        return y << 8 | z << 4 | x;
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xffffffffL;
    }

    private static long key(Chunk chunk) {
        return key(chunk.pos.x, chunk.pos.z);
    }

    private static int xOf(long key) {
        return (int) (key >> 32);
    }

    private static int zOf(long key) {
        return (int) key;
    }

    /** All cells, by section. Null for a section of air. */
    private static int[][] copy(Chunk chunk) {
        var sections = new int[16][];
        for (int i = 0; i < 16; i++) {
            var section = chunk.getSection(i);
            if (section.blocks == null) continue;
            var cells = sections[i] = new int[CELLS_OF_SECTION];
            for (int index = 0; index < CELLS_OF_SECTION; index++) cells[index] = cellOf(section, index);
        }
        return sections;
    }

    private static int cellAt(int[][] sections, int position) {
        int[] cells = sections[position >> 12];
        return cells == null ? 0 : cells[position & 4095];
    }

    /** Everything else that a column saves, in full: items, animals, falling blocks, chests with what is in them. */
    private static List<String> contents(Chunk chunk) {
        var all = new ArrayList<String>();
        for (int i = 0; i < 16; i++)
            for (var entity : List.copyOf(chunk.getSection(i).entities)) {
                var tag = new CompoundTag();
                if (!(entity instanceof Player) && entity.save(tag)) all.add(text(tag));
            }
        for (var blockEntity : List.copyOf(chunk.tileEntityMap.values())) {
            var tag = new CompoundTag();
            blockEntity.writeToNBT(tag);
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

    /** The keys of the columns that this follows. */
    private static final Set<Long> tracked = ConcurrentHashMap.newKeySet();
    /** Copies of the columns when they were left, when they were read, and when they entered the new world. */
    private static final Map<Long, int[][]> left = new ConcurrentHashMap<>(),
            read = new ConcurrentHashMap<>(),
            entered = new ConcurrentHashMap<>();
    /** Their {@link #contents} when they were left, and when they entered the new world. */
    private static final Map<Long, List<String>> contentsLeft = new ConcurrentHashMap<>(),
            contentsEntered = new ConcurrentHashMap<>();

    private static final Queue<Write> writes = new ConcurrentLinkedQueue<>();
    private static volatile World oldWorld;
    /** The time in the new world when the first column entered it, in ticks. */
    private static volatile long openedAt;

    /** Remembers these columns. Nothing may change them any more. */
    static void leave(World world, List<Chunk> columns) {
        tracked.clear();
        left.clear();
        read.clear();
        entered.clear();
        writes.clear();
        contentsLeft.clear();
        contentsEntered.clear();
        for (Chunk chunk : columns) {
            left.put(key(chunk), copy(chunk));
            contentsLeft.put(key(chunk), contents(chunk));
        }
        oldWorld = world;
        tracked.addAll(left.keySet());
    }

    // ---- Called by the mixins, on any thread.

    public static void read(World world, int x, int z, Chunk chunk) {
        if (world == oldWorld || !tracked.contains(key(x, z))) return;
        if (chunk != null) read.put(key(x, z), copy(chunk));
    }

    public static void entered(Chunk chunk) {
        long column = key(chunk);
        if (chunk.world == oldWorld || !tracked.contains(column)) return;
        if (entered.isEmpty()) openedAt = chunk.world.getLevelData().getTotalWorldTime();
        entered.put(column, copy(chunk));
        contentsEntered.put(column, contents(chunk));
    }

    /** @param id of the new block, or {@link #SAME_BLOCK} */
    public static void write(Chunk chunk, int x, int y, int z, int id, int data) {
        long column = key(chunk);
        if (tracked.isEmpty() || !tracked.contains(column) || y < 0 || y > 255) return;
        int before = cellOf(chunk.getSection(y >> 4), positionOf(x, y & 15, z));
        int newId = id == SAME_BLOCK ? before >> 8 : id & ID_MASK;
        int after = newId << 8 | data & 255;
        if (before == after) return;
        boolean isInNewWorld = chunk.world != oldWorld && entered.containsKey(column);
        writes.add(new Write(column, positionOf(x, y, z), after, isInNewWorld, cause()));
    }

    /** In place of a block id, if only the data changes. */
    public static final int SAME_BLOCK = -1;

    /** What BTA was doing, and the first thing outside of world and column that asked for the write. */
    private static String cause() {
        List<String> methods = StackWalker.getInstance()
                .walk(stack -> stack.map(frame -> {
                            String type = frame.getClassName();
                            return type.substring(type.lastIndexOf('.') + 1) + "." + frame.getMethodName();
                        })
                        .filter(method -> !method.startsWith("Reopen.")
                                && !method.startsWith("Chunk.")
                                && !method.contains("handler$"))
                        .toList());
        String by = "?", kind = null;
        for (String method : methods) {
            if (by.equals("?") && !method.startsWith("World.")) by = method;
            if (kind != null) continue;
            if (method.endsWith(".doEnvironmentUpdate")) kind = "weather";
            else if (method.equals("World.tickPendingTicks")) kind = "scheduled";
            else if (method.equals("World.updateBlocksAndPlayCaveSounds")) kind = "random";
            else if (method.equals("World.updateEntities")) kind = "entity";
            else if (method.equals("ChunkGenerator.decorate")) {
                kind = OUTSIDE;
                by = "decoration";
            }
        }
        return (kind == null ? OUTSIDE : kind) + " " + by;
    }
    /** Not part of a tick. BTA still decorates columns that were left before their neighbours existed. */
    private static final String OUTSIDE = "outside";

    // ---- The comparison.

    private static String name(int cell) {
        return Blocks.getBlock(cell >> 8).getKey() + ":" + (cell & 255);
    }

    /** Number of cells that differ, and what is known about the first few. */
    private static int differ(String what, Map<Long, int[][]> from, Map<Long, int[][]> to, Map<String, String> causes) {
        int differing = 0;
        for (long column : from.keySet()) {
            int[][] before = from.get(column), after = to.get(column);
            if (after == null) {
                differing += CELLS_OF_COLUMN;
                System.out.println("BENCH " + what + " no column " + xOf(column) + "," + zOf(column));
                continue;
            }
            for (int position = 0; position < CELLS_OF_COLUMN; position++) {
                int cellBefore = cellAt(before, position), cellAfter = cellAt(after, position);
                if (cellBefore == cellAfter || differing++ >= 20) continue;
                String place = place(column, position);
                System.out.println("BENCH " + what + " " + place + " " + name(cellBefore) + " -> " + name(cellAfter)
                        + " " + causes.getOrDefault(place, WITHOUT_A_WRITE));
            }
        }
        return differing;
    }

    private static final String WITHOUT_A_WRITE = "without a write";

    /** The coordinates in the world. */
    private static String place(long column, int position) {
        int x = xOf(column) * 16 + (position & 15), z = zOf(column) * 16 + (position >> 4 & 15);
        return x + "," + (position >> 8) + "," + z;
    }

    /**
     * Prints how much differs. saving and loading are cells that changed on the way to and from the region file, contents
     * are columns whose entities or block entities did, and unexplained are cells that are now different without a write.
     * All of them have to be 0. The world itself did the rest, which depends on how long it has been open.
     */
    static void compare(World world) {
        tracked.clear();
        var now = new HashMap<Long, int[][]>();
        for (long column : left.keySet())
            now.put(column, copy(world.getChunkFromChunkCoords(xOf(column), zOf(column))));

        var causes = new HashMap<String, String>();
        for (Write write : writes) causes.put(place(write.column, write.position), write.cause);
        int saving = differ("saving", left, read, causes), loading = differ("loading", read, entered, causes);
        int unexplained = differ("unexplained", withWrites(entered), now, causes);

        int objects = 0, contents = 0;
        for (long column : contentsLeft.keySet()) {
            var before = contentsLeft.get(column);
            var after = contentsEntered.getOrDefault(column, List.of());
            objects += before.size();
            if (before.equals(after)) continue;
            contents++;
            System.out.println("BENCH contents " + xOf(column) + "," + zOf(column) + " " + before + " -> " + after);
        }

        int changed = 0;
        var changesByCause = new TreeMap<String, Integer>();
        for (long column : entered.keySet())
            for (int position = 0; position < CELLS_OF_COLUMN; position++)
                if (cellAt(entered.get(column), position) != cellAt(now.get(column), position)) {
                    changed++;
                    String cause = causes.getOrDefault(place(column, position), WITHOUT_A_WRITE);
                    changesByCause.merge(cause, 1, Integer::sum);
                }
        System.out.println("BENCH reopened columns=" + left.size() + " objects=" + objects + " saving=" + saving
                + " loading=" + loading + " contents=" + contents + " unexplained=" + unexplained);
        System.out.println("BENCH since then ticks=" + (world.getLevelData().getTotalWorldTime() - openedAt)
                + " changed=" + changed + " " + changesByCause);
    }

    /** These columns with everything that was written to them in the new world. That must be what is there now. */
    private static Map<Long, int[][]> withWrites(Map<Long, int[][]> columns) {
        var expected = new HashMap<Long, int[][]>();
        columns.forEach((column, sections) -> {
            var copy = new int[16][];
            for (int i = 0; i < 16; i++) if (sections[i] != null) copy[i] = sections[i].clone();
            expected.put(column, copy);
        });
        for (Write write : writes) {
            var sections = expected.get(write.column);
            if (!write.isInNewWorld || sections == null) continue;
            int section = write.position >> 12;
            if (sections[section] == null) sections[section] = new int[CELLS_OF_SECTION];
            sections[section][write.position & 4095] = write.after;
        }
        return expected;
    }
}
