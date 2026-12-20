package dev.kxnar.bta;

import java.util.BitSet;

public interface TrackedSlot {
    void btaopt$owner(DirtyList owner);
    void btaopt$track(BitSet candidates, BitSet pending, int index);
}
