package dev.kxnar.bta.vk;

import dev.kxnar.bta.PreparedFile;
import dev.kxnar.bta.StartupParallel;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Which pipelines earlier sessions drew with. A driver takes milliseconds to
 * make one, so the first name tag or bow in view used to hold up a frame. What
 * is known here is made while the world opens instead.
 *
 * Programs are told apart by their source, as handles and numbers change.
 */
final class Recipes {
    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.recipes");
    /** The least recently needed ones are forgotten beyond this. */
    static final int MOST = 192;

    static final int BYTES = 84;

    /** A pipeline of the program whose sources have this identity. */
    record Recipe(
            long shader,
            int color,
            int depth,
            int mode,
            int face,
            int front,
            int compare,
            boolean writeZ,
            int mask,
            int src,
            int dst,
            boolean offset,
            long formats,
            long strides,
            boolean pulled,
            boolean neutral,
            long fields,
            int grade,
            boolean behind) {
        static Recipe of(Pipeline.Key k) {
            return new Recipe(
                    k.shader().identity,
                    k.color(),
                    k.depth(),
                    k.mode(),
                    k.face(),
                    k.front(),
                    k.compare(),
                    k.writeZ(),
                    k.mask(),
                    k.src(),
                    k.dst(),
                    k.offset(),
                    k.formats(),
                    k.strides(),
                    k.pulled(),
                    k.neutral(),
                    k.fields(),
                    k.grade(),
                    k.behind());
        }

        Pipeline.Key with(Program p) {
            return new Pipeline.Key(
                    p, color, depth, mode, face, front, compare, writeZ, mask, src, dst, offset, formats, strides,
                    pulled, neutral, fields, grade, behind);
        }
    }

    private Recipes() {}

    private static final LinkedHashSet<Recipe> known = new LinkedHashSet<>();
    private static PreparedFile file;
    private static boolean open;

    private static void open() {
        if (open) return;
        open = true;
        var dir = StartupParallel.gameDirOrNull();
        if (OFF || dir == null) return;
        // A state may only be possible with what this device has.
        String device = Device.gpu.name + "/" + Device.gpu.local + Device.gpu.bounds + Device.gpu.probes
                + Device.gpu.logic + Swapchain.DIRECT;
        file = new PreparedFile(
                dir, "pipelines-", 0, 1, MOST * BYTES, "recipes-1", device.getBytes(StandardCharsets.UTF_8));
        byte[] page = file.read();
        if (page != null) known.addAll(read(page));
    }

    /** All that programs with this identity were drawn with. */
    static List<Recipe> of(long identity) {
        open();
        var found = new ArrayList<Recipe>();
        if (identity != 0) for (var r : known) if (r.shader == identity) found.add(r);
        return found;
    }

    /** This one was needed in the middle of a frame. */
    static void add(Pipeline.Key key) {
        if (key.shader().identity == 0) return;
        open();
        if (file == null) return;
        var r = Recipe.of(key);
        known.remove(r);
        known.add(r);
        while (known.size() > MOST) known.remove(known.iterator().next());
        file.writeAsync(write(known));
    }

    static byte[] write(Collection<Recipe> all) {
        var out = ByteBuffer.allocate(all.size() * BYTES);
        for (var r : all)
            out.putLong(r.shader)
                    .putInt(r.color)
                    .putInt(r.depth)
                    .putInt(r.mode)
                    .putInt(r.face)
                    .putInt(r.front)
                    .putInt(r.compare)
                    .putInt(r.mask)
                    .putInt(r.src)
                    .putInt(r.dst)
                    .putInt(r.grade)
                    .putLong(r.formats)
                    .putLong(r.strides)
                    .putLong(r.fields)
                    .putInt((r.writeZ ? 1 : 0)
                            | (r.offset ? 2 : 0)
                            | (r.pulled ? 4 : 0)
                            | (r.neutral ? 8 : 0)
                            | (r.behind ? 16 : 0))
                    .putInt(0)
                    .putInt(0);
        return out.array();
    }

    static List<Recipe> read(byte[] page) {
        var all = new ArrayList<Recipe>();
        if (page.length % BYTES != 0) return all;
        for (var in = ByteBuffer.wrap(page); in.hasRemaining(); ) {
            long shader = in.getLong();
            int color = in.getInt(),
                    depth = in.getInt(),
                    mode = in.getInt(),
                    face = in.getInt(),
                    front = in.getInt(),
                    compare = in.getInt(),
                    mask = in.getInt(),
                    src = in.getInt(),
                    dst = in.getInt(),
                    grade = in.getInt();
            long formats = in.getLong(), strides = in.getLong(), fields = in.getLong();
            int bits = in.getInt();
            in.getLong();
            all.add(new Recipe(
                    shader,
                    color,
                    depth,
                    mode,
                    face,
                    front,
                    compare,
                    (bits & 1) != 0,
                    mask,
                    src,
                    dst,
                    (bits & 2) != 0,
                    formats,
                    strides,
                    (bits & 4) != 0,
                    (bits & 8) != 0,
                    fields,
                    grade,
                    (bits & 16) != 0));
        }
        return all;
    }
}
