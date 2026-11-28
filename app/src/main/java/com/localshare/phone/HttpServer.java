package com.localshare.phone;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;

/** Small HTTP/1.1 server: one bounded request per connection, streaming file bodies. */
public final class HttpServer {
    private final Context context;
    private final ShareStore store;
    private final FileRepository files;
    private final ThumbnailProvider thumbnails=new ThumbnailProvider();
    private final Runnable stopCallback;
    private volatile ServerSocket listener;
    private volatile boolean running;
    private ExecutorService workers;
    private final Set<Socket> clients=ConcurrentHashMap.newKeySet();
    private final Map<String,Session> sessions=new ConcurrentHashMap<>();
    private final Map<String,Attempt> attempts=new ConcurrentHashMap<>();
    private final SecureRandom random=new SecureRandom();
    private static final long SESSION_MS=12*60*60*1000L;
    private static final class Session { final String scope,revision; final long expires; Session(String s,String r) { scope=s;revision=r;expires=System.currentTimeMillis()+SESSION_MS; } }
    private static final class Attempt { int failures; long until; }
    public HttpServer(Context context,ShareStore store,Runnable stopCallback) { this.context=context.getApplicationContext();this.store=store;this.files=new FileRepository(store);this.stopCallback=stopCallback; }
    public synchronized void start(int port) throws IOException {
        if(running) return;
        ServerSocket socket=new ServerSocket(); try { socket.setReuseAddress(true); socket.bind(new InetSocketAddress(port),32); } catch(IOException e) { try { socket.close(); } catch(IOException ignored) {} throw e; } listener=socket;
        ThreadPoolExecutor pool=new ThreadPoolExecutor(12,12,30,TimeUnit.SECONDS,new ArrayBlockingQueue<Runnable>(24),new ThreadPoolExecutor.AbortPolicy());pool.allowCoreThreadTimeOut(true);final ExecutorService executor=pool; workers=executor;
        running=true;
        Thread thread=new Thread(()-> { while(running&&listener==socket) { Socket client=null; try { client=socket.accept();client.setSoTimeout(60000);clients.add(client);final Socket accepted=client;executor.execute(()->handle(accepted)); } catch(IOException|RejectedExecutionException e) { if(client!=null) { clients.remove(client);try { client.close(); } catch(IOException ignored) {} } } } },"localshare-http"); thread.setDaemon(true);thread.start();
    }
    public synchronized void stop() { running=false; ServerSocket socket=listener;listener=null; if(socket!=null) try { socket.close(); } catch(IOException ignored) {} for(Socket client:clients) try { client.close(); } catch(IOException ignored) {} clients.clear(); if(workers!=null) { workers.shutdownNow();workers=null; } sessions.clear();attempts.clear();thumbnails.clear(); }
    public boolean isRunning() { return running; }
    private static final class Request {
        String method,path,host; long length=-1;
        final Map<String,String> headers=new HashMap<>(),query=new HashMap<>(),cookies=new HashMap<>();
        final InputStream input;final Socket socket;
        Request(Socket socket) throws IOException { this.socket=socket;input=new BufferedInputStream(socket.getInputStream(),65536); parse(); }
        private void parse() throws IOException {
            String line=readLine(input,8192); String[] first=line.split(" "); if(first.length!=3||!first[2].equals("HTTP/1.1")) throw new FileRepository.Error(400,"无效 HTTP 请求"); method=first[0]; if(!method.equals("GET")&&!method.equals("POST")&&!method.equals("HEAD")) throw new FileRepository.Error(405,"不支持该请求方法");
            if(!first[1].startsWith("/")||first[1].startsWith("//")) throw new FileRepository.Error(400,"无效请求地址"); int q=first[1].indexOf('?'); path=decode(q<0?first[1]:first[1].substring(0,q)); if(q>=0) parseFields(first[1].substring(q+1),query);
            int bytes=line.length()+2,count=0;
            while(!(line=readLine(input,8192)).isEmpty()) { bytes+=line.length()+2; if(bytes>32768||++count>80) throw new FileRepository.Error(431,"请求头过大"); int colon=line.indexOf(':'); if(colon<=0||Character.isWhitespace(line.charAt(0))) throw new FileRepository.Error(400,"无效请求头"); String key=line.substring(0,colon).toLowerCase(Locale.ROOT),value=line.substring(colon+1).trim(); if(!key.matches("[a-z0-9!#$%&'*+.^_`|~-]+")||value.indexOf('\0')>=0) throw new FileRepository.Error(400,"无效请求头"); if(headers.containsKey(key)&&!key.equals("cookie")) throw new FileRepository.Error(400,"重复请求头"); headers.put(key,headers.containsKey(key)?headers.get(key)+"; "+value:value); }
            if(headers.containsKey("transfer-encoding")) throw new FileRepository.Error(400,"上传请使用 Content-Length"); host=headers.get("host"); if(host==null) throw new FileRepository.Error(400,"缺少 Host");
            if(headers.containsKey("content-length")) try { String value=headers.get("content-length"); if(!value.matches("[0-9]{1,16}")) throw new NumberFormatException(); length=Long.parseLong(value); } catch(NumberFormatException e) { throw new FileRepository.Error(400,"无效 Content-Length"); }
            if(method.equals("POST")&&length<0) throw new FileRepository.Error(411,"请求需要 Content-Length");
            String cookie=headers.get("cookie"); if(cookie!=null) for(String part:cookie.split(";")) { int equal=part.indexOf('='); if(equal>0) cookies.put(part.substring(0,equal).trim(),part.substring(equal+1).trim()); }
        }
        JSONObject body() throws Exception { if(length>65536) throw new FileRepository.Error(413,"请求内容过大"); String ct=headers.getOrDefault("content-type","").toLowerCase(Locale.ROOT); if(!ct.startsWith("application/json")) throw new FileRepository.Error(415,"请使用 JSON 请求"); ByteArrayOutputStream out=new ByteArrayOutputStream();FileRepository.copyExactly(input,out,length); try { return new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8)); } catch(Exception e) { throw new FileRepository.Error(400,"无效 JSON 请求"); } }
    }
    private static String readLine(InputStream in,int max) throws IOException { ByteArrayOutputStream out=new ByteArrayOutputStream(); int c;while((c=in.read())!=-1) { if(c=='\n') { byte[] b=out.toByteArray(); if(b.length==0||b[b.length-1]!='\r') throw new FileRepository.Error(400,"无效请求换行"); return new String(b,0,b.length-1,StandardCharsets.US_ASCII); } if(out.size()>=max) throw new FileRepository.Error(431,"请求行过长");out.write(c); } throw new EOFException(); }
    private static String decode(String s) throws IOException { try { return URLDecoder.decode(s,"UTF-8"); } catch(IllegalArgumentException e) { throw new FileRepository.Error(400,"无效 URL 编码"); } }
    private static void parseFields(String value,Map<String,String> out) throws IOException { for(String p:value.split("&")) { int n=p.indexOf('='); String key=decode(n<0?p:p.substring(0,n)),v=decode(n<0?"":p.substring(n+1)); if(out.containsKey(key)) throw new FileRepository.Error(400,"重复请求参数");out.put(key,v); } }
    private static final class Response {
        final OutputStream output;final boolean head;boolean committed;
        Response(Socket socket,boolean head) throws IOException { output=new BufferedOutputStream(socket.getOutputStream(),65536);this.head=head; }
        void headers(int status,String mime,long length,Map<String,String> extra) throws IOException { committed=true;String reason=status==200?"OK":status==206?"Partial Content":status==400?"Bad Request":status==401?"Unauthorized":status==403?"Forbidden":status==404?"Not Found":status==409?"Conflict":status==413?"Payload Too Large":status==416?"Range Not Satisfiable":status==429?"Too Many Requests":"Error";StringBuilder h=new StringBuilder("HTTP/1.1 "+status+" "+reason+"\r\nConnection: close\r\nContent-Type: "+mime+"\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nCache-Control: no-store\r\n"); if(length>=0) h.append("Content-Length: ").append(length).append("\r\n"); if(extra!=null) for(Map.Entry<String,String> e:extra.entrySet()) h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n"); h.append("\r\n");output.write(h.toString().getBytes(StandardCharsets.US_ASCII)); }
        void json(int status,JSONObject o,Map<String,String> extra) throws IOException { byte[] data=o.toString().getBytes(StandardCharsets.UTF_8);headers(status,"application/json; charset=utf-8",data.length,extra);if(!head) output.write(data);output.flush(); }
    }
    private void handle(Socket client) {
        Response response=null;boolean requestedStop=false;
        try { Request request=new Request(client);response=new Response(client,request.method.equals("HEAD"));checkHost(request); requestedStop=route(request,response); }
        catch(Exception error) { try { if(response==null) response=new Response(client,false); if(!response.committed) { int status=error instanceof FileRepository.Error?((FileRepository.Error)error).status:error instanceof org.json.JSONException||error instanceof IllegalArgumentException?400:500; String message=status==500?"操作失败，请检查文件权限和剩余空间":error.getMessage();JSONObject data=new JSONObject().put("error",message==null?"请求失败":message);if(error instanceof FileRepository.Error&&((FileRepository.Error)error).shareId!=null) data.put("shareId",((FileRepository.Error)error).shareId);response.json(status,data,null); } } catch(Exception ignored) {} }
        finally { if(response!=null) try { response.output.flush(); } catch(IOException ignored) {} clients.remove(client);try { client.close(); } catch(IOException ignored) {} if(requestedStop&&stopCallback!=null) stopCallback.run(); }
    }
    private void checkHost(Request r) throws Exception {
        String host=r.host,ip;int port=r.socket.getLocalPort();
        if(host.startsWith("[")) { int end=host.indexOf(']');if(end<0||!host.substring(end+1).equals(":"+port)) throw new FileRepository.Error(403,"请使用手机显示的 IP 地址访问"); ip=host.substring(1,end).replace("%25","%"); String literal=ip.split("%",2)[0]; if(!literal.contains(":")||!literal.matches("[0-9a-fA-F:.]+")||(ip.contains("%")&&!ip.substring(ip.indexOf('%')+1).matches("[a-zA-Z0-9_-]+"))) throw new FileRepository.Error(403,"无效主机地址"); }
        else { int colon=host.lastIndexOf(':');if(colon<0) { if(port!=80) throw new FileRepository.Error(403,"访问端口不匹配");ip=host; } else { if(!host.substring(colon+1).equals(String.valueOf(port))) throw new FileRepository.Error(403,"访问端口不匹配");ip=host.substring(0,colon); } if(ip.equalsIgnoreCase("localhost")) { if(!r.socket.getInetAddress().isLoopbackAddress()||!r.socket.getLocalAddress().isLoopbackAddress()) throw new FileRepository.Error(403,"请使用 IP 地址访问"); } else if(!ip.matches("[0-9.]+")) throw new FileRepository.Error(403,"请使用 IP 地址访问"); }
        if(!ip.equalsIgnoreCase("localhost")&&!InetAddress.getByName(ip).equals(r.socket.getLocalAddress())) throw new FileRepository.Error(403,"访问主机不匹配");
        String origin=r.headers.get("origin"); if(origin!=null&&!origin.equals("http://"+r.host)) throw new FileRepository.Error(403,"跨站请求已拒绝");
        String referer=r.headers.get("referer"); if(origin==null&&referer!=null&&!referer.startsWith("http://"+r.host+"/")) throw new FileRepository.Error(403,"跨站请求已拒绝");
        String fetch=r.headers.get("sec-fetch-site"); if("cross-site".equals(fetch)) throw new FileRepository.Error(403,"跨站请求已拒绝");
    }
    private boolean isAdmin(Request r) { return validSession(r.cookies.get("LS_ADMIN"),"admin",store.adminRevision()); }
    private boolean validSession(String token,String scope,String revision) { if(token==null) return false;Session s=sessions.get(token);if(s==null) return false;if(s.expires<System.currentTimeMillis()||!s.scope.equals(scope)||!s.revision.equals(revision)) { sessions.remove(token);return false; }return true; }
    private void admin(Request r) throws FileRepository.Error { if(!isAdmin(r)) throw new FileRepository.Error(401,"请先使用管理密码登录"); }
    private boolean unlocked(Request r,ShareStore.Share share) { return isAdmin(r)||!share.passwordSet()||validSession(r.cookies.get("LS_SHARE_"+share.id),share.id,share.revision); }
    private String blockedShare(Request r,File f) throws IOException { if(isAdmin(r)) return null;for(ShareStore.Share s:store.allShares()) if(s.passwordSet()&&FileRepository.inside(s.file(),f)&&!unlocked(r,s)) return s.id;return null; }
    private FileRepository.Access access(Request r) { return new FileRepository.Access() { public boolean allowed(File f) { try { return HttpServer.this.blockedShare(r,f)==null; } catch(IOException e) { return false; } }public String blockedShare(File f) { try { return HttpServer.this.blockedShare(r,f); } catch(IOException e) { return null; } } }; }
    private ShareStore.Share readable(Request r,String id) throws Exception { ShareStore.Share s=files.share(id);if(!unlocked(r,s)) throw new FileRepository.Error(403,"请输入共享访问密码",s.id);return s; }
    private String session(String scope,String revision) { if(sessions.size()>2048) { long now=System.currentTimeMillis();sessions.entrySet().removeIf(e->e.getValue().expires<now);if(sessions.size()>2048) sessions.clear(); } byte[] b=new byte[32];random.nextBytes(b);String token=Base64.getUrlEncoder().withoutPadding().encodeToString(b);sessions.put(token,new Session(scope,revision));return token; }
    private void loginThrottle(Request r,String scope,Boolean success) throws FileRepository.Error { String key=r.socket.getInetAddress().getHostAddress()+":"+scope;long now=System.currentTimeMillis();Attempt a=attempts.computeIfAbsent(key,k->new Attempt());synchronized(a) { if(success==null) { if(a.until>now) throw new FileRepository.Error(429,"密码尝试过多，请一分钟后重试");if(a.until!=0&&a.until<=now) { a.failures=0;a.until=0; } } else if(success) attempts.remove(key);else { a.failures++;if(a.failures>=10) a.until=now+60000; } } if(attempts.size()>1024) attempts.entrySet().removeIf(e->e.getValue().until<now); }
    private static Map<String,String> cookie(String name,String value) { return Collections.singletonMap("Set-Cookie",name+"="+value+"; Path=/; HttpOnly; SameSite=Strict; Max-Age=43200"); }
    private static JSONObject ok() throws Exception { return new JSONObject().put("ok",true); }
    private boolean route(Request r,Response out) throws Exception {
        String p=r.path;
        if(r.method.equals("GET")||r.method.equals("HEAD")) {
            if(p.equals("/api/public")) { JSONObject data=store.snapshotSettings();data.remove("port");JSONArray publicShares=new JSONArray();for(ShareStore.Share s:store.allShares()) publicShares.put(new JSONObject().put("id",s.id).put("name",s.name()).put("isDirectory",s.file().isDirectory()).put("locked",!unlocked(r,s)).put("type",FileRepository.type(s.file())));data.put("shares",publicShares);out.json(200,data,null);return false; }
            if(p.equals("/api/admin/settings")) { admin(r);out.json(200,store.snapshotSettings(),null);return false; }
            if(p.equals("/api/list")) { ShareStore.Share s=readable(r,r.query.get("share"));out.json(200,files.list(s,r.query.getOrDefault("path",""),r.query.get("search"),r.query.get("type"),r.query.get("sort"),r.query.get("order"),access(r)),null);return false; }
            if(p.equals("/api/file")) { sendFile(r,out);return false; }
            if(p.equals("/api/thumbnail")) { sendThumbnail(r,out);return false; }
            if(p.startsWith("/api/")) throw new FileRepository.Error(404,"接口不存在");
            asset(p,out);return false;
        }
        if(p.equals("/api/admin/login")) { JSONObject body=r.body();loginThrottle(r,"admin",null);boolean valid=store.checkAdminPassword(body.optString("password"));loginThrottle(r,"admin",valid);if(!valid) throw new FileRepository.Error(401,"管理密码错误");out.json(200,ok(),cookie("LS_ADMIN",session("admin",store.adminRevision())));return false; }
        if(p.equals("/api/unlock")) { JSONObject body=r.body();ShareStore.Share s=files.share(body.optString("shareId"));loginThrottle(r,s.id,null);boolean valid=store.checkSharePassword(s,body.optString("password"));loginThrottle(r,s.id,valid);if(!valid) throw new FileRepository.Error(403,"访问密码错误");out.json(200,ok(),cookie("LS_SHARE_"+s.id,session(s.id,s.revision)));return false; }
        if(p.equals("/api/zip")) { JSONObject body=zipBody(r);ShareStore.Share s=readable(r,body.optString("shareId"));FileRepository.Access access=access(r);FileRepository.ZipPlan plan=files.zipPlan(s,body.optJSONArray("paths"),access);out.headers(200,"application/zip",-1,Collections.singletonMap("Content-Disposition",disposition("attachment",s.name()+"-打包.zip")));files.writeZip(s,plan,out.output,access);out.output.flush();return false; }
        admin(r);
        if(p.equals("/api/upload")) { ShareStore.Share s=files.share(r.query.get("share"));out.json(200,files.upload(s,r.query.getOrDefault("path",""),r.query.get("name"),"1".equals(r.query.get("overwrite")),r.input,r.length),null);return false; }
        JSONObject body=r.body();
        switch(p) {
            case "/api/admin/settings": if(body.has("port")) throw new FileRepository.Error(400,"请在手机 App 修改端口并重启共享服务");store.updateSettings(body);out.json(200,store.snapshotSettings(),null);break;
            case "/api/admin/share": out.json(200,new JSONObject().put("ok",true).put("id",store.addShare(body.getString("path"),body.optString("password"))),null);break;
            case "/api/admin/unshare": store.removeShare(body.getString("id"));out.json(200,ok(),null);break;
            case "/api/admin/share-password": store.setSharePassword(body.getString("id"),body.optString("password"));out.json(200,ok(),null);break;
            case "/api/admin/stop": out.json(200,ok(),null);return true;
            case "/api/delete": out.json(200,files.delete(files.share(body.optString("shareId")),body.optJSONArray("paths")),null);break;
            case "/api/rename": out.json(200,files.rename(files.share(body.optString("shareId")),body.optString("path"),body.getString("name")),null);break;
            case "/api/mkdir": out.json(200,files.mkdir(files.share(body.optString("shareId")),body.optString("path"),body.getString("name")),null);break;
            case "/api/organize": out.json(200,files.organize(files.share(body.optString("shareId")),body.optString("path"),body.optBoolean("preview",true)),null);break;
            default: throw new FileRepository.Error(404,"接口不存在");
        }
        return false;
    }
    private JSONObject zipBody(Request r) throws Exception { String ct=r.headers.getOrDefault("content-type","");if(ct.startsWith("application/json")) return r.body();if(!ct.startsWith("application/x-www-form-urlencoded")) throw new FileRepository.Error(415,"无效下载请求格式");if(r.length>65536) throw new FileRepository.Error(413,"选择文件过多");ByteArrayOutputStream out=new ByteArrayOutputStream();FileRepository.copyExactly(r.input,out,r.length);Map<String,String> form=new HashMap<>();parseFields(new String(out.toByteArray(),StandardCharsets.UTF_8),form);return new JSONObject().put("shareId",form.get("shareId")).put("paths",new JSONArray(form.getOrDefault("paths","[]"))); }
    private void asset(String path,Response out) throws Exception { String name=path.equals("/")?"index.html":path.substring(1); if(!Arrays.asList("index.html","app.js","style.css","donation.png","favicon.svg").contains(name)) throw new FileRepository.Error(404,"页面不存在");byte[] data;try(InputStream in=context.getAssets().open("web/"+name);ByteArrayOutputStream b=new ByteArrayOutputStream()) { byte[] buffer=new byte[16384];int n;while((n=in.read(buffer))!=-1) { if(b.size()+n>4*1024*1024) throw new IOException();b.write(buffer,0,n); }data=b.toByteArray(); }catch(FileNotFoundException e) { throw new FileRepository.Error(404,"页面不存在"); }String mime=name.endsWith("html")?"text/html; charset=utf-8":name.endsWith("js")?"application/javascript; charset=utf-8":name.endsWith("css")?"text/css; charset=utf-8":name.endsWith("svg")?"image/svg+xml":"image/png";Map<String,String> headers=new HashMap<>();headers.put("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' blob: data:; media-src 'self' blob:; connect-src 'self'; frame-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'");out.headers(200,mime,data.length,headers);if(!out.head) out.output.write(data);out.output.flush(); }
    private void sendFile(Request r,Response out) throws Exception {
        ShareStore.Share s=readable(r,r.query.get("share"));File f=files.resolve(s,r.query.getOrDefault("path",""));if(!f.isFile()) throw new FileRepository.Error(404,"文件不存在");String blocked=blockedShare(r,f);if(blocked!=null) throw new FileRepository.Error(403,"请输入该共享的访问密码",blocked);boolean download="1".equals(r.query.get("download"));long size=f.length();if(download&&size>store.maxDownloadBytes()) throw new FileRepository.Error(413,"文件超过设置的下载大小限制");
        long from=0,to=size-1;int status=200;Map<String,String> headers=new HashMap<>();headers.put("Accept-Ranges","bytes");headers.put("Content-Disposition",disposition(download?"attachment":"inline",f.getName()));headers.put("Content-Security-Policy","sandbox; default-src 'none'");headers.put("X-Frame-Options","DENY");
        String range=r.headers.get("range");if(range!=null) { try { if(!range.startsWith("bytes=")||range.indexOf(',')>=0||size==0) throw new IllegalArgumentException();String part=range.substring(6);int dash=part.indexOf('-');if(dash<0) throw new IllegalArgumentException();String first=part.substring(0,dash),last=part.substring(dash+1);if(first.isEmpty()) { long suffix=Long.parseLong(last);if(suffix<=0) throw new IllegalArgumentException();from=Math.max(0,size-suffix); }else { from=Long.parseLong(first);if(!last.isEmpty()) to=Math.min(size-1,Long.parseLong(last)); }if(from<0||from>=size||to<from) throw new IllegalArgumentException();status=206;headers.put("Content-Range","bytes "+from+"-"+to+"/"+size); }catch(Exception e) { out.headers(416,"application/octet-stream",0,Collections.singletonMap("Content-Range","bytes */"+size));out.output.flush();return; } }
        long count=size==0?0:to-from+1;out.headers(status,download?"application/octet-stream":FileRepository.mime(f),count,headers);
        if(!out.head&&count>0) try(RandomAccessFile input=new RandomAccessFile(f,"r")) { input.seek(from);byte[] buffer=new byte[65536];long left=count;while(left>0) { int n=input.read(buffer,0,(int)Math.min(left,buffer.length));if(n<0) throw new EOFException();out.output.write(buffer,0,n);left-=n; } }out.output.flush();
    }
    private void sendThumbnail(Request r,Response out) throws Exception {
        String id=r.query.get("share"),path=r.query.getOrDefault("path","");ShareStore.Share share=readable(r,id);File file=files.resolve(share,path);
        if(!file.isFile()) throw new FileRepository.Error(404,"文件不存在");String blocked=blockedShare(r,file);if(blocked!=null) throw new FileRepository.Error(403,"请输入该共享的访问密码",blocked);
        int size=160;if(r.query.containsKey("size")) { long requested=Long.parseLong(r.query.get("size"));size=(int)Math.max(160,Math.min(320,requested)); }
        byte[] bytes=thumbnails.get(file,size);
        // Cache hits and slow decodes must still respect password/path changes during generation.
        ShareStore.Share freshShare=readable(r,id);File fresh=files.resolve(freshShare,path);blocked=blockedShare(r,fresh);if(blocked!=null) throw new FileRepository.Error(403,"请输入该共享的访问密码",blocked);
        if(!fresh.equals(file)||!fresh.isFile()) throw new FileRepository.Error(409,"文件已改变，请刷新列表");
        out.headers(200,"image/jpeg",bytes.length,Collections.singletonMap("Content-Security-Policy","sandbox; default-src 'none'"));if(!out.head) out.output.write(bytes);out.output.flush();
    }
    private static String disposition(String mode,String name) throws Exception { String clean=name.replaceAll("[^A-Za-z0-9._-]","_");if(clean.isEmpty()) clean="download";String encoded=URLEncoder.encode(name,"UTF-8").replace("+","%20");return mode+"; filename=\""+clean+"\"; filename*=UTF-8''"+encoded; }
}
