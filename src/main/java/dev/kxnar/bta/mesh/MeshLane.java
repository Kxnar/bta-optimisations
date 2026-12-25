package dev.kxnar.bta.mesh;

/** Both halves of an all-cube section. Reused by one thread. */
final class MeshLane {
    private final Section.Packed first = new Section.Packed(), second = new Section.Packed();
    private Section section;

    void whole(Section section) {
        this.section = section;
        if (!section.pack(0, 16, first) || !section.pack(16, 16, second))
            throw new IllegalStateException("section too large");
    }

    Section section() {
        return section;
    }

    int size() {
        return first.size() + second.size();
    }

    void each(Section.Run visitor) {
        first.each(visitor);
        second.each(visitor);
    }

    void write(java.nio.ByteBuffer target) {
        first.write(target);
        second.write(target);
    }
}
