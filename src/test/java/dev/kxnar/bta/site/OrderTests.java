package dev.kxnar.bta.site;

public final class OrderTests {
    public static void run() {
        // Straight ahead comes before the corner of a smaller square.
        assert Pipeline.order(7, 0, 0) < Pipeline.order(6, 6, 0);
        for (int ring : new int[] {0, Pipeline.DECORATE_RING, Pipeline.RAW_RING})
            for (int x = -36; x <= 36; x++)
                for (int z = -36; z <= 36; z++) {
                    // What a finished column needs is never less urgent than the column.
                    long finished = Pipeline.order(x, z, 0) >>> 32;
                    assert finished == x * x + z * z;
                    for (int dx = -ring; dx <= ring; dx++)
                        for (int dz = -ring; dz <= ring; dz++)
                            assert Pipeline.order(x + dx, z + dz, ring) >>> 32 <= finished;
                    assert Pipeline.order(x, z, ring) >= 0;
                }
        System.out.println("Column order passed");
    }
}
