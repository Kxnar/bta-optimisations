package btaoptimisations.vulkan;

import btaoptimisations.mesh.MeshBounds;
import btaoptimisations.mesh.QuadFacing;
import btaoptimisations.mesh.VisibleSections;
import java.util.BitSet;

/**
 * Decides which quads of the sections in view are drawn, and in which order.
 *
 * <p>Many sections lie behind others. To find them, the GPU first draws those that could be seen in recent frames. Then
 * it compares the boxes around all others with that, and only draws those of which a pixel shows. Old answers only
 * decide what comes first, so an outdated one costs time but nothing is ever missing from the picture.
 */
final class TerrainPlanner {
    /** Drawing this many quads that nobody sees is cheaper than another draw. */
    private static final int MAX_WASTED_QUADS = 24;
    /** Whatever was visible is tested again after this many frames. */
    private static final int FRAMES_BETWEEN_TESTS = 8;
    /** For a test that only asks whether a mesh is still visible, and has no draws to turn on. */
    private static final int NO_DRAWS = 0;

    /** What the last answer said about each mesh, by {@link #solidMesh} and {@link #waterMesh}. */
    private BitSet wasSeen = new BitSet();

    private int slots;

    private final HiddenGroups hidden = new HiddenGroups();
    private int frame;

    private VisibleSections view;
    private TerrainRegions regions;
    private TerrainCommands commands;

    private static int solidMesh(int slot) {
        return slot * 2;
    }

    private static int waterMesh(int slot) {
        return slot * 2 + 1;
    }

    /** See {@link OcclusionTests#readAnswers}. */
    BitSet wasSeen() {
        return wasSeen;
    }

    /** @return whether the grid has another size, so that old answers are of no use */
    boolean resize(int slots) {
        if (this.slots == slots) return false;
        this.slots = slots;
        wasSeen = new BitSet(slots * 2);
        return true;
    }

    /**
     * Fills in what to draw for what the camera sees.
     * @param canTest whether boxes can be tested against the picture
     */
    void plan(
            TerrainCommands commands,
            VisibleSections view,
            TerrainRegions regions,
            TerrainCamera camera,
            boolean canTest) {
        this.commands = commands;
        this.view = view;
        this.regions = regions;
        frame++;
        commands.clear(view, camera);
        boolean usesTests = canTest && view.hasOneEye && view.width() <= HiddenGroups.MAX_VIEW_WIDTH;
        planSolid(view.hasOneEye && camera.facesAreCulled(), usesTests);
        planWater(view.isOrdered && camera.nearestWaterFirst(), usesTests);
    }

    private boolean isDue(int slot) {
        return (slot + frame) % FRAMES_BETWEEN_TESTS == 0;
    }

    // ---- Solid quads, the nearest first, so that they hide as much as possible of what comes after them.

    private void planSolid(boolean backsAreHidden, boolean canTest) {
        var table = view.table;
        var visible = view.visibleSolid;
        hidden.clear();
        for (int i = 0; i < visible.count; i++) {
            int slot = visible.slots[i];
            int x = table.x(slot), y = table.y(slot), z = table.z(slot);
            long bounds = table.bounds(slot);
            int facings = QuadFacing.ALL;
            if (MeshBounds.areKnown(bounds)) {
                facings = QuadFacing.visible(
                        (float) (view.eyeX - x), (float) (view.eyeY - y), (float) (view.eyeZ - z), bounds);
            }
            // The camera is in the box or next to it, so that the box cannot be seen from outside.
            boolean isAround = facings == QuadFacing.ALL;
            boolean hasRoom = commands.tests.count + hidden.count() < OcclusionTests.MAX_BOXES;
            boolean isTested = canTest && !isAround;
            if (isTested && !wasSeen.get(solidMesh(slot))) {
                var group = hidden.at(x, y, z, hasRoom);
                if (group != null) {
                    group.add(slot, table.quads(slot), solidInstance(slot));
                    group.include(x, y, z, bounds);
                    continue;
                }
            }

            drawSolid(slot, backsAreHidden ? facings : QuadFacing.ALL);
            if (isTested && hasRoom && isDue(slot)) {
                commands.tests.askAbout(solidMesh(slot));
                commands.tests.add(x, y, z, bounds, NO_DRAWS, NO_DRAWS);
            }
        }
        for (int i = 0; i < hidden.count(); i++) planGroup(hidden.get(i));
    }

    private void planGroup(HiddenGroups.Group group) {
        // This is possible without being in the box of any single section.
        if (group.isAround(view.eyeX, view.eyeY, view.eyeZ)) {
            for (int i = 0; i < group.count; i++) drawSolid(group.slots[i], QuadFacing.ALL);
            return;
        }
        int first = commands.hidden.count;
        for (int i = 0; i < group.count; i++) {
            commands.hidden.add(0, group.quads[i], group.instances[i], true);
            commands.tests.askAbout(solidMesh(group.slots[i]));
        }
        int draws = commands.hidden.count - first;
        commands.tests.add(group.lowX, group.lowY, group.lowZ, group.highX, group.highY, group.highZ, first, draws);
    }

    private int solidInstance(int slot) {
        return regions.instance(view.table.address(slot), view.table.x(slot), view.table.z(slot));
    }

    /** @param facings the ones to draw, see {@link QuadFacing#visible} */
    private void drawSolid(int slot, int facings) {
        var table = view.table;
        int instance = solidInstance(slot);
        if (!table.isSorted(slot)) {
            commands.cutout.add(0, table.quads(slot), instance, true);
            return;
        }
        // Empty runs count as visible, so that they do not cut the others apart.
        // Bit n stands for run n: first one run for each facing without holes, and then the same with holes.
        int runs = (facings | facings << QuadFacing.COUNT) | table.emptyRuns(slot);
        drawRuns(commands.solid, slot, instance, 0, runs & QuadFacing.ALL);
        drawRuns(commands.cutout, slot, instance, QuadFacing.COUNT, runs >>> QuadFacing.COUNT);
    }

    /**
     * Draws runs of quads with the same facing. Those next to each other, or almost, go into one draw.
     * @param firstRun the one that the lowest bit stands for
     * @param runs a bit for each run to draw
     */
    private void drawRuns(DrawList list, int slot, int instance, int firstRun, int runs) {
        var table = view.table;
        int start = 0, end = 0;
        while (runs != 0) {
            // The lowest group of set bits, from its first bit until the zero above it: 0b0110 gives 1 and 3.
            int from = Integer.numberOfTrailingZeros(runs);
            int until = from + Integer.numberOfTrailingZeros(~(runs >>> from));
            runs &= -1 << until;
            int nextStart = table.start(slot, firstRun + from), nextEnd = table.start(slot, firstRun + until);
            if (nextStart == nextEnd) continue;
            if (start == end) {
                start = nextStart;
            } else if (nextStart - end > MAX_WASTED_QUADS) {
                list.add(start, end - start, instance, true);
                start = nextStart;
            }
            end = nextEnd;
        }
        list.add(start, end - start, instance, true);
    }

    // ---- Water and other translucent quads.

    /**
     * Blending needs what is further away first. But BTA usually draws only the depth of all water before its colours, so
     * that no more than the first layer shows. The nearest section first has the same effect, except where water covers
     * other water of the same section. Only for those the depth still has to come before the colours.
     *
     * <p>{@link TerrainCommands#water} has two draws in turn: one for the colours, and one for the depth.
     */
    private void planWater(boolean nearestFirst, boolean canTest) {
        var table = view.waterTable;
        var visible = view.visibleWater;
        for (int i = 0; i < visible.count; i++) {
            int slot = visible.slots[nearestFirst ? i : visible.count - 1 - i];
            int x = table.x(slot), y = table.y(slot), z = table.z(slot), quads = table.quads(slot);
            long bounds = table.bounds(slot);
            int instance = regions.instance(table.address(slot), x, z);
            boolean needsDepth = !nearestFirst || !table.isFlat(slot);

            boolean isTested = canTest && !commands.tests.isFull() && !isAround(x, y, z, bounds);
            boolean isVisible = !isTested || wasSeen.get(waterMesh(slot));
            int first = commands.water.count;
            for (int quad = 0; quad < quads; quad += DrawCalls.MAX_QUADS) {
                int quadsInDraw = Math.min(quads - quad, DrawCalls.MAX_QUADS);
                commands.water.add(quad, quadsInDraw, instance, isVisible);
                commands.water.add(quad, quadsInDraw, instance, isVisible && needsDepth);
            }
            if (!isTested || isVisible && !isDue(slot)) continue;
            commands.tests.askAbout(waterMesh(slot));
            int draws = NO_DRAWS;
            // Flat water has few enough quads for one draw, so the first one is all of its colours.
            if (!isVisible) draws = (needsDepth ? commands.water.count - first : 1) | OcclusionTests.TURN_ON;
            // Water comes after the hidden sections, whose number is final by now.
            commands.tests.add(x, y, z, bounds, commands.hidden.count + first, draws);
        }
    }

    private boolean isAround(int x, int y, int z, long bounds) {
        if (!MeshBounds.areKnown(bounds)) return true;
        double eyeX = view.eyeX - x, eyeY = view.eyeY - y, eyeZ = view.eyeZ - z;
        return eyeX > MeshBounds.lowX(bounds) - 1
                && eyeY > MeshBounds.lowY(bounds) - 1
                && eyeZ > MeshBounds.lowZ(bounds) - 1
                && eyeX < MeshBounds.highX(bounds) + 1
                && eyeY < MeshBounds.highY(bounds) + 1
                && eyeZ < MeshBounds.highZ(bounds) + 1;
    }
}
