package dev.kxnar.bta;

import java.util.*;
import net.minecraft.client.entity.player.PlayerLocal;
import net.minecraft.client.render.DirtyChunkRendererSorter;
import net.minecraft.client.render.camera.*;
import net.minecraft.client.render.terrain.*;
import net.minecraft.client.option.GameSettings;

/**
 * The renderer appends by identity and removes in arbitrary order. Keep 64-entry runs
 * in insertion order, with stable slots until a run is empty. A removal never moves
 * the remainder of the world. All traversal, including a forced reset, preserves order.
 */
public final class DirtyList extends AbstractList<ChunkRenderer> {
    private static final boolean AUDIT = Boolean.getBoolean("btaopt.audit");
    private final IdentityHashMap<ChunkRenderer, Run> membership = new IdentityHashMap<>();
    private final ArrayList<Run> runs = new ArrayList<>();
    private final ArrayList<ChunkRenderer> linear = new ArrayList<>();
    private boolean fallback, flattened;
    private double x = Double.NaN, y, z;
    private int radius;
    private long generation, passes, skipped;
    private static final boolean CACHE_DISTANCE=dev.kxnar.bta.mesh.Backend.FAST_SCENE;
    private float[] distance;
    private final ArrayList<ChunkRenderer> cachedNear = new ArrayList<>();
    private int validPrefix, lastLimit;
    private long lastCachedGen = -1;

    private static final class Run {
        final ChunkRenderer[] slots = new ChunkRenderer[64];
        final float[] cachedDist = new float[64];
        int index;
        int tail;
        long active;
        long generation = -1;
        ChunkRenderer best;
        float bestDistance;
        boolean hasNear;
        ChunkRenderer[] afterFar;
        float[] afterDist;
        int afterNearCount;
    }

    public int size() { return fallback ? linear.size() : membership.size(); }

    private void flatten() {
        if (fallback || flattened) return;
        linear.clear();
        for (Run run : runs)
            for (long mask = run.active; mask != 0; mask &= mask - 1)
                linear.add(run.slots[Long.numberOfTrailingZeros(mask)]);
        flattened = true;
    }

    private void ordinary() {
        if (fallback) return;
        flatten();
        for (ChunkRenderer r : linear) ((TrackedSlot)r).btaopt$owner(null);
        runs.clear();
        membership.clear();
        cachedNear.clear();
        validPrefix = 0;
        fallback = true;
    }

    public ChunkRenderer get(int i) {
        flatten();
        return linear.get(i);
    }

    public boolean contains(Object value) {
        if (!fallback && value != null && value.getClass() == ChunkRendererMultiDraw.class)
            return membership.containsKey(value);
        flatten();
        return linear.contains(value);
    }

    public void add(int index, ChunkRenderer value) {
        if (fallback || index != size() || value == null || value.getClass() != ChunkRendererMultiDraw.class
                || !(value instanceof TrackedSlot slot) || membership.containsKey(value)) {
            ordinary();
            linear.add(index, value);
        } else {
            if (runs.isEmpty() || runs.get(runs.size()-1).tail == 64) {
                Run added = new Run();
                added.index = runs.size();
                runs.add(added);
            }
            Run run = runs.get(runs.size()-1);
            run.active |= 1L << run.tail;
            run.slots[run.tail++] = value;
            run.generation = -1;
            if (run.index < validPrefix) validPrefix = run.index;
            membership.put(value, run);
            slot.btaopt$owner(this);
            flattened = false;
        }
        modCount++;
    }

    public ChunkRenderer set(int i, ChunkRenderer value) {
        ordinary();
        return linear.set(i, value);
    }

    public ChunkRenderer remove(int index) {
        ChunkRenderer old = get(index);
        if (fallback) {
            linear.remove(index);
            modCount++;
        } else remove(old);
        return old;
    }

    public boolean remove(Object value) {
        if (fallback || value == null || value.getClass() != ChunkRendererMultiDraw.class) {
            ordinary();
            if (!linear.remove(value)) return false;
        } else {
            Run run = membership.remove(value);
            if (run == null) return false;
            ((TrackedSlot)value).btaopt$owner(null);
            for (long mask = run.active; mask != 0; mask &= mask - 1) {
                int index = Long.numberOfTrailingZeros(mask);
                if (run.slots[index] != value) continue;
                run.slots[index] = null;
                run.active &= ~(1L << index);
                break;
            }
            if (run.index < validPrefix) validPrefix = run.index;
            if (run.active == 0) {
                int removed = run.index;
                runs.remove(removed);
                for (int k = removed; k < runs.size(); k++) runs.get(k).index = k;
            }
            if (run.best == value) {
                run.best = null;
                run.generation = -1;
            }
            if (flattened) linear.clear();
            flattened = false;
        }
        modCount++;
        return true;
    }

    public void clear() {
        for (ChunkRenderer r : membership.keySet()) ((TrackedSlot)r).btaopt$owner(null);
        runs.clear();
        membership.clear();
        linear.clear();
        cachedNear.clear();
        validPrefix = 0;
        flattened = fallback = false;
        modCount++;
    }

    public void invalidate(ChunkRenderer renderer) {
        Run run = membership.get(renderer);
        if (run != null) {
            run.generation = -1;
            if (run.index < validPrefix) validPrefix = run.index;
        }
    }

    /** Invoked after BTA has cleared its output buffers and selected the camera. */
    public boolean select(ICamera camera, DirtyChunkRendererSorter sorter, List<ChunkRenderer> near,
                          ChunkRenderer[] far) {
        if (fallback || camera.getClass() != EntityCameraFirstPerson.class
                || ((EntityCamera)camera).mob.getClass() != PlayerLocal.class) return false;
        int limit = GameSettings.CHUNK_REBUILDS_PER_FRAME.value;
        if (limit < 2 || limit > far.length) return false;
        double cx = camera.getX(1), cy = camera.getY(1), cz = camera.getZ(1);
        if (!Double.isFinite(cx) || !Double.isFinite(cy) || !Double.isFinite(cz)) return false;
        int cutoff = ((EntityCamera)camera).mob.hasNoPhysics() ? 16 : 2048;
        boolean cached=CACHE_DISTANCE && sorter.getClass()==DirtyChunkRendererSorter.class;
        if (cached && (distance==null || distance.length<limit)) distance=new float[limit];
        boolean moved = x != cx || y != cy || z != cz || radius != cutoff;
        if (moved) {
            generation++;
            x = cx;
            y = cy;
            z = cz;
            radius = cutoff;
            validPrefix = 0;
        }
        if (cached && !moved) {
            if (limit != lastLimit || generation != lastCachedGen) {
                validPrefix = 0;
                lastLimit = limit;
                lastCachedGen = generation;
            }
            int runCount = runs.size();
            if (validPrefix > runCount) validPrefix = runCount;
            int start = validPrefix;
            if (start > 0) {
                Run prev = runs.get(start - 1);
                int nc = prev.afterNearCount;
                for (int k = 0; k < nc; k++) near.add(cachedNear.get(k));
                System.arraycopy(prev.afterFar, 0, far, 0, limit);
                System.arraycopy(prev.afterDist, 0, distance, 0, limit);
                if (start == runCount) {
                    if (AUDIT) audit(camera, sorter, cutoff, limit, near, far);
                    return true;
                }
                for (int k = cachedNear.size() - 1; k >= nc; k--) cachedNear.remove(k);
            } else {
                cachedNear.clear();
            }
            for (int i = start; i < runCount; i++) {
                Run run = runs.get(i);
                boolean refresh = run.generation != generation;
                int beforeNear = near.size();
                if (!refresh && !run.hasNear && far[1] != null && beats(far[1], distance[1], run.best, run.bestDistance)) {
                    if (AUDIT) skipped += Long.bitCount(run.active);
                } else {
                    if (refresh) {
                        run.hasNear = false;
                        run.best = null;
                    }
                    for (long mask = run.active; mask != 0; mask &= mask - 1) {
                        int slot = Long.numberOfTrailingZeros(mask);
                        var r = run.slots[slot];
                        float d;
                        if (refresh) {
                            d = ((TrackedSlot)r).btaopt$distSq(cx, cy, cz);
                            run.cachedDist[slot] = d;
                        } else {
                            d = run.cachedDist[slot];
                        }
                        if (d <= cutoff) {
                            near.add(r);
                            if (refresh) run.hasNear = true;
                            continue;
                        }
                        if (refresh && (run.best == null || beats(r, d, run.best, run.bestDistance))) {
                            run.best = r;
                            run.bestDistance = d;
                        }
                        ChunkRenderer f1 = far[1];
                        if (f1 == null || !beats(f1, distance[1], r, d)) insert(far, limit, r, d);
                    }
                    if (refresh) run.generation = generation;
                }
                int afterNear = near.size();
                for (int k = beforeNear; k < afterNear; k++) cachedNear.add(near.get(k));
                run.afterNearCount = afterNear;
                if (run.afterFar == null || run.afterFar.length < limit) {
                    run.afterFar = new ChunkRenderer[limit];
                    run.afterDist = new float[limit];
                }
                System.arraycopy(far, 0, run.afterFar, 0, limit);
                System.arraycopy(distance, 0, run.afterDist, 0, limit);
            }
            validPrefix = runCount;
            if (AUDIT) audit(camera, sorter, cutoff, limit, near, far);
            return true;
        }
        for (int i = 0; i < runs.size(); i++) {
            Run run = runs.get(i);
            boolean refresh = run.generation != generation;
            // BTA decrements the insertion index and rejects indices <= 0. If slot 1
            // already beats every far candidate, none can survive the first two tests.
            if (!refresh && !run.hasNear && far[1] != null && (cached
                    ? beats(far[1],distance[1],run.best,run.bestDistance)
                    : sorter.compare(far[1],run.best)>0)) {
                if (AUDIT) skipped += Long.bitCount(run.active);
                continue;
            }
            // Don't build priority summaries while the camera is moving.
            boolean rebuild = refresh && !moved;
            if (rebuild) {
                run.hasNear = false;
                run.best = null;
            }
            for (long mask = run.active; mask != 0; mask &= mask - 1) {
                var r = run.slots[Long.numberOfTrailingZeros(mask)];
                float d = cached ? ((TrackedSlot)r).btaopt$distSq(cx, cy, cz) : r.distanceToCameraSquared(camera);
                if (d <= cutoff) {
                    near.add(r);
                    if (rebuild) run.hasNear = true;
                    continue;
                }
                if (cached) {
                    ChunkRenderer f1 = far[1];
                    if (f1 == null || !beats(f1, distance[1], r, d)) insert(far, limit, r, d);
                    continue;
                }
                if (rebuild && (run.best == null || sorter.compare(run.best, r) < 0)) run.best = r;
                int at = 0;
                while (at < limit && (far[at] == null || sorter.compare(far[at], r) <= 0)) at++;
                if (at >= 2) {
                    // Stock shifts downward from the high end, repeating the same reference.
                    for (int j = at-2; j > 0; j--) far[j-1] = far[j];
                    far[at-1] = r;
                }
            }
            if (rebuild) run.generation = generation;
        }
        if (AUDIT) audit(camera, sorter, cutoff, limit, near, far);
        return true;
    }

    // The pinned comparator ranks visibility, then the original float distance,
    // then the lower renderer id. Equality never wins. Camera and visibility are
    // stable throughout this scan. Preserve BTA's unusual repeated-reference shift.
    private static boolean beats(ChunkRenderer a,float da,ChunkRenderer b,float db) {
        if (a.visible!=b.visible) return a.visible;
        return da<db || (da==db && a.id<b.id);
    }

    private void insert(ChunkRenderer[] far,int limit,ChunkRenderer r,float d) {
        int at=0;
        while (at<limit && (far[at]==null || !beats(far[at],distance[at],r,d))) at++;
        if (at<2) return;
        ChunkRenderer fill=far[at-2];
        if (fill!=null || far[0]!=null) {
            float fillD=distance[at-2];
            for (int j=at-3;j>=0;j--) {
                far[j]=fill;
                distance[j]=fillD;
            }
        }
        far[at-1]=r;
        distance[at-1]=d;
    }

    private void audit(ICamera camera, DirtyChunkRendererSorter sorter, int cutoff, int limit,
                       List<ChunkRenderer> near, ChunkRenderer[] far) {
        flatten();
        ChunkRenderer[] expected = new ChunkRenderer[far.length];
        int n = 0;
        for (var r : linear) {
            if (r.distanceToCameraSquared(camera) <= cutoff) {
                if (near.get(n++) != r) throw new AssertionError("near order");
            } else {
                int i = 0;
                while (i < limit && (expected[i] == null || sorter.compare(expected[i], r) <= 0)) i++;
                if (--i <= 0) continue;
                int j = i;
                while (--j != 0) expected[j-1] = expected[j];
                expected[i] = r;
            }
        }
        if (n != near.size() || !Arrays.equals(expected, far)) throw new AssertionError("dirty selection");
        if (++passes % 500 == 0)
            System.out.println("AUDIT dirty passes=" + passes + " skipped=" + skipped);
    }
}
