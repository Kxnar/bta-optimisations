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
    private boolean valid;
    private long x, y, z;

    public void invalidate() { valid = false; }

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
        return false;
    }
}
