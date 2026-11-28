package android.graphics;

import java.awt.geom.AffineTransform;

public final class Matrix {
    final AffineTransform transform = new AffineTransform();
    public boolean postRotate(float degrees) { transform.preConcatenate(AffineTransform.getRotateInstance(Math.toRadians(degrees))); return true; }
    public boolean postScale(float x, float y) { transform.preConcatenate(AffineTransform.getScaleInstance(x, y)); return true; }
}
