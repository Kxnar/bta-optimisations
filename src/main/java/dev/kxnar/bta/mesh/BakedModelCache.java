package dev.kxnar.bta.mesh;

/** A value derived from the loaded models and atlas. Any mesh thread may publish one. */
public record BakedModelCache<T>(long epoch, T value) {}
