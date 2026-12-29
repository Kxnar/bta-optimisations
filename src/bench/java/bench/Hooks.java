package bench;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Leaves out the mixins that a run does not need, so that they cannot slow it down. */
public final class Hooks implements IMixinConfigPlugin {
    private static final Set<String> FOR_REOPENING = Set.of("ChunkWritesMixin", "ChunkReadMixin");

    @Override
    public boolean shouldApplyMixin(String target, String mixin) {
        String name = mixin.substring(mixin.lastIndexOf('.') + 1);
        if (name.equals("PortalReturnMixin")) return Options.PORTAL_RETURN;
        if (name.equals("KeyboardAndMouseMixin")) return !Options.SCRIPT.isEmpty();
        // Some of these are for classes of our mod, which other clients do not have.
        if (name.startsWith("PartTimers")) return Parts.ON && exists(target);
        if (FOR_REOPENING.contains(name)) return Options.REOPEN > 0;
        return true;
    }

    private static boolean exists(String type) {
        return Hooks.class.getClassLoader().getResource(type.replace('.', '/') + ".class") != null;
    }

    @Override
    public void onLoad(String mixinPackage) {}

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
