package dev.kxnar.bta;

import java.util.BitSet;

public interface TrackedSlot {
    void btaopt$owner(DirtyList owner);
    void btaopt$track(BitSet candidates, BitSet pending, int index, VisibilityRows rows);
    net.minecraft.core.world.pos.TilePosc btaopt$position();
    float btaopt$distSq(double cx, double cy, double cz);
}
