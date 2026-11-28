package android.graphics;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

public final class BitmapFactory {
    public static final class Options {
        public int outWidth = -1, outHeight = -1, inSampleSize = 1;
        public boolean inJustDecodeBounds;
        public Bitmap.Config inPreferredConfig;
    }
    public static Bitmap decodeFile(String path, Options options) {
        try (ImageInputStream stream = ImageIO.createImageInputStream(new File(path))) {
            if (stream == null) return null;
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream); if (!readers.hasNext()) return null;
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true); options.outWidth = reader.getWidth(0); options.outHeight = reader.getHeight(0);
                if (options.inJustDecodeBounds) return null;
                BufferedImage image = reader.read(0);
                int width = Math.max(1, image.getWidth() / Math.max(1, options.inSampleSize));
                int height = Math.max(1, image.getHeight() / Math.max(1, options.inSampleSize));
                BufferedImage rgb = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = rgb.createGraphics(); graphics.drawImage(image, 0, 0, width, height, null); graphics.dispose();
                return new Bitmap(rgb);
            } finally { reader.dispose(); }
        } catch (IOException | RuntimeException failure) { return null; }
    }
}
