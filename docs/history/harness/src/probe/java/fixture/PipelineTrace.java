package fixture;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.render.terrain.ChunkRenderer;
import net.minecraft.client.render.terrain.ChunkRendererMultiDraw;
import net.minecraft.client.render.terrain.VertexBuffer;

/** Diagnostic only. Observe existing identities without changing renderer or queue decisions. */
public final class PipelineTrace {
    public static final boolean ENABLED = Boolean.getBoolean("fixture.pipelineTrace");
    private static final IdentityHashMap<ChunkRenderer, Long> dirty = new IdentityHashMap<>();
    private static final IdentityHashMap<VertexBuffer.Entry<?>, Long> waiting = new IdentityHashMap<>();
    private static final List<Long> built = new ArrayList<>(), submitted = new ArrayList<>();
    private static final Ages requests = new Ages(), prepared = new Ages();
    private static long start, first, total, frameBytes, peakFrame, peakStage;
    private static int retry, superseded, reset, frame, firstFrame, priority;

    static final class Ages {
        final IdentityHashMap<Object, Long> since = new IdentityHashMap<>();
        final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        long oldest;
        int peak;

        void sample(Collection<?> values) {
            long now = System.nanoTime();
            seen.clear();
            for (Object value : values) {
                seen.add(value);
                Long began = since.putIfAbsent(value, now);
                if (began != null) oldest = Math.max(oldest, now - began);
            }
            since.keySet().retainAll(seen);
            peak = Math.max(peak, since.size());
        }
    }

    static void begin() {
        start = System.nanoTime();
    }

    static void sample(List<?> queue, Object provider) throws Exception {
        synchronized (queue) {
            requests.sample(queue);
        }
        var map = (Map<?, ?>) Scenario.field(provider, "preparedUndecoratedChunks");
        synchronized (map) {
            prepared.sample(map.values());
        }
        peakFrame = Math.max(peakFrame, frameBytes);
        frameBytes = 0;
        frame++;
    }

    public static void mark(ChunkRenderer slot, boolean value) {
        if (start == 0) return;
        if (value) dirty.putIfAbsent(slot, System.nanoTime());
        else if (dirty.remove(slot) != null) reset++;
    }

    public static void rebuilt(ChunkRendererMultiDraw slot, boolean urgent, boolean success) {
        if (start == 0) return;
        if (urgent) priority++;
        if (!success) {
            retry++;
            return;
        }
        Long since = dirty.remove(slot);
        if (since == null) throw new AssertionError("untracked rebuild");
        built.add(System.nanoTime() - since);
        for (var entry : slot.renderListEntries)
            if (entry != null) {
                waiting.put(entry, since);
                peakStage = Math.max(peakStage, entry.size);
                frameBytes += entry.size;
                total += entry.size;
            }
    }

    public static void deleted(ChunkRendererMultiDraw slot) {
        if (start == 0) return;
        for (var entry : slot.renderListEntries) if (entry != null && waiting.remove(entry) != null) superseded++;
    }

    public static void draw(Set<VertexBuffer.Entry<?>> entries) {
        if (start == 0 || waiting.isEmpty()) return;
        long now = System.nanoTime();
        for (var entry : entries) {
            Long since = waiting.remove(entry);
            if (since == null) continue;
            if (first == 0) {
                first = now - start;
                firstFrame = frame + 1;
            }
            submitted.add(now - since);
        }
    }

    private static long percentile(List<Long> samples, int percent) {
        return samples.get((samples.size() * percent + 99) / 100 - 1);
    }

    static void finish() {
        start = 0;
        if (first == 0 || built.isEmpty() || !dirty.isEmpty() || !requests.since.isEmpty() || !prepared.since.isEmpty())
            throw new AssertionError("incomplete pipeline trace dirty=" + dirty.size());
        Collections.sort(built);
        Collections.sort(submitted);
        System.out.println("PIPELINE first_ns=" + first + " frame=" + firstFrame + " built=" + built.size()
                + " retry=" + retry + " priority=" + priority + " build_p95_ns=" + percentile(built, 95)
                + " build_max_ns=" + percentile(built, 100) + " submitted=" + submitted.size()
                + " draw_p95_ns=" + percentile(submitted, 95) + " draw_max_ns=" + percentile(submitted, 100)
                + " reset=" + reset + " superseded=" + superseded + " undrawn=" + waiting.size()
                + " bytes=" + total + " max_stage=" + peakStage + " max_frame=" + peakFrame
                + " requests=" + requests.peak + " request_age_ns=" + requests.oldest
                + " prepared=" + prepared.peak + " prepared_age_ns=" + prepared.oldest);
    }
}
