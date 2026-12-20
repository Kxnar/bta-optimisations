package fixture;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.*;

/** Keep block read instrumentation out of ordinary workloads. */
public final class ProbeConfig implements IMixinConfigPlugin {
    public boolean shouldApplyMixin(String target,String mixin) {
        return !mixin.endsWith(".OverlayWitness") || Boolean.getBoolean("fixture.population");
    }
    public void onLoad(String pkg) {}
    public String getRefMapperConfig() { return null; }
    public List<String> getMixins() { return null; }
    public void acceptTargets(Set<String> own,Set<String> others) {}
    public void preApply(String name,ClassNode node,String mixin,IMixinInfo info) {}
    public void postApply(String name,ClassNode node,String mixin,IMixinInfo info) {}
}
