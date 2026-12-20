package dev.kxnar.bta;

import java.nio.*;
import org.joml.Matrix4f;

/** Stable compaction of completed 37-byte instances, before the single GL transfer. */
public final class ParticleClip {
    public interface Program { boolean btaopt$billboards(); }
    private final Matrix4f identity=new Matrix4f();
    private final Matrix4f inv=new Matrix4f();

    public int compact(ByteBuffer data,int count,Matrix4f projection,Matrix4f view,Matrix4f model) {
        if (data.order()!=ByteOrder.nativeOrder() || data.position()!=37L*count
                || !projection.isFinite() || !view.isFinite() || !model.equals(identity)
                || projection.m03()!=0 || projection.m13()!=0 || projection.m23()!=-1 || projection.m33()!=0
                || view.m03()!=0 || view.m13()!=0 || view.m23()!=0 || view.m33()!=1) return count;
        view.invert(inv);
        if (!inv.isFinite() || inv.m03()!=0 || inv.m13()!=0) return count;
        // With the stock vertex shader, clip W is minus the view-space Z.
        // Enclose both inverse-view billboard axes separately. Keep a wide
        // margin for float rounding and always submit at least one instance
        // so the ordinary binds, uniforms and draw setup still take place.
        double a=view.m02(),b=view.m12(),c=view.m22(),d=view.m32();
        double extent=Math.abs(a)*(Math.abs(inv.m00())+Math.abs(inv.m10()))
                     +Math.abs(b)*(Math.abs(inv.m01())+Math.abs(inv.m11()))
                     +Math.abs(c)*(Math.abs(inv.m02())+Math.abs(inv.m12()));
        if (!(extent<=16 && Math.abs(a)+Math.abs(b)+Math.abs(c)<=4 && Math.abs(d)<=1024)) return count;
        int kept=0;
        for (int i=0;i<count;i++) {
            int at=i*37;
            float x=data.getFloat(at), y=data.getFloat(at+4), z=data.getFloat(at+8), scale=data.getFloat(at+12);
            if (i!=0 && Math.abs(x)<=4096 && Math.abs(y)<=4096 && Math.abs(z)<=4096 && Math.abs(scale)<=64
                    && a*x+b*y+c*z+d>1+extent*Math.abs(scale)) continue;
            if (kept!=i) data.put(kept*37,data,at,37);
            kept++;
        }
        data.position(kept*37);
        return kept;
    }
}
