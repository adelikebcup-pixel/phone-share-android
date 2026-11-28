package android.media;

import android.graphics.Bitmap;

/** No fake video frame success: positive video thumbnail checks run on real Android. */
public final class MediaMetadataRetriever {
    public static final int OPTION_CLOSEST_SYNC = 2, METADATA_KEY_VIDEO_WIDTH = 18, METADATA_KEY_VIDEO_HEIGHT = 19;
    public void setDataSource(String path) {}
    public String extractMetadata(int key) { return null; }
    public Bitmap getFrameAtTime(long time, int option) { return null; }
    public Bitmap getScaledFrameAtTime(long time, int option, int width, int height) { return null; }
    public void release() {}
}
