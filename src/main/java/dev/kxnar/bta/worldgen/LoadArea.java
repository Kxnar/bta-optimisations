package dev.kxnar.bta.worldgen;

/**
 * Which columns are wanted, and in which order. These are squares around up to three columns, usually next to each other:
 *
 * <ul>
 *   <li>the one with the player,</li>
 *   <li>the centre of what is drawn, which trails the player by a column or two,</li>
 *   <li>the one that BTA thinks the player is in. Only a small square around it is loaded.</li>
 * </ul>
 *
 * <p>Distances are those of squares, so the eight neighbours of a column are all one away from it.
 *
 * @param radius of the first two squares, or -1 if nothing is wanted yet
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
    static final int CENTRE_RADIUS = 2;

    private static int squareDistance(int dx, int dz) {
        return Math.max(Math.abs(dx), Math.abs(dz));
    }

    /** Whether these values equal this area, without allocating a new record. */
    public boolean matches(
            boolean hasPlayer,
            int playerX,
            int playerZ,
            int gridX,
            int gridZ,
            int radius,
            boolean hasCentre,
            int centreX,
            int centreZ) {
        return this.hasPlayer == hasPlayer
                && this.playerX == playerX
                && this.playerZ == playerZ
                && this.gridX == gridX
                && this.gridZ == gridZ
                && this.radius == radius
                && this.hasCentre == hasCentre
                && this.centreX == centreX
                && this.centreZ == centreZ;
    }

    /** Columns whose {@link #distance} is at most this are wanted. */
    int limit() {
        return Math.max(radius, CENTRE_RADIUS);
    }

    /** Whether the column is needed to draw everything that should be visible. */
    public boolean coversWithGrid(int x, int z) {
        return hasPlayer && squareDistance(x - gridX, z - gridZ) <= radius;
    }

    /**
     * How far the column is from the nearest of the three, or Integer.MAX_VALUE if there are none. Around BTA's column the
     * numbers are shifted, so that the end of its small square also has the distance {@link #limit}.
     */
    int distance(int x, int z) {
        int distance = hasPlayer
                ? Math.min(squareDistance(x - playerX, z - playerZ), squareDistance(x - gridX, z - gridZ))
                : Integer.MAX_VALUE;
        if (hasCentre)
            distance = Math.min(distance, squareDistance(x - centreX, z - centreZ) - CENTRE_RADIUS + limit());
        return distance;
    }

    /**
     * How urgent a column is. The lowest score comes first, and Long.MAX_VALUE means that nobody needs it.
     *
     * @param ring wanted columns up to this far away depend on this one, see {@link ColumnJob#ring}
     */
    long score(int x, int z, int ring) {
        int limit = limit();
        int maxDist = limit + ring;
        if (hasPlayer) {
            int dx = x - playerX, dz = z - playerZ;
            int playerDist = squareDistance(dx, dz);
            if (playerDist <= maxDist) return order(dx, dz, ring);
            int distance = Math.min(playerDist, squareDistance(x - gridX, z - gridZ));
            if (hasCentre)
                distance = Math.min(distance, squareDistance(x - centreX, z - centreZ) - CENTRE_RADIUS + limit);
            if (distance > maxDist) return Long.MAX_VALUE;
            // Wanted, but not because of the player. So only the distance counts.
            return order(Math.max(0, distance), 0, ring);
        }
        if (!hasCentre) return Long.MAX_VALUE;
        int distance = squareDistance(x - centreX, z - centreZ) - CENTRE_RADIUS + limit;
        return distance > maxDist ? Long.MAX_VALUE : order(Math.max(0, distance), 0, ring);
    }

    /**
     * The score of a column at this offset from the player. It is as urgent as the nearest column that depends on it, which
     * is up to {@code ring} columns closer. If two are equal in that, the one that is nearer itself comes first.
     *
     * <p>So the score is two numbers in one: squared distances, with the important one in the upper 32 bits and the other
     * in the lower 32. Comparing two longs compares their upper halves first and only looks at the lower ones if those are
     * equal, just as 52 is more than 49 whatever the last digits are.
     */
    public static long order(int dx, int dz, int ring) {
        long x = Math.max(0, Math.abs(dx) - ring), z = Math.max(0, Math.abs(dz) - ring);
        long nearestDependent = x * x + z * z;
        long itself = (long) dx * dx + (long) dz * dz;
        return nearestDependent << 32 | Math.min(0xffffffffL, itself);
    }
}
