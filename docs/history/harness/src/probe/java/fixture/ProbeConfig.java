package fixture;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** Keep block read instrumentation out of ordinary workloads. */
public final class ProbeConfig implements IMixinConfigPlugin {
    public boolean shouldApplyMixin(String target, String mixin) {
        if (mixin.endsWith(".TerrainWitness")) return Boolean.getBoolean("fixture.renderProfile");
        if (mixin.endsWith(".LegacyClockWitness")) return Boolean.getBoolean("fixture.legacyClock");
        if (mixin.endsWith(".SplitWitness")) return Boolean.getBoolean("fixture.adaptiveTrial");
        if (mixin.endsWith(".RiverWitness"))
            return Boolean.getBoolean("fixture.verify") && Boolean.getBoolean("fixture.overworld");
        if (mixin.contains(".StreamWitness$")) return Boolean.getBoolean("fixture.streamAudit");
        if (mixin.contains(".LifecycleWitness$")) return Boolean.getBoolean("fixture.lifecycle");
        if (mixin.contains(".PipelineWitness$")) return Boolean.getBoolean("fixture.pipelineTrace");
        if (mixin.endsWith(".DropRandomWitness") || mixin.endsWith(".OverlayWitness"))
            return Boolean.getBoolean("fixture.population");
        return true;
    }

    public void onLoad(String pkg) {}

    public String getRefMapperConfig() {
        return null;
    }

    public List<String> getMixins() {
        return null;
    }

    public void acceptTargets(Set<String> own, Set<String> others) {}

    public void preApply(String name, ClassNode node, String mixin, IMixinInfo info) {}

    public void postApply(String name, ClassNode node, String mixin, IMixinInfo info) {}
}
