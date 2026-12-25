package btaoptimisations.vulkan;

import org.joml.Matrix4f;

/**
 * The view that a frame shows, as the thread that records it needs to know it. The game may have moved on by then.
 *
 * @param projection BTA's, with a depth from -1 to 1
 * @param view applies to positions relative to x y z
 * @param isBuried whether the camera is in a block, so that walls hide nothing from it
 * @param facesAreCulled whether the back of a face is not drawn
 * @param nearestWaterFirst whether only the first layer of water shows, because BTA draws its depth before its colour
 */
record TerrainCamera(
        Matrix4f projection,
        Matrix4f view,
        double x,
        double y,
        double z,
        boolean isBuried,
        boolean facesAreCulled,
        boolean nearestWaterFirst) {

    // Positions for the GPU are relative to the camera's block, so that they are small enough for exact floats.

    int blockX() {
        return (int) Math.floor(x);
    }

    int blockY() {
        return (int) Math.floor(y);
    }

    int blockZ() {
        return (int) Math.floor(z);
    }
}
