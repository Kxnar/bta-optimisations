package dev.kxnar.bta.mesh;

public interface CompiledView {
    boolean btaopt$cullable();

    Section.Shape btaopt$shape(long epoch);
}
