package com.localshare.phone;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Persistent configuration; every mutation is synchronized and committed before returning. */
public final class ShareStore {
    private final SharedPreferences prefs;
    private final SecureRandom random = new SecureRandom();
    private JSONArray shares;
    public static final class Share {
        public final String id, path, salt, hash, revision;
        Share(JSONObject o) { id=o.optString("id"); path=o.optString("path"); salt=o.optString("salt"); hash=o.optString("hash"); revision=o.optString("revision",id); }
        public boolean passwordSet() { return !hash.isEmpty(); }
        public File file() { return new File(path); }
        public String name() { String n=file().getName(); return n.isEmpty()?path:n; }
    }
    public ShareStore(Context context) {
        prefs=context.getApplicationContext().getSharedPreferences("localshare",Context.MODE_PRIVATE);
        try { shares=new JSONArray(prefs.getString("shares","[]")); } catch (JSONException e) { shares=new JSONArray(); }
        if (!prefs.contains("adminPassword")) prefs.edit().putString("adminPassword",randomToken().substring(0,12)).putString("adminRevision",UUID.randomUUID().toString()).commit();
    }
    private String randomToken() { byte[] b=new byte[24]; random.nextBytes(b); return Base64.getUrlEncoder().withoutPadding().encodeToString(b); }
    public synchronized String getAdminPassword() { return prefs.getString("adminPassword",""); }
    synchronized String adminRevision() { return prefs.getString("adminRevision",""); }
    public synchronized int getPort() { return prefs.getInt("port",8080); }
    public synchronized void setPort(int value) { if(value<1024 || value>65535) throw new IllegalArgumentException("端口须在 1024 至 65535 之间"); prefs.edit().putInt("port",value).commit(); }
    public synchronized long maxDownloadBytes() { return (long)(prefs.getFloat("maxDownloadGb",5f)*1024d*1024d*1024d); }
    public synchronized JSONObject snapshotSettings() {
        JSONObject o=new JSONObject();
        try { o.put("deviceName",prefs.getString("deviceName","我的手机")); o.put("title",prefs.getString("title","手机文件共享")); o.put("subtitle",prefs.getString("subtitle","局域网内，轻松访问和管理文件")); o.put("maxDownloadGb",(double)prefs.getFloat("maxDownloadGb",5f)); o.put("maxDownloadBytes",maxDownloadBytes()); o.put("port",getPort()); o.put("shares",getShares()); } catch(JSONException ignored) {}
        return o;
    }
    public synchronized void updateSettings(JSONObject o) throws Exception {
        SharedPreferences.Editor e=prefs.edit();
        for(String key:new String[]{"deviceName","title","subtitle"}) if(o.has(key)) { String s=o.getString(key).trim(); int max=key.equals("subtitle")?300:100; if(s.length()>max || (!key.equals("subtitle") && s.isEmpty())) throw new IllegalArgumentException("名称或标题不能为空，且不能过长"); e.putString(key,s); }
        if(o.has("maxDownloadGb")) { double n=o.getDouble("maxDownloadGb"); if(Double.isNaN(n)||Double.isInfinite(n)||n<0.001||n>1024) throw new IllegalArgumentException("下载限制须为 0.001 至 1024 GB"); e.putFloat("maxDownloadGb",(float)n); }
        if(o.has("port")) { int n=o.getInt("port"); if(n<1024||n>65535) throw new IllegalArgumentException("端口须在 1024 至 65535 之间"); e.putInt("port",n); }
        if(o.has("adminPassword")) { String p=o.getString("adminPassword"); if(p.length()<8||p.length()>128) throw new IllegalArgumentException("管理密码须为 8 至 128 个字符"); e.putString("adminPassword",p).putString("adminRevision",UUID.randomUUID().toString()); }
        if(!e.commit()) throw new IOException("无法保存设置");
    }
    public synchronized JSONArray getShares() {
        JSONArray out=new JSONArray();
        try { for(Share s:allShares()) out.put(new JSONObject().put("id",s.id).put("name",s.name()).put("path",s.path).put("isDirectory",s.file().isDirectory()).put("passwordSet",s.passwordSet())); } catch(JSONException ignored) {}
        return out;
    }
    synchronized List<Share> allShares() { List<Share> out=new ArrayList<>(); for(int i=0;i<shares.length();i++) { JSONObject o=shares.optJSONObject(i); if(o!=null) out.add(new Share(o)); } return out; }
    synchronized Share findShare(String id) { for(Share s:allShares()) if(s.id.equals(id)) return s; return null; }
    public synchronized String addShare(String path,String password) throws Exception {
        File file=new File(path).getCanonicalFile();
        if(!file.exists()||!file.canRead()) throw new IOException("文件或文件夹不存在，或没有访问权限");
        if(file.getParentFile()==null) throw new IllegalArgumentException("请选择具体文件或文件夹");
        for(Share s:allShares()) if(s.path.equals(file.getPath())) throw new IllegalArgumentException("该文件或文件夹已经共享");
        JSONObject o=new JSONObject().put("id",UUID.randomUUID().toString()).put("path",file.getPath()).put("revision",UUID.randomUUID().toString());
        setPassword(o,password); shares.put(o); saveShares(); return o.getString("id");
    }
    public synchronized void removeShare(String id) { JSONArray out=new JSONArray(); for(int i=0;i<shares.length();i++) { JSONObject o=shares.optJSONObject(i); if(o!=null&&!id.equals(o.optString("id"))) out.put(o); } shares=out; saveShares(); }
    public synchronized void setSharePassword(String id,String password) throws Exception { for(int i=0;i<shares.length();i++) { JSONObject o=shares.getJSONObject(i); if(id.equals(o.getString("id"))) { setPassword(o,password); o.put("revision",UUID.randomUUID().toString()); saveShares(); return; } } throw new IllegalArgumentException("共享不存在"); }
    private void setPassword(JSONObject o,String p) throws Exception { if(p==null) p=""; if(p.length()>128) throw new IllegalArgumentException("访问密码过长"); if(p.isEmpty()) { o.put("salt","").put("hash",""); } else { String salt=randomToken(); o.put("salt",salt).put("hash",derive(p,salt)); } }
    synchronized boolean checkSharePassword(Share s,String p) throws Exception { return !s.passwordSet() || MessageDigest.isEqual(s.hash.getBytes("UTF-8"),derive(p,s.salt).getBytes("UTF-8")); }
    synchronized boolean checkAdminPassword(String p) { try { return MessageDigest.isEqual(getAdminPassword().getBytes("UTF-8"),p.getBytes("UTF-8")); } catch(Exception e) { return false; } }
    private static String derive(String password,String salt) throws Exception { PBEKeySpec spec=new PBEKeySpec(password.toCharArray(),salt.getBytes("UTF-8"),60000,256); try { return Base64.getEncoder().encodeToString(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded()); } finally { spec.clearPassword(); } }
    synchronized void moved(File oldFile,File newFile) throws Exception { String old=oldFile.getCanonicalPath(), next=newFile.getCanonicalPath(); for(int i=0;i<shares.length();i++) { JSONObject o=shares.getJSONObject(i); String p=o.getString("path"); if(p.equals(old)||p.startsWith(old+File.separator)) o.put("path",next+p.substring(old.length())).put("revision",UUID.randomUUID().toString()); } saveShares(); }
    synchronized void deleted(File file) throws IOException { String path=file.getCanonicalPath(); JSONArray out=new JSONArray(); for(int i=0;i<shares.length();i++) { JSONObject o=shares.optJSONObject(i); if(o!=null) { String p=o.optString("path"); if(!p.equals(path)&&!p.startsWith(path+File.separator)) out.put(o); } } shares=out; saveShares(); }
    private void saveShares() { if(!prefs.edit().putString("shares",shares.toString()).commit()) throw new IllegalStateException("无法保存共享配置"); }
}
