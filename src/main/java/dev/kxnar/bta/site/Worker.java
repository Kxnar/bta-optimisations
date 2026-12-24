package dev.kxnar.bta.site;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

/**
 * A background thread that may run world generation, lighting and meshing.
 * It owns every piece of scratch that BTA keeps in static fields, so any number
 * of workers can run BTA's own block and feature code next to the game thread.
 */
public final class Worker extends Thread {
    final int index;
    SiteWorld site;
    /** When its current job began, or 0. */
    volatile long since;

    final Flood flood = new Flood();
    /** Scratch owned by the mesher. */
    public Object mesher;

    // Replacements for BTA's static decoration state. See Statics.
    boolean fall, decay = true;
    int fluidX, fluidZ, fluidCount;
    long tick;
    final int[] fluidMap = new int[256];
    final IntArrayList holes = new IntArrayList(), walls = new IntArrayList();
    final Long2IntOpenHashMap vents = new Long2IntOpenHashMap();

    Worker(int index) {
        super(null, null, "BTA worker " + index, 0, false);
        this.index = index;
        setDaemon(true);
        setPriority(Math.max(MIN_PRIORITY, NORM_PRIORITY - 2));
    }

    public static Worker current() {
        return Thread.currentThread() instanceof Worker w ? w : null;
    }

    SiteWorld site(Pipeline owner) {
        if (site == null || site.pipeline != owner) site = SiteWorld.open(owner);
        return site;
    }

    @Override
    public void run() {
        Nice.background();
        Crew.work(this);
    }
}
