package btaoptimisations.startup;

import java.util.Set;

/**
 * One method of the game that a mixin changes.
 *
 * @param mod the id of the mod that the mixin is from
 * @param owner the class of the game, with slashes, or {@link #ANY}
 * @param method the method's name, or {@link #ANY} if it cannot be told
 * @param replaces whether code of the game is taken away, as by an overwrite or a redirect. A mixin that injects at the
 *     same place would then fail or never run.
 * @param calls the calls that a redirect takes away. Empty if it is no redirect.
 */
public record ModChange(String mod, String owner, String method, boolean replaces, Set<String> calls) {
    static final String ANY = "*";

    /** What to assume of a mod that could not be examined. */
    static ModChange everything(String mod) {
        return new ModChange(mod, ANY, ANY, true, Set.of());
    }

    boolean isOverwrite() {
        return replaces && calls.isEmpty();
    }

    boolean isSameMethod(ModChange other) {
        return isSame(owner, other.owner) && isSame(method, other.method);
    }

    static boolean isSame(String name, String other) {
        return name.equals(ANY) || other.equals(ANY) || name.equals(other);
    }
}
