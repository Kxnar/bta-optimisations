package fixture;

import java.util.BitSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.RenderGlobal;
import net.minecraft.client.render.terrain.ChunkRenderer;
import org.lwjgl.opengl.GL41;

/** Compare the earlier sparse scan with cached visibility in the same stable view. */
final class ViewTrial {
    private static final int ITERATIONS = 4096;

    static void measure(Minecraft minecraft) throws Exception {
        var renderer = minecraft.renderGlobal;
        var frustum = minecraft.activeCamera.getFrustum();
        var slots = (ChunkRenderer[]) Scenario.field(renderer, "chunkRenderers");
        BitSet active = new BitSet(slots.length);
        BitSet expected = new BitSet(slots.length);
        var counter = RenderGlobal.class.getDeclaredField("cullStep");
        counter.setAccessible(true);
        for (int i = 0; i < 32; ++i) renderer.cull(frustum, 1);
        for (int i = 0; i < slots.length; ++i) {
            if (!slots[i].isEmpty()) active.set(i);
            if (slots[i].visible) expected.set(i);
        }
        if (active.isEmpty() || active.cardinality() > slots.length / 2)
            throw new AssertionError("sparse path unavailable");
        for (char mode : UploadTrial.ORDER.toCharArray()) {
            int step = counter.getInt(renderer);
            GL41.glFinish();
            long start = System.nanoTime();
            if (mode == 'A') {
                for (int frame = 0; frame < ITERATIONS; ++frame) {
                    for (int i = active.nextSetBit(0); i >= 0; i = active.nextSetBit(i + 1)) {
                        var r = slots[i];
                        if (!r.visible || ((i + step + frame) & 15) == 0) r.cull(frustum, 1);
                    }
                }
            } else {
                for (int frame = 0; frame < ITERATIONS; ++frame) renderer.cull(frustum, 1);
            }
            long dt = System.nanoTime() - start;
            if (mode == 'A') counter.setInt(renderer, step + ITERATIONS);
            if (counter.getInt(renderer) != step + ITERATIONS) throw new AssertionError("rotation count");
            for (int i = 0; i < slots.length; ++i)
                if (expected.get(i) != slots[i].visible) throw new AssertionError("visibility drift");
            System.out.println(
                    "VIEW-TRIAL " + mode + " " + dt + " " + active.cardinality() + " " + expected.cardinality());
        }
    }
}
