package bench;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Measurements run without the hooks that only {@link Reopen} needs. */
public final class Hooks implements IMixinConfigPlugin {
    @Override
    public boolean shouldApplyMixin(String target, String mixin) {
        if (mixin.endsWith(".Device"))
            return !System.getProperty("bench.play", "").isEmpty();
        if (mixin.contains(".Timed$"))
            return Parts.ON && Hooks.class.getClassLoader().getResource(target.replace('.', '/') + ".class") != null;
        return Integer.getInteger("bench.reopen", 0) > 0 || !mixin.endsWith(".Column") && !mixin.endsWith(".Storage");
    }

    @Override
    public void onLoad(String pkg) {}

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public void acceptTargets(Set<String> mine, Set<String> others) {}

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {}

    @Override
    public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
}
