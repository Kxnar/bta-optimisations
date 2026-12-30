package dev.kxnar.bta.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.BiConsumer;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

/**
 * {@link VisibleSections} answers for whole columns of sections at once. Here it looks at random worlds in random
 * directions, next to a search that goes from one section to the next and asks every question on its own.
 */
class VisibleSectionsTest {
    /** Columns of the grid in both directions. */
    private static final int SIZE = 13;

    /** Rounding may add a section whose corner is this close to the picture, in blocks. */
    private static final float SLACK = 0.1f;

    @Test
    void openColumnsMatchClimbingOneLayerAtATime() {
        // Layers 0 and 17 are the open space below and above the world.
        var random = new Random(4123);
        for (int camera = 0; camera < 18; camera++) {
            for (int low = 0; low < 18; low++) {
                for (int high = low - 1; high < 18; high++) {
                    int inside = (1 << high + 1) - (1 << low);
                    for (int trial = 0; trial < 20; trial++) {
                        int entered = random.nextInt() & inside;
                        if (trial % 2 == 0) entered |= 1 << camera;
                        int seen = entered;
                        for (int i = camera; i < 17; i++) seen |= (seen & 1 << i) << 1 & inside;
                        for (int i = camera; i > 0; i--) seen |= (seen & 1 << i) >>> 1 & inside;
                        assertEquals(seen, SectionSearch.throughOpenColumn(entered, inside, camera));
                    }
                }
            }
        }
    }

    @Test
    void findsWhatLinesOfSightReachAndNothingElse() {
        int[] found = {0};
        forEachLook((world, look) -> {
            var visible = world.look(look, true);
            assertTrue(visible.containsAll(world.search(look, 0)), "a section is missing");
            var allowed = world.search(look, SLACK);
            for (int slot : visible) {
                assertTrue(allowed.contains(slot) || world.sections.get(slot).reachesOut, "drawn without need");
            }
            found[0] += visible.size();
        });
        assertTrue(found[0] > 100_000, "the worlds are too empty to show anything: " + found[0]);
    }

    @Test
    void nearestSectionsComeFirst() {
        forEachLook((world, look) -> {
            Section last = null;
            for (int slot : world.look(look, true)) {
                var section = world.sections.get(slot);
                // These come at the end if nothing else shows them.
                if (section.reachesOut) continue;
                if (last != null) {
                    assertTrue(look.columnsTo(section) >= look.columnsTo(last), "a further column came first");
                    if (last.x == section.x && last.z == section.z) {
                        // Upwards from the camera, and then downwards from it.
                        int before = look.layersAbove(last, world.sizeY), now = look.layersAbove(section, world.sizeY);
                        assertTrue(now < 0 ? now < before : now > before, "a further layer came first");
                    }
                }
                last = section;
            }
        });
    }

    @Test
    void solidAndWaterAreListedInTheSameOrder() {
        forEachLook((world, look) -> {
            var solid = new ArrayList<Integer>();
            var water = new ArrayList<Integer>();
            for (int slot : world.look(look, true)) {
                if (world.sections.get(slot).hasSolid) solid.add(slot);
                if (world.sections.get(slot).hasWater) water.add(slot);
            }
            assertEquals(solid, listOf(world.view.visibleSolid));
            assertEquals(water, listOf(world.view.visibleWater));
        });
    }

    @Test
    void everythingInThePictureIsVisibleIfWallsHideNothing() {
        forEachLook((world, look) -> {
            var throughWalls = new HashSet<>(world.look(look, false));
            assertTrue(throughWalls.containsAll(world.look(look, true)));
            for (var entry : world.sections.entrySet()) {
                var section = entry.getValue();
                boolean isDrawn = section.hasSolid || section.hasWater;
                if (!isDrawn || throughWalls.contains(entry.getKey())) continue;
                assertFalse(look.showsPartOf(section), "a section in the picture is missing");
            }
        });
    }

    @Test
    void countsTheMeshes() {
        forEachLook((world, look) -> {
            int meshes = 0;
            for (var section : world.sections.values()) {
                meshes += (section.hasSolid ? 1 : 0) + (section.hasWater ? 1 : 0);
            }
            assertEquals(meshes, world.view.packets());
        });
    }

    @Test
    void clearingAColumnDropsBothMeshesAndAllowsTheSlotsToBeReused() {
        var view = new VisibleSections();
        view.resize(5, 16, 5);
        view.place(0, 0);
        int bottom = (2 * 16) * 5 + 2;
        int middle = bottom + 4 * 5;
        var projection = new Matrix4f().perspective((float) Math.toRadians(70), 1.5f, 0.05f, 200);
        var camera = new Matrix4f();
        for (int y = 0; y < 16; y++) {
            var mesh = new SectionMesh(TestWorld.packet(-2), TestWorld.packet(-2), null, 0);
            view.show(bottom + y * 5, 32, y * 16, 32, mesh);
        }
        assertEquals(32, view.packets());
        view.update(projection, camera, 40, 64, 40, false);
        view.clearColumn(bottom);
        view.clearColumn(bottom);
        view.update(projection, camera, 40, 64, 40, false);
        assertEquals(0, view.packets());
        assertEquals(0, view.visible.count);
        assertEquals(0, view.visibleSolid.count);
        assertEquals(0, view.visibleWater.count);

        view.show(middle, 32, 64, 32, new SectionMesh(null, TestWorld.packet(-2), null, SectionOpenings.ALL));
        view.update(projection, camera, 40, 64, 40, false);
        assertEquals(List.of(middle), listOf(view.visibleWater));
        view.show(middle, 32, 64, 32, new SectionMesh(TestWorld.packet(0), null, null, SectionOpenings.ALL));
        view.update(projection, camera, 40, 64, 40, false);
        assertEquals(1, view.packets());
        assertEquals(List.of(middle), listOf(view.visibleSolid));
        assertEquals(0, view.visibleWater.count);
    }

    @Test
    void clearColumnAndOutsideLinksStayConsistentAcrossChurn() {
        var view = new VisibleSections();
        int size = 5, sizeY = 16;
        view.resize(size, sizeY, size);
        view.place(0, 0);
        var reach = new MeshPacket(null, 16, 1, null, MeshBounds.of(-3, 0, 0, 16, 16, 16), false);
        var plain = new MeshPacket(null, 16, 1, null, MeshBounds.of(0, 0, 0, 16, 16, 16), false);

        // Fill every slot with reaching-out packets, then overwrite, clear single slots, and clear whole columns.
        for (int z = 0; z < size; z++)
            for (int y = 0; y < sizeY; y++)
                for (int x = 0; x < size; x++) {
                    int slot = (z * sizeY + y) * size + x;
                    view.show(slot, x * 16, y * 16, z * 16, new SectionMesh(reach, null, null, 0));
                }
        assertEquals(size * size * sizeY, view.packets());

        // Replace half of them with non-reaching-out meshes and clear some individually.
        for (int z = 0; z < size; z++)
            for (int y = 0; y < sizeY; y += 2)
                for (int x = 0; x < size; x++) {
                    int slot = (z * sizeY + y) * size + x;
                    if ((x + z) % 2 == 0)
                        view.show(
                                slot, x * 16, y * 16, z * 16, new SectionMesh(plain, null, null, SectionOpenings.ALL));
                    else
                        view.show(slot, x * 16, y * 16, z * 16, new SectionMesh(null, null, null, SectionOpenings.ALL));
                }

        // Clear all columns and verify zero packets and zero visible slots remain.
        for (int z = 0; z < size; z++) for (int x = 0; x < size; x++) view.clearColumn(z * sizeY * size + x);
        assertEquals(0, view.packets());

        var projection = new Matrix4f().perspective((float) Math.toRadians(70), 1.5f, 0.05f, 200);
        view.update(projection, new Matrix4f(), 40, 64, 40, false);
        assertEquals(0, view.visible.count);
        assertEquals(0, view.visibleSolid.count);
        assertEquals(0, view.visibleWater.count);

        // Re-adding after clearColumn works cleanly.
        int slot = (2 * sizeY + 4) * size + 2;
        view.show(slot, 32, 64, 32, new SectionMesh(reach, null, null, SectionOpenings.ALL));
        assertEquals(1, view.packets());
        view.update(projection, new Matrix4f(), 40, 64, 40, false);
        assertEquals(1, view.visible.count);
        assertEquals(slot, view.visible.slots[0]);
    }

    // ---- Random worlds, and random views of them.

    private static void forEachLook(BiConsumer<TestWorld, Look> test) {
        var random = new Random(0x7e44);
        for (int i = 0; i < 40; i++) {
            var world = new TestWorld(random, i % 3 == 0 ? 16 : 8);
            for (int look = 0; look < 40; look++) {
                if (look % 10 == 5) world.movePlayer();
                test.accept(world, Look.random(random, world));
            }
        }
    }

    /** @param reachesOut whether some of its geometry lies outside of the section */
    private record Section(
            int x, int y, int z, long openings, boolean hasSolid, boolean hasWater, boolean reachesOut) {}

    /** Coordinates are in sections, those of the camera in blocks. */
    private record Look(Matrix4f projection, Matrix4f view, double x, double y, double z, boolean isBuried) {
        static Look random(Random random, TestWorld world) {
            double x = (world.firstX + random.nextDouble() * SIZE) * 16;
            double z = (world.firstZ + random.nextDouble() * SIZE) * 16;
            boolean outside = random.nextInt(8) == 0;
            double y = outside ? random.nextDouble() * 600 - 200 : random.nextDouble() * world.sizeY * 16;
            float fieldOfView = (float) Math.toRadians(30 + random.nextInt(80));
            // Some look exactly along an axis, or straight up or down.
            float pitch = random.nextInt(4) == 0 ? random.nextInt(3) * 90 - 90 : random.nextFloat() * 180 - 90;
            float yaw = random.nextInt(4) == 0 ? random.nextInt(4) * 90 : random.nextFloat() * 360;
            return new Look(
                    new Matrix4f().perspective(fieldOfView, 1.7f, 0.05f, SIZE * 16),
                    new Matrix4f().rotateX((float) Math.toRadians(pitch)).rotateY((float) Math.toRadians(yaw)),
                    x,
                    y,
                    z,
                    random.nextInt(8) == 0);
        }

        Matrix4f clip() {
            return new Matrix4f(projection).mul(view);
        }

        int sectionX() {
            return (int) Math.floor(x / 16);
        }

        /** The open space below the world is one layer, and that above it another one. */
        int layer(int sizeY) {
            return Math.max(-1, Math.min(sizeY, (int) Math.floor(y / 16)));
        }

        int sectionZ() {
            return (int) Math.floor(z / 16);
        }

        int columnsTo(Section section) {
            return Math.abs(section.x - sectionX()) + Math.abs(section.z - sectionZ());
        }

        int layersAbove(Section section, int sizeY) {
            return section.y - layer(sizeY);
        }

        /** Tries 5 x 5 x 5 points of the section. */
        boolean showsPartOf(Section section) {
            var clip = clip();
            for (int dx = 0; dx <= 16; dx += 4) {
                for (int dy = 0; dy <= 16; dy += 4) {
                    for (int dz = 0; dz <= 16; dz += 4) {
                        var point = clip.transform(new Vector4f(
                                (float) (section.x * 16 + dx - x),
                                (float) (section.y * 16 + dy - y),
                                (float) (section.z * 16 + dz - z),
                                1));
                        if (Math.abs(point.x) < point.w && Math.abs(point.y) < point.w && Math.abs(point.z) < point.w) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }
    }

    private static final class TestWorld {
        final VisibleSections view = new VisibleSections();
        /** What {@link #view} should know, by slot. */
        final Map<Integer, Section> sections = new HashMap<>();

        final Random random;
        final int sizeY;
        int firstX, firstZ;

        TestWorld(Random random, int sizeY) {
            this.random = random;
            this.sizeY = sizeY;
            firstX = random.nextInt(4000) - 2000;
            firstZ = random.nextInt(4000) - 2000;
            view.resize(SIZE, sizeY, SIZE);
            view.place(firstX, firstZ);
            buildSections(1);
        }

        int slot(int x, int y, int z) {
            return (Math.floorMod(z, SIZE) * sizeY + y) * SIZE + Math.floorMod(x, SIZE);
        }

        boolean isInside(int x, int z) {
            return x >= firstX && x < firstX + SIZE && z >= firstZ && z < firstZ + SIZE;
        }

        /** Replaces some of the sections. */
        void buildSections(float part) {
            for (int x = firstX; x < firstX + SIZE; x++) {
                for (int z = firstZ; z < firstZ + SIZE; z++) {
                    for (int y = 0; y < sizeY; y++) if (random.nextFloat() <= part) buildSection(x, y, z);
                }
            }
        }

        private void buildSection(int x, int y, int z) {
            long openings = switch (random.nextInt(4)) {
                case 0, 1 -> SectionOpenings.ALL;
                case 2 -> random.nextLong() & SectionOpenings.ALL;
                default -> random.nextLong() & random.nextLong() & SectionOpenings.ALL;
            };
            boolean hasSolid = random.nextInt(3) != 0, hasWater = random.nextInt(6) == 0;
            boolean reachesOut = hasSolid && random.nextInt(40) == 0;
            var solid = hasSolid ? packet(reachesOut ? -2 : 0) : null;
            var water = hasWater ? packet(0) : null;
            view.show(slot(x, y, z), x * 16, y * 16, z * 16, new SectionMesh(solid, water, null, openings));
            sections.put(slot(x, y, z), new Section(x, y, z, openings, hasSolid, hasWater, reachesOut));
        }

        private static MeshPacket packet(int lowX) {
            return new MeshPacket(null, 16, 1, null, MeshBounds.of(lowX, 0, 0, 16, 16, 16), false);
        }

        /** The grid follows the player. Columns that have left it are cleared, and others take their places. */
        void movePlayer() {
            int oldX = firstX, oldZ = firstZ;
            firstX += random.nextInt(3) - 1;
            firstZ += random.nextInt(3) - 1;
            for (int x = oldX; x < oldX + SIZE; x++) {
                for (int z = oldZ; z < oldZ + SIZE; z++) {
                    if (isInside(x, z)) continue;
                    view.clearColumn(slot(x, 0, z));
                    for (int y = 0; y < sizeY; y++) sections.remove(slot(x, y, z));
                }
            }
            view.place(firstX, firstZ);
            buildSections(0.1f);
        }

        /** The slots that {@link VisibleSections} finds. */
        List<Integer> look(Look look, boolean wallsHide) {
            view.wallsHide = wallsHide;
            view.update(look.projection, look.view, look.x, look.y, look.z, look.isBuried);
            var result = listOf(view.visible);
            assertEquals(result.size(), new HashSet<>(result).size(), "a section is listed twice");
            assertTrue(sections.keySet().containsAll(result), "a section is listed that does not exist");
            return result;
        }

        /**
         * The slots that a line of sight leads to, one section at a time.
         *
         * @param slack how many blocks around the picture count as inside
         */
        Set<Integer> search(Look look, float slack) {
            var planes = planesAround(look.clip());
            int layer = look.layer(sizeY);
            boolean wallsHide = !look.isBuried && layer >= 0 && layer < sizeY;
            var start = new Place(look.sectionX(), layer, look.sectionZ());
            // The sides through which one can enter each section. By distance from the camera, so that all of them are
            // known when a section's turn comes.
            var entrances = new HashMap<Place, Integer>();
            var waiting = new ArrayDeque<Place>();
            waiting.add(start);
            entrances.put(start, 0);
            var found = new HashSet<Integer>();
            while (!waiting.isEmpty()) {
                var place = waiting.poll();
                boolean isInWorld = place.y >= 0 && place.y < sizeY;
                var section = isInWorld ? sections.get(slot(place.x, place.y, place.z)) : null;
                if (section != null && (section.hasSolid || section.hasWater)) {
                    found.add(slot(place.x, place.y, place.z));
                }
                for (int side = 0; side < 6; side++) {
                    var next = place.neighbour(side);
                    if (next.stepsFrom(start) < place.stepsFrom(start)) continue;
                    if (!isInside(next.x, next.z) || next.y < -1 || next.y > sizeY) continue;
                    boolean isOpen = !wallsHide
                            || section == null
                            || place.equals(start)
                            || isConnected(section.openings, entrances.get(place), side);
                    if (!isOpen || !isInPicture(planes, next, look, slack)) continue;
                    if (!entrances.containsKey(next)) waiting.add(next);
                    int oppositeSide = side ^ 1;
                    entrances.merge(next, 1 << oppositeSide, (a, b) -> a | b);
                }
            }
            return found;
        }

        private static boolean isConnected(long openings, int entrances, int exit) {
            for (int side = 0; side < 6; side++) {
                if ((entrances >> side & 1) != 0 && (openings >>> side * 6 + exit & 1) != 0) return true;
            }
            return false;
        }

        private boolean isInPicture(float[][] planes, Place place, Look look, float slack) {
            for (var plane : planes) {
                // The open space above and below the world has no end.
                if (place.y < 0 && plane[1] < 0 || place.y == sizeY && plane[1] > 0) continue;
                // The corner that is the furthest on the inside.
                double x = (place.x + (plane[0] > 0 ? 1 : 0)) * 16 - look.x;
                double y = (place.y + (plane[1] > 0 ? 1 : 0)) * 16 - look.y;
                double z = (place.z + (plane[2] > 0 ? 1 : 0)) * 16 - look.z;
                double extra = slack * (Math.abs(plane[0]) + Math.abs(plane[1]) + Math.abs(plane[2]));
                if (plane[0] * x + plane[1] * y + plane[2] * z + plane[3] + extra < 0) return false;
            }
            return true;
        }

        /** Left, right, bottom, top, near and far. A point is inside if ax + by + cz + d is not negative. */
        private static float[][] planesAround(Matrix4f clip) {
            var planes = new float[6][4];
            for (int plane = 0; plane < 6; plane++) {
                int sign = plane % 2 == 0 ? 1 : -1;
                for (int i = 0; i < 4; i++) planes[plane][i] = clip.get(i, 3) + sign * clip.get(i, plane / 2);
            }
            return planes;
        }
    }

    /** A section, or a part of the open space above or below the world. */
    private record Place(int x, int y, int z) {
        /** Sides are numbered as by BTA: west, east, bottom, top, north, south. */
        Place neighbour(int side) {
            int step = side % 2 == 0 ? -1 : 1;
            return switch (side / 2) {
                case 0 -> new Place(x + step, y, z);
                case 1 -> new Place(x, y + step, z);
                default -> new Place(x, y, z + step);
            };
        }

        int stepsFrom(Place other) {
            return Math.abs(x - other.x) + Math.abs(y - other.y) + Math.abs(z - other.z);
        }
    }

    private static List<Integer> listOf(SlotList list) {
        var result = new ArrayList<Integer>();
        for (int i = 0; i < list.count; i++) result.add(list.slots[i]);
        return result;
    }
}
