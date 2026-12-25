package btaoptimisations.vulkan;

import btaoptimisations.mesh.VisibleSections;

/**
 * The world is cut into regions of 512 by 512 blocks. BTA gives vertices relative to the corner of their region, as
 * floats further out would be less exact.
 *
 * <p>A draw has one number for free, which Vulkan calls the first instance. It tells the vertex shader where the mesh is
 * and which region it belongs to. Bits 0-25 are the address of the mesh in units of {@link TerrainMemory#UNIT}, and bits
 * 26-30 the number of the region. The mesh at address 5 in region 2 gives 2 * 2^26 + 5.
 *
 * @param lowX,lowZ,width in regions
 */
record TerrainRegions(int lowX, int lowZ, int width) {
    static final int MAX_REGIONS = 32;

    private static final int ADDRESS_BITS = 26;
    /** A coordinate in blocks or in chunks, shifted down by this, is the region that it lies in. */
    private static final int BLOCKS_SHIFT = 9, CHUNKS_SHIFT = BLOCKS_SHIFT - 4;

    /** Those that the renderer's grid touches. */
    static TerrainRegions of(VisibleSections view) {
        int lowX = view.firstX() >> CHUNKS_SHIFT, lowZ = view.firstZ() >> CHUNKS_SHIFT;
        int highX = view.firstX() + view.width() - 1 >> CHUNKS_SHIFT;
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
