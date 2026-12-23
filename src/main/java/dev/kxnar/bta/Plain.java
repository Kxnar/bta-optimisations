package dev.kxnar.bta;

import org.joml.primitives.AABBd;

/** The logic of a block. */
public interface Plain {
    /** Its live bounds if nothing can collide with it anywhere else, or null. */
    AABBd btaopt$plain();
}
