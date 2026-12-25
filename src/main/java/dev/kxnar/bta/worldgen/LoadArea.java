package dev.kxnar.bta.worldgen;

/**
 * Which columns are wanted, and which of them first. There are up to three centres:
 *
 * <ul>
 *   <li>the player,</li>
 *   <li>the renderer's grid, which trails the player by a column or two,</li>
 *   <li>the chunk that BTA counts its own loaded area from. Only a small square around it is loaded.</li>
 * </ul>
 *
 * @param radius of the squares that stay loaded, or -1 if nothing is wanted yet
 */
public record LoadArea(
        boolean hasPlayer,
        int playerX,
        int playerZ,
        int gridX,
        int gridZ,
        int radius,
        boolean hasCentre,
        int centreX,
        int centreZ) {
    public static final LoadArea NOTHING = new LoadArea(false, 0, 0, 0, 0, -1, false, 0, 0);
    /** The radius around BTA's own centre. */
    static final int CENTRE_RADIUS = 2;

    private static int squareDistance(int dx, int dz) {
        return Math.max(Math.abs(dx), Math.abs(dz));
    }

    /** The larger radius, which is what {@link #distance} is measured against. */
    int limit() {
        return Math.max(radius, CENTRE_RADIUS);
    }

    /** Whether the column is in the square around the renderer's grid. */
    public boolean coversWithGrid(int x, int z) {
        return hasPlayer && squareDistance(x - gridX, z - gridZ) <= radius;
    }

    /** From the nearest centre, or Integer.MAX_VALUE without any. The column is wanted up to {@link #limit}. */
    int distance(int x, int z) {
        int distance = hasPlayer
                ? Math.min(squareDistance(x - playerX, z - playerZ), squareDistance(x - gridX, z - gridZ))
                : Integer.MAX_VALUE;
        if (hasCentre)
            distance = Math.min(distance, squareDistance(x - centreX, z - centreZ) - CENTRE_RADIUS + limit());
        return distance;
    }

    /**
     * What to do first: lower scores before higher ones, and Long.MAX_VALUE not at all. {@code ring} is
     * how far a wanted column may be from this one and still depend on it.
     */
    long score(int x, int z, int ring) {
        int distance = distance(x, z);
        if (distance == Integer.MAX_VALUE || distance - ring > limit()) return Long.MAX_VALUE;
        int dx = x - playerX, dz = z - playerZ;
        if (hasPlayer && squareDistance(dx, dz) - ring <= limit()) return order(dx, dz, ring);
        // Only wanted around another centre, which has no direction from the player.
        return order(Math.max(0, distance), 0, ring);
    }

    /**
     * Nearest first, so the finished area grows as a circle. A column that others
     * depend on counts as the nearest of those within {@code ring} columns of it.
     */
    public static long order(int dx, int dz, int ring) {
        long x = Math.max(0, Math.abs(dx) - ring), z = Math.max(0, Math.abs(dz) - ring);
        return x * x + z * z << 32 | Math.min(0xffffffffL, (long) dx * dx + (long) dz * dz);
    }
}
