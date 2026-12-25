package dev.kxnar.bta;

import com.mojang.nbt.NbtIo;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.zip.InflaterInputStream;
import net.minecraft.core.world.chunk.reader.ChunkReaderVersion3;

/**
 * Offline shadow only. Compare an exterior face graph against an independent
 * six-neighbour flood of every loaded voxel. This cannot certify occlusion of
 * a live mesh (openings, incomplete neighbours, clip planes and camera origin).
 */
public final class SectionGraphCheck {
    private static final int[] STEP = {-1, 1, -16, 16, -256, 256};
    private static final int[] FACE = new int[4096];

    static {
        for (int i = 0; i < 4096; i++)
            for (int axis = 0; axis < 3; axis++) {
                int coordinate = (i >> (axis * 4)) & 15;
                if (coordinate == 0) FACE[i] |= 1 << (2 * axis);
                if (coordinate == 15) FACE[i] |= 2 << (2 * axis);
            }
    }

    // Store all face pairs connected through each distinct open component.
    static int[] links(byte[] cells, int start, int[] todo) {
        int[] exits = new int[6];
        int free = 0;
        for (int i = 0; i < 4096; i++) free += cells[start + i];
        if (free == 4096) Arrays.fill(exits, 63);
        if (free == 4096 || free == 0) return exits;
        BitSet seen = new BitSet(4096);
        for (int i = 0; i < 4096; i++) {
            if (FACE[i] == 0 || cells[start + i] == 0 || seen.get(i)) continue;
            seen.set(i);
            int n = 1, faces = 0;
            todo[0] = i;
            for (int j = 0; j < n; j++) {
                int p = todo[j];
                faces |= FACE[p];
                for (int d = 0; d < 6; d++) {
                    if ((FACE[p] & (1 << d)) != 0) continue;
                    int next = p + STEP[d];
                    if (cells[start + next] != 0 && !seen.get(next)) {
                        seen.set(next);
                        todo[n++] = next;
                    }
                }
            }
            for (int d = 0; d < 6; d++) if ((faces & (1 << d)) != 0) exits[d] |= faces;
        }
        return exits;
    }

    private static void check(List<ChunkReaderVersion3> area) {
        int minX = area.stream().mapToInt(ChunkReaderVersion3::getX).min().orElseThrow();
        int minZ = area.stream().mapToInt(ChunkReaderVersion3::getZ).min().orElseThrow();
        int width = area.stream().mapToInt(ChunkReaderVersion3::getX).max().orElseThrow() - minX + 1;
        int depth = area.stream().mapToInt(ChunkReaderVersion3::getZ).max().orElseThrow() - minZ + 1;
        if (width <= 0 || depth <= 0 || (long) width * depth != area.size() || area.size() > 625)
            throw new IllegalArgumentException("expected one rectangular replay of at most 625 chunks");
        int sections = area.size() * 16;
        byte[] open = new byte[sections * 4096];
        int[][] exits = new int[sections][];
        int[] queue = new int[open.length];
        int[] delta = {-1, 1, -width, width, -depth * width, depth * width};
        int[] outside = new int[sections];
        for (var c : area) {
            int x = c.getX() - minX, z = c.getZ() - minZ;
            for (int y = 0; y < 16; y++) {
                int s = (y * depth + z) * width + x;
                if (exits[s] != null) throw new AssertionError("duplicate column");
                short[] blocks = c.getBlocks(y);
                for (int p = 0; p < 4096; p++) {
                    // Only stone, basalt, limestone and granite in the pinned registry.
                    int id = blocks == null ? 0 : blocks[p] & 16383;
                    if (id < 1 || id > 4) open[s * 4096 + p] = 1;
                }
                exits[s] = links(open, s * 4096, queue);
                outside[s] = (x == 0 ? 1 : 0)
                        | (x == width - 1 ? 2 : 0)
                        | (z == 0 ? 4 : 0)
                        | (z == depth - 1 ? 8 : 0)
                        | (y == 0 ? 16 : 0)
                        | (y == 15 ? 32 : 0);
            }
        }
        int n = 0;
        int[] entered = outside.clone(), sent = new int[sections];
        for (int i = 0; i < sections; i++) if (entered[i] != 0) queue[n++] = i;
        for (int i = 0; i < n; i++) {
            int s = queue[i], faces = 0;
            for (int d = 0; d < 6; d++) if ((entered[s] & (1 << d)) != 0) faces |= exits[s][d];
            faces &= ~(sent[s] | outside[s]);
            sent[s] |= faces;
            for (int d = 0; d < 6; d++)
                if ((faces & (1 << d)) != 0) {
                    int next = s + delta[d];
                    entered[next] |= 1 << (d ^ 1);
                    queue[n++] = next;
                }
        }
        // Independent oracle. Cross only at the same voxel on the opposite face.
        n = 0;
        for (int i = 0; i < open.length; i++)
            if (open[i] == 1 && (outside[i >> 12] & FACE[i & 4095]) != 0) {
                queue[n++] = i;
                open[i] = 2;
            }
        BitSet reached = new BitSet(sections);
        for (int i = 0; i < n; i++) {
            int p = queue[i], s = p >> 12;
            reached.set(s);
            for (int d = 0; d < 6; d++) {
                int next = p + STEP[d];
                if ((FACE[p & 4095] & (1 << d)) != 0) {
                    if ((outside[s] & (1 << d)) != 0) continue;
                    next = p + delta[d] * 4096 - 15 * STEP[d];
                }
                if (open[next] == 1) {
                    open[next] = 2;
                    queue[n++] = next;
                }
            }
        }
        int candidates = 0;
        for (int s = 0; s < sections; s++) {
            boolean connected = false;
            for (int d = 0; d < 6; d++) if ((entered[s] & (1 << d)) != 0 && exits[s][d] != 0) connected = true;
            if (connected) candidates++;
            else if (reached.get(s)) throw new AssertionError("lost reachable section " + s);
        }
        System.out.printf(
                "sections=%d graph=%d reachable=%d open_voxels_reached=%d%n",
                sections, candidates, reached.cardinality(), n);
    }

    public static void main(String[] args) throws IOException {
        var input = new DataInputStream(new BufferedInputStream(System.in));
        var area = new ArrayList<ChunkReaderVersion3>();
        for (; ; ) {
            int length;
            try {
                length = input.readInt();
            } catch (EOFException end) {
                break;
            }
            if (length <= 0 || length > 1048576 || area.size() >= 625) throw new IOException("invalid graph input");
            byte[] bytes = new byte[length];
            input.readFully(bytes);
            try (var stream = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(bytes)))) {
                var reader = new ChunkReaderVersion3(NbtIo.read(stream).getCompound("Level"));
                area.add(reader);
            }
        }
        check(area);
    }
}
