package btaoptimisations.entity;

import org.joml.primitives.AABBd;

/** Mixed into the logic of blocks. */
public interface PlainCollisionShape {
    /** The one box that things collide with, or null if it is not that simple. BTA may change it, so do not keep it. */
    AABBd btaopt$plain();
}
