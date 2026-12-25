package fixture;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.pos.ChunkSectionTilePosc;

/** A sparse overlay for the population oracle. Never substitute a value for a game read. */
public final class PopulationShadow implements AutoCloseable {
    private static final ThreadLocal<PopulationShadow> CURRENT = new ThreadLocal<>();
    private final IdentityHashMap<ChunkSection, Map<Integer, Integer>> changed = new IdentityHashMap<>();
    private final Checks order;
    private final Random items = new Random(260757);
    private int itemDraws;

    public static double itemRandom() {
        var trace = CURRENT.get();
        if (trace == null) return Math.random();
        trace.itemDraws++;
        return trace.items.nextDouble();
    }

    private int writes, reads, overwrites;

    PopulationShadow() throws Exception {
        order = new Checks();
        if (CURRENT.get() != null) throw new AssertionError("nested population trace");
        CURRENT.set(this);
    }

    private static int key(ChunkSectionTilePosc p, boolean data) {
        return (data ? 4096 : 0) | p.y() << 8 | p.z() << 4 | p.x();
    }

    public static void write(ChunkSection section, ChunkSectionTilePosc p, int input, boolean data) {
        var trace = CURRENT.get();
        if (trace == null || !p.inBounds() || (data && section.blocks == null)) return;
        int key = key(p, data), value = input & (data ? 255 : 0x3fff);
        var page = trace.changed.computeIfAbsent(section, unused -> new HashMap<>());
        if (page.put(key, value) != null) trace.overwrites++;
        trace.writes++;
        try {
            var out = trace.order.data;
            out.writeInt(section.chunk.pos.x);
            out.writeInt(section.chunk.pos.z);
            out.writeInt(section.yPosition);
            out.writeInt(key);
            out.writeInt(input);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void read(ChunkSection section, ChunkSectionTilePosc p, int value, boolean data) {
        var trace = CURRENT.get();
        if (trace == null || !p.inBounds()) return;
        var page = trace.changed.get(section);
        if (page == null) return;
        Integer expected = page.get(key(p, data));
        if (expected == null) return;
        if (expected != value) throw new AssertionError("read after population write");
        trace.reads++;
    }

    public void close() {
        CURRENT.remove();
        for (var section : changed.entrySet()) {
            var s = section.getKey();
            for (var entry : section.getValue().entrySet()) {
                int key = entry.getKey(), i = key & 4095;
                int actual = key >= 4096
                        ? (s.data == null ? 0 : s.data.data[i] & 255)
                        : (s.blocks == null ? 0 : s.blocks[i] & 0x3fff);
                if (actual != entry.getValue()) throw new AssertionError("incorrect published cell");
            }
        }
        if (writes < 100 || reads < 10 || changed.size() < 2) throw new AssertionError("empty population trace");
        System.out.println("FIXTURE population writes=" + writes + " overwrites=" + overwrites + " reads=" + reads
                + " sections=" + changed.size());
        System.out.println("FIXTURE population item draws=" + itemDraws);
        order.report("overlay-writes");
    }
}
