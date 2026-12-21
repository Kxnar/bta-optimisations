package dev.kxnar.bta;

import org.joml.Matrix4f;

/** A view is reusable only for identical planes and an identical camera subtraction. */
public final class ViewState {
    public interface Source {
        boolean btaopt$match(ViewState previous, float partial);
    }
    public interface Ready {
        boolean btaopt$ready();
    }

    private final Matrix4f projection = new Matrix4f();
    private final VisibilityGraph graph = new VisibilityGraph();
    private boolean valid;
    private long x, y, z;

    private org.joml.FrustumIntersection planes;
    private double cx,cy,cz;

    public void bind(org.joml.FrustumIntersection current,double x,double y,double z) {
        planes=current;
        cx=x;
        cy=y;
        cz=z;
    }

    public boolean outside(int x,int y,int z) {
        if (planes==null) return false;
        // ChunkRenderer.setPosInner uses a six-block skirt on both sides.
        float x0=(float)(x-6.0-cx),y0=(float)(y-6.0-cy),z0=(float)(z-6.0-cz);
        float x1=(float)(x+22.0-cx),y1=(float)(y+22.0-cy),z1=(float)(z+22.0-cz);
        return graph.reject(planes,x0,y0,z0,x1,y1,z1) || !planes.testAab(x0,y0,z0,x1,y1,z1);
    }

    public void invalidate() { valid = false; planes=null; graph.reset(); }

    public boolean match(Matrix4f current, double cx, double cy, double cz) {
        if (!current.isFinite() || !Double.isFinite(cx) || !Double.isFinite(cy) || !Double.isFinite(cz)) {
            invalidate();
            return false;
        }
        long a = Double.doubleToRawLongBits(cx), b = Double.doubleToRawLongBits(cy), c = Double.doubleToRawLongBits(cz);
        if (valid && x == a && y == b && z == c && projection.equals(current)) return true;
        projection.set(current);
        x = a;
        y = b;
        z = c;
        valid = true;
        graph.reset();
        return false;
    }
}
