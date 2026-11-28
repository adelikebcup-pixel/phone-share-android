package com.localshare.phone;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Decodes bounded previews; only compressed JPEG bytes are retained between requests. */
final class ThumbnailProvider {
    private static final int MAX_CACHE_BYTES=8*1024*1024,MAX_CACHE_ITEMS=256;
    private static final long CACHE_MS=30000,MAX_FULL_FRAME_PIXELS=4L*1024*1024;
    private final Semaphore decodeSlots=new Semaphore(2,true);
    private final LinkedHashMap<String,Entry> cache=new LinkedHashMap<>(16,0.75f,true);
    private int cacheBytes;
    private long epoch;
    private static final class Entry { final byte[] bytes;final long expires;Entry(byte[] bytes) { this.bytes=bytes;expires=System.currentTimeMillis()+CACHE_MS; } }
    byte[] get(File file,int requestedSize) throws IOException {
        checkInterrupted();int size=Math.max(160,Math.min(320,requestedSize));
        String kind=FileRepository.type(file);if(!kind.equals("image")&&!kind.equals("video")) throw new FileRepository.Error(415,"该文件类型不支持缩略图");
        long modified=file.lastModified(),length=file.length();String key=file.getCanonicalPath()+"\n"+modified+"\n"+length+"\n"+size;long generation;
        synchronized(cache) { purge();Entry cached=cache.get(key);if(cached!=null) return cached.bytes;generation=epoch; }
        boolean acquired=false;
        try {
            acquired=decodeSlots.tryAcquire(5,TimeUnit.SECONDS);if(!acquired) throw new FileRepository.Error(503,"缩略图正在生成，请稍后刷新");
            checkInterrupted();synchronized(cache) { purge();Entry cached=cache.get(key);if(cached!=null) return cached.bytes; }
            byte[] bytes=generate(file,kind,size);checkInterrupted();
            if(file.isFile()&&modified==file.lastModified()&&length==file.length()) synchronized(cache) { if(generation==epoch) { Entry old=cache.put(key,new Entry(bytes));if(old!=null) cacheBytes-=old.bytes.length;cacheBytes+=bytes.length;purge(); } }
            return bytes;
        } catch(InterruptedException e) { Thread.currentThread().interrupt();throw new InterruptedIOException("共享服务已停止"); }
        finally { if(acquired) decodeSlots.release(); }
    }
    void clear() { synchronized(cache) { cache.clear();cacheBytes=0;epoch++; } }
    private void purge() { long now=System.currentTimeMillis();Iterator<Map.Entry<String,Entry>> it=cache.entrySet().iterator();while(it.hasNext()) { Entry item=it.next().getValue();if(item.expires<=now) { cacheBytes-=item.bytes.length;it.remove(); } }it=cache.entrySet().iterator();while((cacheBytes>MAX_CACHE_BYTES||cache.size()>MAX_CACHE_ITEMS)&&it.hasNext()) { cacheBytes-=it.next().getValue().bytes.length;it.remove(); } }
    private static void checkInterrupted() throws InterruptedIOException { if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException("共享服务已停止"); }
    private static byte[] generate(File file,String kind,int size) throws IOException {
        Bitmap original=null,scaled=null;
        try {
            original=kind.equals("video")?videoFrame(file,size):imageFrame(file,size);
            if(original==null||original.getWidth()<1||original.getHeight()<1) throw new FileRepository.Error(415,"无法生成此格式的缩略图");
            checkInterrupted();
            if(kind.equals("image")) { Bitmap oriented=orient(original,file);if(oriented!=original) { original.recycle();original=oriented; } }
            checkInterrupted();float factor=Math.min(1f,(float)size/Math.max(original.getWidth(),original.getHeight()));
            int width=Math.max(1,Math.round(original.getWidth()*factor)),height=Math.max(1,Math.round(original.getHeight()*factor));
            scaled=width==original.getWidth()&&height==original.getHeight()?original:Bitmap.createScaledBitmap(original,width,height,true);
            ByteArrayOutputStream out=new ByteArrayOutputStream(16384);if(!scaled.compress(Bitmap.CompressFormat.JPEG,82,out)) throw new FileRepository.Error(415,"无法生成此格式的缩略图");
            byte[] bytes=out.toByteArray();if(bytes.length>512*1024) throw new FileRepository.Error(503,"缩略图生成失败");return bytes;
        } catch(OutOfMemoryError e) { throw new FileRepository.Error(503,"内存不足，请稍后刷新缩略图"); }
        catch(RuntimeException e) { throw new FileRepository.Error(415,"此格式无法生成缩略图，请打开原文件"); }
        finally { if(scaled!=null&&scaled!=original) scaled.recycle();if(original!=null) original.recycle(); }
    }
    private static Bitmap imageFrame(File file,int size) throws IOException {
        BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;BitmapFactory.decodeFile(file.getPath(),bounds);
        if(bounds.outWidth<=0||bounds.outHeight<=0) throw new FileRepository.Error(415,"浏览器或手机不支持此图片格式");
        BitmapFactory.Options options=new BitmapFactory.Options();options.inPreferredConfig=Bitmap.Config.RGB_565;options.inSampleSize=1;
        while(Math.max(bounds.outWidth/options.inSampleSize,bounds.outHeight/options.inSampleSize)>size*2&&options.inSampleSize<=1<<28) options.inSampleSize*=2;
        checkInterrupted();return BitmapFactory.decodeFile(file.getPath(),options);
    }
    private static Bitmap videoFrame(File file,int size) throws IOException {
        MediaMetadataRetriever retriever=new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getPath());checkInterrupted();
            if(Build.VERSION.SDK_INT>=27) return retriever.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,size,size);
            long width=number(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)),height=number(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            if(width<=0||height<=0||width>MAX_FULL_FRAME_PIXELS/height) throw new FileRepository.Error(415,"此设备无法安全生成该视频缩略图");
            return retriever.getFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
        } finally { try { retriever.release(); } catch(Exception ignored) {} }
    }
    private static Bitmap orient(Bitmap bitmap,File file) {
        try {
            int direction=new ExifInterface(file.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL);Matrix matrix=new Matrix();
            switch(direction) {
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:matrix.postScale(-1,1);break;
                case ExifInterface.ORIENTATION_ROTATE_180:matrix.postRotate(180);break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL:matrix.postScale(1,-1);break;
                case ExifInterface.ORIENTATION_TRANSPOSE:matrix.postRotate(90);matrix.postScale(-1,1);break;
                case ExifInterface.ORIENTATION_ROTATE_90:matrix.postRotate(90);break;
                case ExifInterface.ORIENTATION_TRANSVERSE:matrix.postRotate(-90);matrix.postScale(-1,1);break;
                case ExifInterface.ORIENTATION_ROTATE_270:matrix.postRotate(-90);break;
                default:return bitmap;
            }
            return Bitmap.createBitmap(bitmap,0,0,bitmap.getWidth(),bitmap.getHeight(),matrix,true);
        } catch(IOException|RuntimeException ignored) { return bitmap; }
    }
    private static long number(String value) { try { return Long.parseLong(value); } catch(Exception ignored) { return 0; } }
}
