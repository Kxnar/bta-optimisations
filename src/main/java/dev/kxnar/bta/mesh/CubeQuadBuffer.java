package dev.kxnar.bta.mesh;

import java.nio.ByteBuffer;

/** Both halves of an all-cube section. Reused by one thread. */
final class CubeQuadBuffer {
    private final PaddedSection.Packed first = new PaddedSection.Packed(), second = new PaddedSection.Packed();
    private PaddedSection section;

    void whole(PaddedSection section) {
        this.section = section;
        if (!section.pack(0, 16, first) || !section.pack(16, 16, second))
            throw new IllegalStateException("section too large");
    }

    PaddedSection section() {
        return section;
    }

    int size() {
        return first.size() + second.size();
    }

    void each(PaddedSection.Run visitor) {
        first.each(visitor);
        second.each(visitor);
    }

    void write(ByteBuffer target) {
        first.write(target);
        second.write(target);
    }
}
