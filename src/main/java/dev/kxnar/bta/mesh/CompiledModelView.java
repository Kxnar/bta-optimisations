package dev.kxnar.bta.mesh;

public interface CompiledModelView {
    boolean btaopt$cullable();

    CubeModels.Shape btaopt$shape(long epoch);
}
