package android.media;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Paths;

/** Reads real JPEG EXIF orientation; never derives metadata from a fixture name. */
public final class ExifInterface {
    public static final String TAG_ORIENTATION = "Orientation";
    public static final int ORIENTATION_UNDEFINED=0, ORIENTATION_NORMAL=1, ORIENTATION_FLIP_HORIZONTAL=2, ORIENTATION_ROTATE_180=3,
        ORIENTATION_FLIP_VERTICAL=4, ORIENTATION_TRANSPOSE=5, ORIENTATION_ROTATE_90=6, ORIENTATION_TRANSVERSE=7, ORIENTATION_ROTATE_270=8;
    private int orientation;
    public ExifInterface(String path) throws IOException {
        byte[] data = Files.readAllBytes(Paths.get(path));
        if (data.length < 4 || (data[0]&255) != 255 || (data[1]&255) != 216) return;
        for (int index=2; index+4<data.length;) {
            if ((data[index]&255) != 255) break; int marker=data[index+1]&255;
            if (marker==218 || marker==217) break;
            int length=((data[index+2]&255)<<8)|(data[index+3]&255); if(length<2||index+2+length>data.length) break;
            int payload=index+4;
            if(marker==225 && length>=28 && data[payload]=='E' && data[payload+1]=='x' && data[payload+2]=='i' && data[payload+3]=='f') {
                int tiff=payload+6;
                try {
                    ByteBuffer bytes=ByteBuffer.wrap(data).order(data[tiff]=='I'?ByteOrder.LITTLE_ENDIAN:ByteOrder.BIG_ENDIAN);
                    int directory=tiff+bytes.getInt(tiff+4), entries=bytes.getShort(directory)&65535;
                    for(int entry=0; entry<entries; entry++) { int offset=directory+2+entry*12; if((bytes.getShort(offset)&65535)==274) { orientation=bytes.getShort(offset+8)&65535; return; } }
                } catch(IndexOutOfBoundsException invalid) { return; }
            }
            index+=length+2;
        }
    }
    public int getAttributeInt(String tag, int fallback) { return TAG_ORIENTATION.equals(tag)&&orientation>=1&&orientation<=8 ? orientation : fallback; }
}
