package android.graphics;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import javax.imageio.ImageIO;

/** Real JVM image adapter for HTTP tests; Android codec behavior is checked on an emulator. */
public final class Bitmap {
    public enum Config { RGB_565 }
    public enum CompressFormat { JPEG }
    final BufferedImage image;
    Bitmap(BufferedImage image) { this.image = image; }
    public int getWidth() { return image.getWidth(); }
    public int getHeight() { return image.getHeight(); }
    public static Bitmap createBitmap(Bitmap source, int x, int y, int width, int height, Matrix matrix, boolean filter) {
        BufferedImage region = source.image.getSubimage(x, y, width, height);
        java.awt.geom.Rectangle2D bounds = matrix.transform.createTransformedShape(new java.awt.geom.Rectangle2D.Double(0, 0, width, height)).getBounds2D();
        BufferedImage rotated = new BufferedImage(Math.max(1, (int)Math.round(bounds.getWidth())), Math.max(1, (int)Math.round(bounds.getHeight())), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = rotated.createGraphics(); graphics.translate(-bounds.getX(), -bounds.getY()); graphics.transform(matrix.transform);
        graphics.drawImage(region, 0, 0, null); graphics.dispose(); return new Bitmap(rotated);
    }
    public static Bitmap createScaledBitmap(Bitmap source, int width, int height, boolean filter) {
        if (source.getWidth() == width && source.getHeight() == height) return source;
        BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = scaled.createGraphics();
        if (filter) graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(source.image, 0, 0, width, height, null); graphics.dispose(); return new Bitmap(scaled);
    }
    public boolean compress(CompressFormat format, int quality, OutputStream output) {
        try {
            BufferedImage rgb = image;
            if (image.getType() != BufferedImage.TYPE_INT_RGB) {
                rgb = new BufferedImage(getWidth(), getHeight(), BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = rgb.createGraphics(); graphics.drawImage(image, 0, 0, null); graphics.dispose();
            }
            return ImageIO.write(rgb, "jpeg", output);
        } catch (IOException failure) { return false; }
    }
    public void recycle() {}
}
