package dev.kxnar.bta.vulkan;

import dev.kxnar.bta.mesh.VisibleSections;

/**
 * The world is cut into regions of 512 by 512 blocks. BTA gives vertices relative to the corner of their region, as
 * floats further out would be less exact.
 *
 * <p>A draw has one number for free, which Vulkan calls the first instance. It tells the vertex shader where the mesh is
 * and which region it belongs to: 26 bits of address and 5 bits of region.
 */
record TerrainRegions(int lowX, int lowZ, int width) {
    /** How many there can be at once. */
    static final int COUNT = 32;

    private static final int ADDRESS_BITS = 26;
    private static final int BLOCKS_SHIFT = 9;
    /** From columns of chunks to regions. */
    private static final int COLUMNS_SHIFT = BLOCKS_SHIFT - 4;

    /** Those that the renderer's grid touches. */
    static TerrainRegions of(VisibleSections view) {
        int lowX = view.firstX() >> COLUMNS_SHIFT, lowZ = view.firstZ() >> COLUMNS_SHIFT;
        int highX = view.firstX() + view.width() - 1 >> COLUMNS_SHIFT;
        return new TerrainRegions(lowX, lowZ, highX - lowX + 1);
    }

    /**
     * @param address of a mesh
     * @param x,z a block of its section
     */
    int instance(int address, int x, int z) {
        int region = ((z >> BLOCKS_SHIFT) - lowZ) * width + (x >> BLOCKS_SHIFT) - lowX;
        return address | region << ADDRESS_BITS;
    }

    static int regionOf(int instance) {
        return instance >>> ADDRESS_BITS;
    }

    /** The lowest block of a region. */
    int x(int region) {
        return region % width + lowX << BLOCKS_SHIFT;
    }

    int z(int region) {
        return region / width + lowZ << BLOCKS_SHIFT;
    }
}
