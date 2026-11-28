package com.localshare.phone;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Filesystem operations always resolve against a canonical, explicitly shared root. */
public final class FileRepository {
    public static final class Error extends IOException { public final int status;public final String shareId;public Error(int status,String message) { this(status,message,null); } public Error(int status,String message,String shareId) { super(message);this.status=status;this.shareId=shareId; } }
    public interface Access { boolean allowed(File file);default String blockedShare(File file) { return null; } }
    public static final class ZipItem { final File file; final String name; final boolean directory; ZipItem(File f,String n,boolean d) { file=f;name=n;directory=d; } }
    public static final class ZipPlan { final List<ZipItem> items=new ArrayList<>(); long bytes; }
    private final ShareStore store;
    private final Object writeLock=new Object();
    public FileRepository(ShareStore store) { this.store=store; }
    public ShareStore.Share share(String id) throws Error { ShareStore.Share s=store.findShare(id); if(s==null) throw new Error(404,"共享已取消或不存在"); if(!s.file().exists()) throw new Error(404,"共享文件不存在"); return s; }
    static boolean inside(File root,File file) throws IOException { String r=root.getCanonicalPath(), f=file.getCanonicalPath(); return f.equals(r)||f.startsWith(r+File.separator); }
    public File resolve(ShareStore.Share s,String relative) throws IOException {
        if(relative==null) relative="";
        if(relative.startsWith("/")||relative.contains("\\")||relative.indexOf('\0')>=0) throw new Error(400,"非法文件路径");
        for(String part:relative.split("/",-1)) if(part.equals("..")||part.equals(".")) throw new Error(400,"非法文件路径");
        File root=s.file().getCanonicalFile();
        if(!root.isDirectory()&&!relative.isEmpty()) throw new Error(400,"文件共享没有子目录");
        File file=relative.isEmpty()?root:new File(root,relative).getCanonicalFile();
        if(!inside(root,file)) throw new Error(403,"路径超出共享范围"); return file;
    }
    private static void exists(File f) throws Error { if(!f.exists()) throw new Error(404,"文件不存在"); }
    static String relative(ShareStore.Share s,File f) throws IOException { String root=s.file().getCanonicalPath(), path=f.getCanonicalPath(); return path.equals(root)?"":path.substring(root.length()+1).replace(File.separatorChar,'/'); }
    static String extension(String name) { int n=name.lastIndexOf('.'); return n<0?"":name.substring(n+1).toLowerCase(Locale.ROOT); }
    public static String type(File f) { if(f.isDirectory()) return "folder"; String x=extension(f.getName()); if(Arrays.asList("jpg","jpeg","png","gif","webp","bmp","svg","heic","heif","avif").contains(x)) return "image"; if(Arrays.asList("mp4","m4v","mov","webm","mkv","avi","3gp","ts","mpeg","mpg").contains(x)) return "video"; if(Arrays.asList("mp3","m4a","aac","wav","ogg","opus","flac","wma","amr").contains(x)) return "audio"; if(Arrays.asList("zip","rar","7z","tar","gz","bz2","xz").contains(x)) return "archive"; if(Arrays.asList("pdf","doc","docx","xls","xlsx","ppt","pptx","txt","md","csv","rtf","epub","json","xml","html").contains(x)) return "document"; if(x.equals("exe")) return "exe"; return "other"; }
    public static String mime(File f) {
        switch(extension(f.getName())) {
            case "jpg":case "jpeg":return "image/jpeg";
            case "png":return "image/png";
            case "gif":return "image/gif";
            case "webp":return "image/webp";
            case "bmp":return "image/bmp";
            case "svg":return "image/svg+xml";
            case "avif":return "image/avif";
            case "heic":return "image/heic";
            case "heif":return "image/heif";
            case "mp4":case "m4v":return "video/mp4";
            case "webm":return "video/webm";
            case "mov":return "video/quicktime";
            case "3gp":return "video/3gpp";
            case "mkv":return "video/x-matroska";
            case "avi":return "video/x-msvideo";
            case "ts":return "video/mp2t";
            case "mpeg":case "mpg":return "video/mpeg";
            case "mp3":return "audio/mpeg";
            case "m4a":return "audio/mp4";
            case "aac":return "audio/aac";
            case "wav":return "audio/wav";
            case "ogg":case "opus":return "audio/ogg";
            case "flac":return "audio/flac";
            case "amr":return "audio/amr";
            case "wma":return "audio/x-ms-wma";
            case "pdf":return "application/pdf";
            default:return "application/octet-stream";
        }
    }
    private JSONObject item(ShareStore.Share s,File f,boolean locked) throws Exception { return new JSONObject().put("name",f.getName()).put("path",relative(s,f)).put("isDirectory",f.isDirectory()).put("size",f.isDirectory()?JSONObject.NULL:f.length()).put("sizeComplete",!f.isDirectory()).put("modified",f.lastModified()).put("type",type(f)).put("locked",locked); }
    public JSONObject list(ShareStore.Share s,String path,String search,String kind,String sort,String order,Access access) throws Exception {
        File dir=resolve(s,path); exists(dir); if(!access.allowed(dir)) throw new Error(403,"请输入该共享的访问密码",access.blockedShare(dir));
        List<JSONObject> items=new ArrayList<>(); boolean[] truncated={false};
        String q=search==null?"":search.trim().toLowerCase(Locale.ROOT);
        if(!dir.isDirectory()) { if((q.isEmpty()||dir.getName().toLowerCase(Locale.ROOT).contains(q))&&matches(dir,kind)) items.add(item(s,dir,false)); }
        else scan(s,dir,q,kind,access,items,truncated,new HashSet<String>(),0,!q.isEmpty()||filtered(kind));
        boolean desc="desc".equals(order); final String key=sort==null?"name":sort;
        if(key.equals("size")) { Map<String,Size> memo=new HashMap<>();int[] budget={50000};for(JSONObject entry:items) if(entry.optBoolean("isDirectory")&&!entry.optBoolean("locked")) { Size size=folderSize(s,resolve(s,entry.getString("path")),access,memo,new HashSet<String>(),budget,0);entry.put("size",size.bytes).put("sizeComplete",size.complete); } }
        items.sort((a,b)-> { boolean ad=a.optBoolean("isDirectory"),bd=b.optBoolean("isDirectory"); if(ad!=bd) return ad?-1:1; int c; if(key.equals("modified")) c=Long.compare(a.optLong("modified"),b.optLong("modified")); else if(key.equals("size")) c=Long.compare(a.optLong("size"),b.optLong("size")); else c=a.optString("name").compareToIgnoreCase(b.optString("name")); if(c==0) c=a.optString("path").compareTo(b.optString("path")); return desc?-c:c; });
        return new JSONObject().put("items",new JSONArray(items)).put("path",path==null?"":path).put("truncated",truncated[0]);
    }
    private static final class Size { final long bytes;final boolean complete;Size(long bytes,boolean complete) { this.bytes=bytes;this.complete=complete; } }
    private Size folderSize(ShareStore.Share s,File f,Access access,Map<String,Size> memo,Set<String> active,int[] budget,int depth) throws IOException {
        if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException("共享服务已停止");
        String path=f.getCanonicalPath();if(memo.containsKey(path)) return memo.get(path);
        if(depth>64||budget[0]--<=0||!inside(s.file(),f)||!access.allowed(f)||!active.add(path)) return new Size(0,false);
        long total=0;boolean complete=true;
        if(!f.isDirectory()) { total=f.length(); }
        else { File[] children=f.listFiles();if(children==null) complete=false;else for(File child:children) { if(child.getName().startsWith(".localshare-upload-")) continue;if(budget[0]<=0) { complete=false;break; }Size next=folderSize(s,child.getCanonicalFile(),access,memo,active,budget,depth+1);if(next.bytes>Long.MAX_VALUE-total) { total=Long.MAX_VALUE;complete=false; }else total+=next.bytes;complete&=next.complete; } }
        active.remove(path);Size result=new Size(total,complete);memo.put(path,result);return result;
    }
    private static boolean filtered(String kind) { return kind!=null&&!kind.isEmpty()&&!kind.equals("all"); }
    private static boolean matches(File f,String kind) { return !filtered(kind)||(!f.isDirectory()&&kind.equals(type(f))); }
    private void scan(ShareStore.Share s,File dir,String q,String kind,Access access,List<JSONObject> out,boolean[] truncated,Set<String> seen,int depth,boolean recursive) throws Exception {
        if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException("共享服务已停止");
        if(depth>64||out.size()>=10000) { truncated[0]=true;return; }
        String canonical=dir.getCanonicalPath(); if(!inside(s.file(),dir)||!seen.add(canonical)) return;
        File[] children=dir.listFiles(); if(children==null) return;
        for(File raw:children) { if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException("共享服务已停止");if(out.size()>=10000) { truncated[0]=true;break; } if(raw.getName().startsWith(".localshare-upload-")) continue; File f=raw.getCanonicalFile(); if(!inside(s.file(),f)) continue; boolean allowed=access.allowed(f); if((q.isEmpty()||raw.getName().toLowerCase(Locale.ROOT).contains(q))&&matches(f,kind)) { JSONObject entry=item(s,f,!allowed);if(!allowed) entry.put("lockedShareId",access.blockedShare(f));out.add(entry); } if(recursive&&f.isDirectory()&&allowed) scan(s,f,q,kind,access,out,truncated,seen,depth+1,true); }
    }
    public static void validName(String name) throws Error { if(name==null||name.trim().isEmpty()||name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>255||name.equals(".")||name.equals("..")||name.contains("/")||name.contains("\\")) throw new Error(400,"名称不能为空、过长，或包含路径分隔符"); for(int i=0;i<name.length();i++) if(name.charAt(i)<32) throw new Error(400,"名称包含非法字符"); }
    public JSONObject upload(ShareStore.Share s,String path,String name,boolean overwrite,InputStream input,long length) throws Exception {
        validName(name); if(length<0) throw new Error(411,"上传需要 Content-Length");
        File dir=resolve(s,path); exists(dir); if(!dir.isDirectory()) throw new Error(400,"请选择上传目录");
        File target=resolve(s,(path==null||path.isEmpty()?"":path+"/")+name); if(target.isDirectory()) throw new Error(409,"存在同名文件夹，无法覆盖");
        synchronized(writeLock) {
            if(target.exists()&&!overwrite) throw new Error(409,"同名文件已存在，是否覆盖？");
            if(length>dir.getUsableSpace()) throw new Error(507,"手机剩余空间不足");
            File temp=Files.createTempFile(dir.toPath(),".localshare-upload-",".tmp").toFile(); boolean moved=false;
            try { try(OutputStream out=new BufferedOutputStream(new FileOutputStream(temp),65536)) { copyExactly(input,out,length); }
                if(!inside(s.file(),target)||!inside(s.file(),temp)) throw new Error(403,"路径超出共享范围");
                if(target.exists()&&!overwrite) throw new Error(409,"同名文件已存在，是否覆盖？");
                try { if(overwrite) Files.move(temp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); else Files.move(temp.toPath(),target.toPath()); }
                catch(java.nio.file.AtomicMoveNotSupportedException e) { if(overwrite) Files.move(temp.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING); else Files.move(temp.toPath(),target.toPath()); }
                moved=true; return new JSONObject().put("ok",true).put("name",name).put("size",length);
            } finally { if(!moved) Files.deleteIfExists(temp.toPath()); }
        }
    }
    public JSONObject mkdir(ShareStore.Share s,String path,String name) throws Exception { synchronized(writeLock) { validName(name); File dir=resolve(s,path); exists(dir); if(!dir.isDirectory()) throw new Error(400,"请选择父文件夹"); File f=resolve(s,(path==null||path.isEmpty()?"":path+"/")+name); if(f.exists()) throw new Error(409,"同名文件或文件夹已存在"); Files.createDirectory(f.toPath()); return new JSONObject().put("ok",true); } }
    public JSONObject rename(ShareStore.Share s,String path,String name) throws Exception { synchronized(writeLock) { validName(name); File source=resolve(s,path); exists(source); File target=new File(source.getParentFile(),name).getCanonicalFile(); if(!source.equals(s.file())&&!inside(s.file(),target)) throw new Error(403,"路径超出共享范围"); if(source.equals(target)) return new JSONObject().put("ok",true); if(target.exists()) throw new Error(409,"同名文件或文件夹已存在"); Files.move(source.toPath(),target.toPath()); try { store.moved(source,target); } catch(Exception e) { Files.move(target.toPath(),source.toPath()); throw e; } return new JSONObject().put("ok",true); } }
    private static final class Move { final File from,to;Move(File from,File to) { this.from=from;this.to=to; } }
    /** Preview is side-effect free; execution never overwrites and reports each partial failure. */
    public JSONObject organize(ShareStore.Share s,String path,boolean preview) throws Exception { synchronized(writeLock) {
        File dir=resolve(s,path);exists(dir);if(!dir.isDirectory()) throw new Error(400,"按类型整理需要选择文件夹");
        File[] children=dir.listFiles();if(children==null) throw new Error(403,"无法读取目录");Arrays.sort(children,Comparator.comparing(File::getName,String.CASE_INSENSITIVE_ORDER));
        List<Move> planned=new ArrayList<>();JSONArray skipped=new JSONArray();Map<String,File> groups=new HashMap<>();Set<String> reserved=new HashSet<>();
        for(File raw:children) {
            if(raw.isDirectory()||raw.getName().startsWith(".localshare-upload-")) continue;
            if(Files.isSymbolicLink(raw.toPath())||!inside(s.file(),raw)) { skipped.put(new JSONObject().put("path",raw.getName()).put("error","符号链接不参与整理"));continue; }
            if(!raw.isFile()) continue;if(planned.size()>=10000) throw new Error(413,"文件过多，请分批整理");
            String category=category(type(raw));File group=groups.get(category);
            if(group==null) { File candidate=new File(dir,category);int suffix=2;while(Files.isSymbolicLink(candidate.toPath())||(candidate.exists()&&!candidate.isDirectory())||reserved.contains(candidate.getCanonicalPath())) candidate=new File(dir,category+" ("+(suffix++)+")");group=candidate.getCanonicalFile();if(!inside(s.file(),group)) { skipped.put(new JSONObject().put("path",relative(s,raw)).put("error","分类文件夹超出共享范围"));continue; }groups.put(category,group);reserved.add(group.getPath()); }
            File target=new File(group,raw.getName()).getCanonicalFile();int suffix=2;while(target.exists()||reserved.contains(target.getPath())) target=new File(group,suffixedName(raw.getName(),suffix++)).getCanonicalFile();
            if(!inside(s.file(),target)) { skipped.put(new JSONObject().put("path",relative(s,raw)).put("error","目标路径超出共享范围"));continue; }
            reserved.add(target.getPath());planned.add(new Move(raw.getCanonicalFile(),target));
        }
        JSONArray moves=new JSONArray(),failures=new JSONArray();int count=0;
        for(Move move:planned) { JSONObject item=new JSONObject().put("from",relative(s,move.from)).put("to",relative(s,move.to));if(preview) { moves.put(item);count++;continue; }
            boolean moved=false;
            try { if(!inside(s.file(),move.from)||!inside(s.file(),move.to)) throw new Error(403,"路径超出共享范围");if(!move.to.getParentFile().exists()) Files.createDirectory(move.to.getParentFile().toPath());if(!move.to.getParentFile().isDirectory()) throw new Error(409,"分类文件夹名称已被占用");if(move.to.exists()) throw new Error(409,"目标名称已被占用，请再次整理");Files.move(move.from.toPath(),move.to.toPath());moved=true;try { store.moved(move.from,move.to); }catch(Exception e) { Files.move(move.to.toPath(),move.from.toPath());moved=false;throw e; }moves.put(item);count++; }
            catch(Exception e) { item.put("error",e.getMessage()==null?"移动失败":e.getMessage()).put("moved",moved);failures.put(item); }
        }
        return new JSONObject().put("ok",failures.length()==0).put("preview",preview).put("count",count).put("moves",moves).put("failures",failures).put("skipped",skipped);
    } }
    private static String category(String type) { switch(type) { case "image":return "照片";case "video":return "视频";case "audio":return "音频";case "document":return "文档";case "archive":return "压缩包";case "exe":return "EXE";default:return "其他"; } }
    private static String suffixedName(String name,int number) { int dot=name.lastIndexOf('.');if(dot<=0) dot=name.length();String ext=name.substring(dot),base=name.substring(0,dot),suffix=" ("+number+")";while((base+suffix+ext).getBytes(java.nio.charset.StandardCharsets.UTF_8).length>255) { if(!base.isEmpty()) base=base.substring(0,base.offsetByCodePoints(base.length(),-1));else if(!ext.isEmpty()) ext=ext.substring(0,ext.offsetByCodePoints(ext.length(),-1));else break; }return base+suffix+ext; }
    public JSONObject delete(ShareStore.Share s,JSONArray paths) throws Exception { synchronized(writeLock) { List<File> selected=selection(s,paths); for(File f:selected) { deleteTree(s.file(),f,0); store.deleted(f); } return new JSONObject().put("ok",true).put("count",selected.size()); } }
    private void deleteTree(File root,File f,int depth) throws IOException { if(depth>128) throw new Error(400,"目录层级过深"); if(Files.isSymbolicLink(f.toPath())) { Files.delete(f.toPath());return; } if(!inside(root,f)) throw new Error(403,"路径超出共享范围"); if(f.isDirectory()) { File[] children=f.listFiles(); if(children==null) throw new Error(403,"无法读取目录"); for(File child:children) deleteTree(root,child,depth+1); } Files.delete(f.toPath()); }
    private List<File> selection(ShareStore.Share s,JSONArray paths) throws Exception { if(paths==null||paths.length()==0||paths.length()>10000) throw new Error(400,"请选择 1 至 10000 个文件或文件夹"); List<File> files=new ArrayList<>(); for(int i=0;i<paths.length();i++) { File f=resolve(s,paths.getString(i)); exists(f); boolean redundant=false; for(File old:files) if(inside(old,f)) { redundant=true;break; } if(!redundant) { Iterator<File> it=files.iterator(); while(it.hasNext()) if(inside(f,it.next())) it.remove(); files.add(f); } } return files; }
    public ZipPlan zipPlan(ShareStore.Share s,JSONArray paths,Access access) throws Exception { ZipPlan plan=new ZipPlan(); Set<String> seen=new HashSet<>(); for(File f:selection(s,paths)) { String path=relative(s,f); if(path.isEmpty()) path=f.getName(); addZip(s,f,path,access,plan,seen,0); } Set<String> names=new HashSet<>(); for(ZipItem item:plan.items) if(!names.add(safeZipName(item.name))) throw new Error(409,"打包文件名冲突，请分批下载"); return plan; }
    private void addZip(ShareStore.Share s,File f,String name,Access access,ZipPlan plan,Set<String> seen,int depth) throws Exception { if(depth>64||plan.items.size()>=50000) throw new Error(413,"文件数量或目录层级过多，请分批下载"); if(!inside(s.file(),f)) throw new Error(403,"路径超出共享范围"); if(!access.allowed(f)) throw new Error(403,"所选内容包含尚未解锁的共享，请先输入访问密码",access.blockedShare(f)); if(!seen.add(f.getCanonicalPath())) return; if(f.getName().startsWith(".localshare-upload-")) return; boolean dir=f.isDirectory(); plan.items.add(new ZipItem(f,name.replace(File.separatorChar,'/')+(dir?"/":""),dir)); if(dir) { File[] children=f.listFiles(); if(children==null) throw new Error(403,"无法读取目录"); for(File child:children) addZip(s,child,name+"/"+child.getName(),access,plan,seen,depth+1); } else { long size=f.length(); long limit=store.maxDownloadBytes(); if(size>limit-plan.bytes) throw new Error(413,"下载内容超过设置的大小限制"); plan.bytes+=size; } }
    public void writeZip(ShareStore.Share s,ZipPlan plan,OutputStream output,Access access) throws IOException {
        long total=0,limit=store.maxDownloadBytes(); byte[] buffer=new byte[65536];
        ZipOutputStream zip=new ZipOutputStream(output); zip.setLevel(0);
        Set<String> usedNames=new HashSet<>();
        for(ZipItem item:plan.items) { if(!inside(s.file(),item.file)||!access.allowed(item.file)) throw new Error(403,"共享权限已改变，请重新下载"); String name=safeZipName(item.name); if(!usedNames.add(name)) throw new Error(409,"打包文件名冲突，请分批下载"); ZipEntry entry=new ZipEntry(name); entry.setTime(item.file.lastModified()); zip.putNextEntry(entry); if(!item.directory) try(InputStream in=new BufferedInputStream(new FileInputStream(item.file),65536)) { int n; while((n=in.read(buffer))!=-1) { if(n>limit-total) throw new Error(413,"下载内容超过设置的大小限制"); zip.write(buffer,0,n); total+=n; } } zip.closeEntry(); } zip.finish(); zip.flush();
    }
    private static String safeZipName(String name) throws Error { String[] parts=name.split("/",-1);StringBuilder safe=new StringBuilder(); for(int i=0;i<parts.length;i++) { String p=parts[i];if(p.isEmpty()&&i==parts.length-1) break;if(p.isEmpty()||p.equals(".")||p.equals("..")) throw new Error(400,"无效打包文件路径");if(i>0) safe.append('/');safe.append(p.replace('\\','_').replace(':','_')); } if(name.endsWith("/")) safe.append('/');return safe.toString(); }
    static void copyExactly(InputStream in,OutputStream out,long bytes) throws IOException { byte[] buffer=new byte[65536]; long left=bytes; while(left>0) { int n=in.read(buffer,0,(int)Math.min(buffer.length,left)); if(n<0) throw new EOFException("传输未完成"); out.write(buffer,0,n);left-=n; } }
}
