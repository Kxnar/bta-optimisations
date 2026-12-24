package dev.kxnar.bta.world;

/** Only the second and later complete fills have the retained fastutil table layout. */
public final class StableTickArea {
    private int x, z;
    private boolean filled, reusable;

    public boolean reuse(int cx, int cz, int previousSize) {
        boolean same = reusable && previousSize == 361 && x == cx && z == cz;
        reusable = filled && previousSize == 361;
        filled = true;
        x = cx;
        z = cz;
        return same;
    }

    public void invalidate() {
        reusable = filled = false;
    }
}
