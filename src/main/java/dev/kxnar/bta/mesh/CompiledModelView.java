package dev.kxnar.bta.mesh;

public interface CompiledModelView {
    boolean btaopt$cullable();

    PaddedSection.Shape btaopt$shape(long epoch);
}
