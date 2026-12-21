package dev.kxnar.bta.vk;

import java.util.*;
import net.minecraft.client.render.renderer.*;
import net.minecraft.client.render.terrain.*;
import org.joml.Vector3d;

/** Per terrain renderer. Geometry stays in the real VBO. Packet revisions,
 * visibility and command ranges are validated independently by DrawCommands. */
public final class RegionPlan {
    private static long revision;
    private static final boolean AUDIT=Boolean.getBoolean("btaopt.audit");
    public static long hits,misses,submissions,empty;
    public static void invalidate() { revision++; }
    private final ArrayList<RenderRegion<?>> visible=new ArrayList<>();
    private long version=-1;
    private int calls;

    public int draw(RegionBuffer<?> regions,Vector3d camera,int pass) {
        if (version!=revision) {
            visible.clear();
            calls=0;
            var all=regions.getAllRegions();
            for (int i=0;i<all.size();i++) {
                var region=all.get(i);
                var list=region.renderLists[pass];
                if (list==null || list.size()==0) continue;
                calls++;
                if (list.visibleEntryCount()!=0) visible.add(region);
            }
            version=revision;
            misses++;
        } else hits++;
        if (AUDIT) {
            int i=0,n=0;
            for (var region:regions.getAllRegions()) {
                var list=region.renderLists[pass];
                if (list==null || list.size()==0) continue;
                n++;
                if (list.visibleEntryCount()!=0 && visible.get(i++)!=region)
                    throw new AssertionError("visible region order");
            }
            if (i!=visible.size() || n!=calls) throw new AssertionError("stale region plan");
        }
        // Preserve the debug counter including populated but fully culled lists.
        empty+=calls-visible.size();
        submissions+=visible.size();
        for (int i=0;i<visible.size();i++) {
            var r=visible.get(i);
            GLRenderer.pushFrame();
            GLRenderer.modelM4f().translate((float)((r.posX<<9)-camera.x),(float)-camera.y,(float)((r.posZ<<9)-camera.z));
            GLRenderer.globalSetUniforms(Shaders.TERRAIN);
            r.renderLists[pass].draw();
            GLRenderer.popFrame();
        }
        return calls;
    }
}
