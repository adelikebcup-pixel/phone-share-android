package com.localshare.phone;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Integration checks through real TCP requests to unchanged production classes. */
public final class IntegrationHarness {
    private static final String ADMIN = "integration-admin-password";
    private static final String PASSWORD = "folder-password-测试";
    private static final List<JSONObject> results = new ArrayList<>();
    private static int passed;
    private static int failed;
    private static int skipped;
    private static String base;
    private static ShareStore store;
    private static HttpServer server;
    private static Path fixture;
    private static String share;
    private static String secretShare;
    private static String childShare;
    private static Client admin;
    private static Client unlocked;
    private static final AtomicBoolean stopRequested = new AtomicBoolean();

    public static void main(String[] args) throws Exception {
        // HttpURLConnection otherwise silently drops Origin/Host test headers.
        System.setProperty("sun.net.http.allowRestrictedHeaders", "true");
        File project = new File(args[0]);
        Path run = new File(args[1]).toPath();
        fixture = Files.createDirectories(run.resolve("fixture"));
        Files.createDirectories(fixture.resolve("nested/deep"));
        write("alpha.txt", "abc");
        write("bravo.txt", "0123456789");
        write("nested/deep/needle.txt", "recursive-search-content");
        write("UPPER.EXE", "uppercase executable fixture");
        write("nested/deep/installer.EXE", "deep executable fixture");
        write("nested/deep/setup.exe", "lowercase executable fixture");
        Files.createDirectories(fixture.resolve("nested/needle-folder"));
        Files.createDirectories(fixture.resolve("locked"));
        write("locked/secret-needle.txt", "nested-password-protected");
        write("locked/secret-program.EXE", "locked executable fixture");
        write("locked/secret-image.png", "locked invalid image; auth must run before decode");
        write("photo.jpg", "fake-image");
        write("movie.mp4", "0123456789abcdefghij");
        write("song.mp3", "fake-audio");
        write("archive.zip", "fake-archive");
        write("中文 空格.txt", "中文内容");
        write("empty.txt", "");
        writeImage(fixture.resolve("thumbnail-source.png"), 800, 600, java.awt.Color.BLUE);
        writeImage(fixture.resolve("nested/deep/deep-image.PNG"), 600, 300, java.awt.Color.ORANGE);
        ImageFixtureGenerator.writeOrientedJpeg(fixture.resolve("orientation-6.jpg"));
        Files.setLastModifiedTime(fixture.resolve("alpha.txt"), java.nio.file.attribute.FileTime.fromMillis(1000000));
        Files.setLastModifiedTime(fixture.resolve("bravo.txt"), java.nio.file.attribute.FileTime.fromMillis(2000000));
        Path outside = run.resolve("outside.txt");
        Files.write(outside, "OUTSIDE_SECRET".getBytes(StandardCharsets.UTF_8));
        Path secret = Files.createDirectories(run.resolve("secret"));
        Files.write(secret.resolve("private.txt"), "private-content".getBytes(StandardCharsets.UTF_8));
        Context context = new Context(new File(project, "app/src/main/assets"), run.resolve("app-files").toFile());
        store = new ShareStore(context);
        store.updateSettings(new JSONObject().put("adminPassword", ADMIN));
        share = store.addShare(fixture.toString(), "");
        secretShare = store.addShare(secret.toString(), PASSWORD);
        childShare = store.addShare(fixture.resolve("locked").toString(), PASSWORD);
        int port;
        try (ServerSocket reservation = new ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))) { port = reservation.getLocalPort(); }
        server = new HttpServer(context, store, () -> stopRequested.set(true));
        server.start(port);
        base = "http://127.0.0.1:" + port;
        admin = new Client();
        unlocked = new Client();
        try {
            executeSuite(port);
        } finally {
            server.stop();
            JSONObject report = new JSONObject().put("passed", passed).put("failed", failed).put("skipped", skipped)
                .put("executedAtAsiaShanghai", java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Shanghai")).toString())
                .put("transport", "real TCP HTTP; unchanged production HttpServer, FileRepository and ShareStore")
                .put("platformScope", "JVM Android preferences/assets and real ImageIO image adapters; positive video codec checks require actual Android")
                .put("tests", new JSONArray(results));
            Files.write(run.resolve("integration-results.json"), report.toString(2).getBytes(StandardCharsets.UTF_8));
            System.out.println("RESULT: " + passed + " passed, " + failed + " failed, " + skipped + " skipped");
        }
        if (failed > 0) System.exit(1);
    }

    private static void executeSuite(int port) throws Exception {
        test("default download cap is 5 GiB", () -> {
            Response response = new Client().get("/api/public"); response.expect(200);
            check(response.json().getLong("maxDownloadBytes") == 5L * 1024 * 1024 * 1024, "expected 5 GiB");
        });
        test("public shares hide paths and passwords", () -> {
            String body = new Client().get("/api/public").text();
            check(!body.contains(fixture.toString()) && !body.contains(PASSWORD) && !body.contains(ADMIN), "private state leaked");
        });
        test("password protected share denies guest browsing", () -> denied(new Client().get(list(secretShare, ""))));
        test("wrong share password denied", () -> denied(unlocked.post("/api/unlock", json("shareId", secretShare, "password", "wrong"))));
        test("share unlock cookie allows protected files", () -> {
            unlocked.post("/api/unlock", json("shareId", secretShare, "password", PASSWORD)).expect(200);
            Response response = unlocked.get(file(secretShare, "private.txt")); response.expect(200);
            check(response.text().equals("private-content"), "wrong private file");
        });
        test("nested protected share cannot be bypassed through parent link", () -> {
            Response blocked = new Client().get(file(share, "locked/secret-needle.txt")); denied(blocked);
            check(blocked.json().getString("shareId").equals(childShare), "wrong blocking share id");
            denied(new Client().get(list(share, "locked")));
        });
        test("recursive search does not disclose children of locked nested share", () -> {
            Response response = new Client().get(list(share, "") + "&search=secret-needle"); response.expect(200);
            check(response.json().getJSONArray("items").length() == 0, "search disclosed locked child file");
        });
        test("nested share unlock permits access through parent link", () -> {
            Client visitor = new Client(); visitor.post("/api/unlock", json("shareId", childShare, "password", PASSWORD)).expect(200);
            Response response = visitor.get(file(share, "locked/secret-needle.txt")); response.expect(200);
            check(response.text().equals("nested-password-protected"), "unlock did not carry through parent");
        });
        test("admin settings deny guest", () -> denied(new Client().get("/api/admin/settings")));
        test("wrong admin password denied", () -> denied(new Client().post("/api/admin/login", json("password", "wrong"))));
        test("admin login and authenticated settings", () -> {
            admin.post("/api/admin/login", json("password", ADMIN)).expect(200);
            admin.get("/api/admin/settings").expect(200);
        });
        test("file mutations deny guest", () -> {
            denied(new Client().post("/api/mkdir", json("shareId", share, "path", "", "name", "unauthorized")));
            check(!Files.exists(fixture.resolve("unauthorized")), "unauthorized directory created");
        });
        test("recursive search finds files and folders in child directories", () -> {
            Response response = new Client().get(list(share, "") + "&search=needle"); response.expect(200);
            JSONArray items = response.json().getJSONArray("items");
            check(hasPath(items, "nested/deep/needle.txt") && hasPath(items, "nested/needle-folder"), "recursive results incomplete: " + items);
        });
        test("search stays under selected directory", () -> {
            Response response = new Client().get(list(share, "nested") + "&search=alpha"); response.expect(200);
            check(response.json().getJSONArray("items").length() == 0, "search escaped selected directory");
        });
        test("name sorting ascending and descending", () -> { verifySort("name", true); verifySort("name", false); });
        test("modified sorting ascending and descending", () -> { verifySort("modified", true); verifySort("modified", false); });
        test("size sorting ascending and descending", () -> { verifySort("size", true); verifySort("size", false); });
        test("folder size sorting measures complete recursive contents", () -> {
            JSONArray items = admin.get(list(share, "") + "&sort=size&order=asc").json().getJSONArray("items");
            JSONObject nested = findItem(items, "nested");
            long expectedSize;
            try (java.util.stream.Stream<Path> files = Files.walk(fixture.resolve("nested"))) { expectedSize = files.filter(Files::isRegularFile).mapToLong(path -> path.toFile().length()).sum(); }
            check(nested.getLong("size") == expectedSize, "folder size not recursive");
            check(nested.getBoolean("sizeComplete"), "simple folder size marked incomplete");
            long last = -1;
            for (int i = 0; i < items.length(); i++) if (items.getJSONObject(i).getBoolean("isDirectory")) {
                long size = items.getJSONObject(i).getLong("size"); check(size >= last, "folders not sorted by subtree size"); last = size;
            }
        });
        test("file type filters image video audio document archive exe are recursive and file only", () -> {
            for (String type : Arrays.asList("image", "video", "audio", "document", "archive", "exe")) {
                Response response = new Client().get(list(share, "") + "&type=" + type); response.expect(200);
                JSONArray items = response.json().getJSONArray("items"); int matches = 0;
                for (int i = 0; i < items.length(); i++) {
                    JSONObject entry = items.getJSONObject(i);
                    check(!entry.getBoolean("isDirectory"), "folder included in file type filter " + type + ": " + entry);
                    check(entry.getString("type").equals(type), "type filter leaked " + entry); matches++;
                }
                check(matches > 0, "no match for " + type);
            }
        });
        test("exe classification is case insensitive and reaches deep child directories", () -> {
            Response response = new Client().get(list(share, "") + "&type=exe"); response.expect(200);
            JSONArray items = response.json().getJSONArray("items");
            check(hasPath(items, "UPPER.EXE") && hasPath(items, "nested/deep/installer.EXE") && hasPath(items, "nested/deep/setup.exe"), "exe results incomplete: " + items);
            check(!hasPath(items, "locked/secret-program.EXE"), "locked nested executable name leaked");
        });
        test("type filter searches selected directory subtree without including parent files", () -> {
            Response response = new Client().get(list(share, "nested") + "&type=image"); response.expect(200);
            JSONArray items = response.json().getJSONArray("items");
            check(hasPath(items, "nested/deep/deep-image.PNG"), "deep image omitted");
            check(!hasPath(items, "thumbnail-source.png") && !hasPath(items, "photo.jpg"), "type filter escaped selected directory");
            for (int i = 0; i < items.length(); i++) check(!items.getJSONObject(i).getBoolean("isDirectory"), "directory mixed with images");
        });
        test("search and file type are intersected while retaining recursive results", () -> {
            Response response = new Client().get(list(share, "") + "&type=exe&search=setup"); response.expect(200);
            JSONArray items = response.json().getJSONArray("items");
            check(items.length() == 1 && hasPath(items, "nested/deep/setup.exe"), "search/type intersection wrong: " + items);
            Response none = new Client().get(list(share, "") + "&type=video&search=needle"); none.expect(200);
            check(none.json().getJSONArray("items").length() == 0, "nonmatching search/type intersection leaked items");
        });
        test("recursive categorized file results retain name time and size sorting", () -> {
            for (String field : Arrays.asList("name", "modified", "size")) for (boolean ascending : new boolean[]{true, false}) verifySort(field, ascending, "exe");
        });
        test("unicode filename download", () -> {
            Response response = new Client().get(file(share, "中文 空格.txt")); response.expect(200);
            check(response.text().equals("中文内容"), "unicode download changed");
        });
        test("byte range provides seek segment", () -> {
            Response response = new Client().get(file(share, "movie.mp4"), "Range", "bytes=4-8"); response.expect(206);
            check(response.text().equals("45678"), "wrong range content");
            check("bytes 4-8/20".equals(response.header("Content-Range")), "wrong Content-Range");
            check("bytes".equals(response.header("Accept-Ranges")), "missing Accept-Ranges");
        });
        test("suffix and open ended ranges", () -> {
            Response suffix = new Client().get(file(share, "movie.mp4"), "Range", "bytes=-3"); suffix.expect(206);
            check(suffix.text().equals("hij"), "wrong suffix range");
            Response tail = new Client().get(file(share, "movie.mp4"), "Range", "bytes=17-"); tail.expect(206);
            check(tail.text().equals("hij"), "wrong tail range");
        });
        test("unsatisfiable range rejected", () -> new Client().get(file(share, "movie.mp4"), "Range", "bytes=999-1000").expect(416));
        test("empty file download returns no bytes", () -> {
            Response response = new Client().get(file(share, "empty.txt")); response.expect(200); check(response.bytes.length == 0, "empty file not empty");
        });
        test("inline SVG has sandboxed content policy", () -> {
            write("script.svg", "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert('test')</script></svg>");
            Response response = new Client().get(file(share, "script.svg")); response.expect(200);
            check(response.header("Content-Security-Policy").contains("sandbox"), "SVG lacked sandbox");
            check(response.header("Content-Security-Policy").contains("default-src 'none'"), "SVG lacked restrictive source policy");
            check("DENY".equals(response.header("X-Frame-Options")), "SVG may be framed");
        });
        test("image thumbnail returns decodable bounded JPEG with stable cache response", () -> {
            String path = thumbnail(share, "thumbnail-source.png");
            Response response = new Client().get(path); response.expect(200);
            check(response.header("Content-Type").startsWith("image/jpeg"), "thumbnail MIME not JPEG");
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(new ByteArrayInputStream(response.bytes));
            check(image != null && Math.max(image.getWidth(), image.getHeight()) == 160, "default thumbnail dimensions wrong");
            Response cached = new Client().get(path); cached.expect(200); check(Arrays.equals(cached.bytes, response.bytes), "same unchanged image returned inconsistent thumbnail");
            Response large = new Client().get(path + "&size=999"); large.expect(200);
            java.awt.image.BufferedImage bounded = javax.imageio.ImageIO.read(new ByteArrayInputStream(large.bytes));
            check(Math.max(bounded.getWidth(), bounded.getHeight()) <= 320, "large requested thumbnail not bounded");
        });
        test("EXIF orientation rotates thumbnail into upright portrait dimensions", () -> {
            Response response=new Client().get(thumbnail(share,"orientation-6.jpg"));response.expect(200);
            java.awt.image.BufferedImage image=javax.imageio.ImageIO.read(new ByteArrayInputStream(response.bytes));
            check(image.getHeight()>image.getWidth() && image.getHeight()==160,"orientation6 was not rotated upright: "+image.getWidth()+"x"+image.getHeight());
        });
        test("thumbnail passwords protect parent links and cached images", () -> {
            Response nested = new Client().get(thumbnail(share, "locked/secret-image.png")); denied(nested);
            check(nested.json().getString("shareId").equals(childShare), "thumbnail reported wrong protected share");
            String id = store.addShare(fixture.resolve("thumbnail-source.png").toString(), PASSWORD);
            try {
                Client visitor = new Client(); visitor.post("/api/unlock", json("shareId", id, "password", PASSWORD)).expect(200);
                visitor.get(thumbnail(id, "")).expect(200);
                Response blocked = new Client().get(thumbnail(share, "thumbnail-source.png")); denied(blocked);
                check(blocked.json().getString("shareId").equals(id), "parent thumbnail bypassed nested single-file password");
                store.setSharePassword(id, "new-thumbnail-password"); denied(visitor.get(thumbnail(id, "")));
            } finally { store.removeShare(id); }
            new Client().get(thumbnail(id, "")).expect(404);
        });
        test("thumbnail rejects unsupported type corrupt media and invalid request inputs", () -> {
            new Client().get(thumbnail(share, "alpha.txt")).expect(415);
            new Client().get(thumbnail(share, "UPPER.EXE")).expect(415);
            new Client().get(thumbnail(share, "photo.jpg")).expect(415);
            Response traversal = new Client().get(thumbnail(share, "../outside.txt")); check(traversal.status >= 400, "thumbnail traversal accepted");
            new Client().get(thumbnail(share, "thumbnail-source.png") + "&size=not-a-number").expect(400);
            new Client().get(thumbnail(share, "missing.png")).expect(404);
        });
        test("encoded path traversal cannot access outside file", () -> {
            Response response = new Client().get(file(share, "../outside.txt"));
            check(response.status >= 400, "traversal status " + response.status); check(!response.text().contains("OUTSIDE_SECRET"), "outside file exposed");
        });
        test("absolute path cannot access outside file", () -> {
            Response response = new Client().get(file(share, fixture.getParent().resolve("outside.txt").toString()));
            check(response.status >= 400, "absolute path accepted");
        });
        test("symbolic link outside shared root denied for file search and ZIP", () -> {
            Path link = fixture.resolve("outside-link.txt");
            try { Files.createSymbolicLink(link, fixture.getParent().resolve("outside.txt")); }
            catch (IOException | UnsupportedOperationException unavailable) { throw new Skip("Host does not permit test symbolic links: " + unavailable.getMessage()); }
            try {
                Response response = admin.get(file(share, "outside-link.txt")); check(response.status >= 400, "symlink exposed outside file");
                JSONArray search = admin.get(list(share, "") + "&search=outside-link").json().getJSONArray("items"); check(search.length() == 0, "search included outside symlink");
                Response zip = admin.post("/api/zip", new JSONObject().put("shareId", share).put("paths", new JSONArray(Arrays.asList("outside-link.txt"))));
                check(zip.status >= 400, "ZIP exposed outside symlink");
            } finally { Files.deleteIfExists(link); }
        });
        test("foreign Origin rejected for mutations", () -> {
            Response response = admin.post("/api/mkdir", json("shareId", share, "path", "", "name", "evil"), "Origin", "http://evil.example");
            check(response.status >= 400, "cross origin request accepted"); check(!Files.exists(fixture.resolve("evil")), "cross origin directory created");
        });
        test("foreign Host rejected", () -> {
            for (String host : Arrays.asList("evil.example", "evil.example:" + port)) {
                byte[] request = ("GET /api/public HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8);
                String response = raw(port, request); check(response.startsWith("HTTP/1.1 403") || response.startsWith("HTTP/1.1 400"), "foreign Host accepted: " + response);
            }
        });
        test("mkdir creates new folder", () -> {
            admin.post("/api/mkdir", json("shareId", share, "path", "", "name", "created")).expect(200);
            check(Files.isDirectory(fixture.resolve("created")), "new folder missing");
        });
        test("mkdir refuses traversal name", () -> {
            Response response = admin.post("/api/mkdir", json("shareId", share, "path", "", "name", "../escaped"));
            check(response.status >= 400, "traversal folder name accepted");
        });
        test("same name upload returns conflict preserving original", () -> {
            Response response = admin.binary(upload("alpha.txt", false), "replacement".getBytes(StandardCharsets.UTF_8)); response.expect(409);
            check(read("alpha.txt").equals("abc"), "conflicting upload damaged original");
        });
        test("explicit overwrite replaces uploaded file", () -> {
            admin.binary(upload("alpha.txt", true), "replacement".getBytes(StandardCharsets.UTF_8)).expect(200);
            check(read("alpha.txt").equals("replacement"), "overwrite did not replace original");
        });
        test("interrupted overwrite preserves original and removes temporary file", () -> {
            String headers = "POST " + upload("alpha.txt", true) + " HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nCookie: LS_ADMIN=" + admin.cookies.get("LS_ADMIN")
                + "\r\nContent-Type: application/octet-stream\r\nContent-Length: 100\r\nConnection: close\r\n\r\n";
            try (Socket socket = new Socket("127.0.0.1", port)) {
                socket.getOutputStream().write((headers + "abcd").getBytes(StandardCharsets.UTF_8)); socket.getOutputStream().flush();
                boolean pending = false; long pendingDeadline = System.nanoTime() + 2000000000L;
                while (System.nanoTime() < pendingDeadline) {
                    try (java.util.stream.Stream<Path> files = Files.list(fixture)) { pending = files.anyMatch(path -> path.getFileName().toString().startsWith(".localshare-upload-")); }
                    if (pending) break; Thread.sleep(20);
                }
                check(pending, "did not observe a pending partial upload before disconnect");
            }
            long deadline = System.nanoTime() + 2000000000L;
            boolean clean = false;
            while (System.nanoTime() < deadline) {
                // An HTTP request acts as a barrier while the disconnected writer finishes.
                admin.get(list(share, "")).expect(200);
                try (java.util.stream.Stream<Path> files = Files.list(fixture)) { clean = files.noneMatch(path -> path.getFileName().toString().startsWith(".localshare-upload-")); }
                if (clean) break; Thread.sleep(20);
            }
            check(clean, "upload temporary file remained after disconnect");
            check(read("alpha.txt").equals("replacement"), "interrupted upload damaged original");
        });
        test("new binary upload with unicode filename", () -> {
            byte[] bytes = {0, 1, 2, 3, (byte)255};
            admin.binary(upload("上传 文件.bin", false), bytes).expect(200);
            check(Arrays.equals(Files.readAllBytes(fixture.resolve("上传 文件.bin")), bytes), "binary upload altered bytes");
        });
        test("upload traversal name rejected", () -> {
            Response response = admin.binary(upload("../escaped.txt", false), "payload".getBytes(StandardCharsets.UTF_8));
            check(response.status >= 400, "upload traversal accepted");
        });
        test("rename changes file name and preserves contents", () -> {
            admin.post("/api/rename", json("shareId", share, "path", "上传 文件.bin", "name", "renamed.bin")).expect(200);
            check(Files.exists(fixture.resolve("renamed.bin")) && !Files.exists(fixture.resolve("上传 文件.bin")), "rename failed");
        });
        test("rename collision rejected", () -> {
            admin.post("/api/rename", json("shareId", share, "path", "renamed.bin", "name", "bravo.txt")).expect(409);
            check(read("bravo.txt").equals("0123456789"), "rename collision damaged target");
        });
        test("bulk ZIP downloads selected file and recursive folder", () -> {
            Response response = admin.post("/api/zip", new JSONObject().put("shareId", share).put("paths", new JSONArray(Arrays.asList("bravo.txt", "nested")))); response.expect(200);
            Map<String, byte[]> zipped = unzip(response.bytes);
            check(zipContains(zipped, "bravo.txt", "0123456789"), "selected file missing from ZIP: " + zipped.keySet());
            check(zipContains(zipped, "nested/deep/needle.txt", "recursive-search-content"), "nested file missing from ZIP: " + zipped.keySet());
        });
        test("bulk ZIP refuses traversal selection", () -> {
            Response response = admin.post("/api/zip", new JSONObject().put("shareId", share).put("paths", new JSONArray(Arrays.asList("../outside.txt"))));
            check(response.status >= 400, "ZIP traversal accepted");
        });
        test("remote settings rename device and web title", () -> {
            admin.post("/api/admin/settings", json("deviceName", "测试手机", "title", "测试共享页面", "subtitle", "测试小字", "maxDownloadGb", 5)).expect(200);
            JSONObject actual = new Client().get("/api/public").json();
            check(actual.getString("deviceName").equals("测试手机") && actual.getString("title").equals("测试共享页面") && actual.getString("subtitle").equals("测试小字"), "settings failed to persist");
        });
        test("remote settings reject listener port changes", () -> {
            admin.post("/api/admin/settings", json("port", 12345)).expect(400);
            new Client().get("/api/public").expect(200);
        });
        test("organize denies guests and rejects a single file share", () -> {
            denied(new Client().post("/api/organize", json("shareId", share, "path", "", "preview", true)));
            String id = store.addShare(fixture.resolve("song.mp3").toString(), "");
            admin.post("/api/organize", json("shareId", id, "path", "", "preview", true)).expect(400);
            store.removeShare(id);
        });
        test("organize preview is read only and execution moves files safely by type", () -> {
            Path folder = Files.createDirectories(fixture.getParent().resolve("organize-fixture"));
            Files.createDirectories(folder.resolve("文档")); Files.createDirectories(folder.resolve("keep-directory"));
            Files.write(folder.resolve("文档/readme.txt"), "existing-must-remain".getBytes(StandardCharsets.UTF_8));
            Files.write(folder.resolve("keep-directory/keep.txt"), "do-not-recurse".getBytes(StandardCharsets.UTF_8));
            String[] names = {"readme.txt", "photo.png", "movie.mp4", "song.mp3", "archive.zip", "data.bin", "install.EXE", "其他"};
            for (String name : names) Files.write(folder.resolve(name), ("content-" + name).getBytes(StandardCharsets.UTF_8));
            String id = store.addShare(folder.toString(), "");
            String photoShare = store.addShare(folder.resolve("photo.png").toString(), PASSWORD);
            Client visitor = new Client(); visitor.post("/api/unlock", json("shareId", photoShare, "password", PASSWORD)).expect(200);
            Response preview = admin.post("/api/organize", json("shareId", id, "path", "", "preview", true)); preview.expect(200);
            JSONArray planned = preview.json().getJSONArray("moves"); check(planned.length() == names.length, "wrong preview count: " + planned);
            for (String name : names) check(Files.exists(folder.resolve(name)), "preview moved a source file");
            check(!Files.exists(folder.resolve("照片")), "preview created classification directory");
            Response moved = admin.post("/api/organize", json("shareId", id, "path", "", "preview", false)); moved.expect(200);
            JSONArray changes = moved.json().getJSONArray("moves");
            check(moved.json().getJSONArray("failures").length() == 0, "organize had failures");
            for (int i = 0; i < changes.length(); i++) {
                JSONObject change = changes.getJSONObject(i); String from = change.getString("from"), to = change.getString("to");
                check(!Files.exists(folder.resolve(from)), "source not moved: " + from);
                check(new String(Files.readAllBytes(folder.resolve(to)), StandardCharsets.UTF_8).equals("content-" + from), "moved content changed: " + to);
            }
            check(new String(Files.readAllBytes(folder.resolve("文档/readme.txt")), StandardCharsets.UTF_8).equals("existing-must-remain"), "organize overwrote existing same-name target");
            check(Files.exists(folder.resolve("keep-directory/keep.txt")), "organize recursed into existing directory");
            check(Files.exists(folder.resolve("照片/photo.png")) && Files.exists(folder.resolve("视频/movie.mp4")) && Files.exists(folder.resolve("音频/song.mp3")) && Files.exists(folder.resolve("压缩包/archive.zip")), "type classification incorrect");
            check(Files.exists(folder.resolve("EXE/install.EXE")),"organize did not classify uppercase executable into EXE folder");
            check(store.findShare(photoShare).path.equals(folder.resolve("照片/photo.png").toFile().getCanonicalPath()), "moved shared file path not synchronized");
            denied(visitor.get(file(photoShare, "")));
            visitor.post("/api/unlock", json("shareId", photoShare, "password", PASSWORD)).expect(200); visitor.get(file(photoShare, "")).expect(200);
            store.removeShare(photoShare); store.removeShare(id);
        });
        test("configured cap rejects individual and aggregate oversized download", () -> {
            admin.post("/api/admin/settings", json("maxDownloadGb", 0.001)).expect(200);
            write("oversize.bin", repeat('x', 2 * 1024 * 1024));
            Response one = admin.get(file(share, "oversize.bin") + "&download=1"); check(one.status == 413, "oversize single status " + one.status);
            Response multiple = admin.post("/api/zip", new JSONObject().put("shareId", share).put("paths", new JSONArray(Arrays.asList("oversize.bin"))));
            check(multiple.status == 413, "oversize ZIP status " + multiple.status);
            write("medium-a.bin", repeat('a', 600 * 1024)); write("medium-b.bin", repeat('b', 600 * 1024));
            admin.get(file(share, "medium-a.bin") + "&download=1").expect(200);
            Response aggregate = admin.post("/api/zip", new JSONObject().put("shareId", share).put("paths", new JSONArray(Arrays.asList("medium-a.bin", "medium-b.bin"))));
            check(aggregate.status == 413, "sum of smaller files exceeded cap without rejection: " + aggregate.status);
            admin.post("/api/admin/settings", json("maxDownloadGb", 5)).expect(200);
        });
        test("batch delete removes file and recursive folder", () -> {
            admin.post("/api/delete", new JSONObject().put("shareId", share).put("paths", new JSONArray(Arrays.asList("renamed.bin", "created")))).expect(200);
            check(!Files.exists(fixture.resolve("renamed.bin")) && !Files.exists(fixture.resolve("created")), "batch deletion incomplete");
        });
        test("share password change invalidates existing unlock", () -> {
            admin.post("/api/admin/share-password", json("id", secretShare, "password", "updated-password")).expect(200);
            denied(unlocked.get(file(secretShare, "private.txt")));
            unlocked.post("/api/unlock", json("shareId", secretShare, "password", "updated-password")).expect(200);
            unlocked.get(file(secretShare, "private.txt")).expect(200);
        });
        test("share revocation removes list and denies old link", () -> {
            admin.post("/api/admin/unshare", json("id", secretShare)).expect(200);
            Response response = unlocked.get(file(secretShare, "private.txt")); check(response.status >= 400, "unshared link accessible");
            check(!new Client().get("/api/public").text().contains(secretShare), "share remained public");
        });
        test("single file share can download root and cannot list siblings", () -> {
            Response added = admin.post("/api/admin/share", json("path", fixture.resolve("bravo.txt").toString(), "password", "")); added.expect(200);
            String id = added.json().getString("id");
            Response response = new Client().get(file(id, "")); response.expect(200); check(response.text().equals("0123456789"), "single file root fails");
            Response escaped = new Client().get(file(id, "alpha.txt")); check(escaped.status >= 400, "single file sibling exposed");
            admin.post("/api/rename", json("shareId", id, "path", "", "name", "single-renamed.txt")).expect(200);
            check(store.findShare(id).path.equals(fixture.resolve("single-renamed.txt").toFile().getCanonicalPath()), "single shared root path not updated");
            new Client().get(file(id, "")).expect(200);
            admin.post("/api/delete", new JSONObject().put("shareId", id).put("paths", new JSONArray(Arrays.asList("")))).expect(200);
            check(store.findShare(id) == null, "deleted single file root remained shared");
        });
        test("directory root rename updates path and invalidates unlock then root delete unshares", () -> {
            Path source = Files.createDirectories(fixture.getParent().resolve("move-root"));
            Files.write(source.resolve("inside.txt"), "root-rename-content".getBytes(StandardCharsets.UTF_8));
            Response added = admin.post("/api/admin/share", json("path", source.toString(), "password", PASSWORD)); added.expect(200);
            String id = added.json().getString("id"); Client visitor = new Client();
            visitor.post("/api/unlock", json("shareId", id, "password", PASSWORD)).expect(200);
            admin.post("/api/rename", json("shareId", id, "path", "", "name", "renamed-root")).expect(200);
            Path moved = source.resolveSibling("renamed-root");
            check(store.findShare(id).path.equals(moved.toFile().getCanonicalPath()), "directory shared root path not updated");
            denied(visitor.get(file(id, "inside.txt")));
            visitor.post("/api/unlock", json("shareId", id, "password", PASSWORD)).expect(200);
            Response read = visitor.get(file(id, "inside.txt")); read.expect(200); check(read.text().equals("root-rename-content"), "renamed shared root unreadable");
            admin.post("/api/delete", new JSONObject().put("shareId", id).put("paths", new JSONArray(Arrays.asList("")))).expect(200);
            check(store.findShare(id) == null && !Files.exists(moved), "directory root delete did not revoke share");
        });
        test("recursive search finds a target after more than 50000 unmatched entries", () -> {
            Path folder = Files.createDirectories(fixture.getParent().resolve("large-search-fixture"));
            for (int i = 0; i < 50001; i++) Files.createFile(folder.resolve(String.format(java.util.Locale.ROOT, "file-%05d.txt", i)));
            Path child = Files.createDirectories(folder.resolve("zzzz-target-folder"));
            Files.write(child.resolve("zzzz-needle.txt"), "large-search-target".getBytes(StandardCharsets.UTF_8));
            File[] traversal = folder.toFile().listFiles(); int preceding = 0;
            for (File entry : traversal) { if (entry.getName().equals("zzzz-target-folder")) break; preceding++; }
            check(preceding > 50000, "host enumeration did not put target after 50000 entries; observed " + preceding);
            String id = store.addShare(folder.toString(), "");
            Client largeSearch = new Client(); largeSearch.readTimeoutMillis = 180000;
            Response found = largeSearch.get(list(id, "") + "&search=zzzz-needle"); found.expect(200);
            check(hasPath(found.json().getJSONArray("items"), "zzzz-target-folder/zzzz-needle.txt"), "large recursive search omitted late target");
            check(!found.json().getBoolean("truncated"), "unmatched entry count truncated search");
            store.removeShare(id);
        });
        test("admin password change invalidates existing admin cookie", () -> {
            admin.post("/api/admin/settings", json("adminPassword", "new-admin-password")).expect(200);
            denied(admin.get("/api/admin/settings"));
            admin = new Client(); admin.post("/api/admin/login", json("password", "new-admin-password")).expect(200);
        });
        test("remote stop triggers native service callback", () -> {
            admin.post("/api/admin/stop", new JSONObject()).expect(200); check(stopRequested.get(), "stop callback missing");
        });
        test("server stop and start preserves functioning listener", () -> {
            server.stop(); server.start(port);
            new Client().get("/api/public").expect(200);
        });
        test("server stop closes idle clients and releases listening port", () -> {
            Socket idle = new Socket("127.0.0.1", port); idle.setSoTimeout(3000);
            idle.getOutputStream().write("GET /api/public HTTP/1.1\r\n".getBytes(StandardCharsets.UTF_8)); idle.getOutputStream().flush();
            server.stop(); check(!server.isRunning(), "server remains running");
            boolean closed = false;
            try { closed = idle.getInputStream().read() == -1; } catch (IOException disconnected) { closed = true; }
            idle.close(); check(closed, "idle client connection not closed");
            try (ServerSocket rebound = new ServerSocket(port)) { check(rebound.isBound(), "port cannot rebind"); }
        });
    }

    private static void test(String name, Checked test) {
        long start = System.nanoTime();
        JSONObject result = new JSONObject().put("name", name);
        try { test.run(); passed++; result.put("status", "passed"); System.out.println("PASS " + name); }
        catch (Skip exception) { skipped++; result.put("status", "skipped").put("reason", exception.getMessage()); System.out.println("SKIP " + name + " — " + exception.getMessage()); }
        catch (Throwable error) { failed++; result.put("status", "failed").put("error", error.toString()); System.out.println("FAIL " + name + " — " + error); }
        result.put("milliseconds", (System.nanoTime() - start) / 1000000); results.add(result);
    }
    private interface Checked { void run() throws Exception; }
    private static final class Skip extends Exception { Skip(String reason) { super(reason); } }
    private static void check(boolean success, String message) { if (!success) throw new AssertionError(message); }
    private static void denied(Response response) { check(response.status == 401 || response.status == 403, "expected 401/403, got " + response.status + " " + response.text()); }
    private static JSONObject json(Object... pairs) { JSONObject result = new JSONObject(); for (int i = 0; i < pairs.length; i += 2) result.put((String)pairs[i], pairs[i + 1]); return result; }
    private static String q(String text) throws Exception { return URLEncoder.encode(text, "UTF-8"); }
    private static String list(String id, String path) throws Exception { return "/api/list?share=" + q(id) + "&path=" + q(path); }
    private static String file(String id, String path) throws Exception { return "/api/file?share=" + q(id) + "&path=" + q(path); }
    private static String thumbnail(String id, String path) throws Exception { return "/api/thumbnail?share=" + q(id) + "&path=" + q(path); }
    private static String upload(String name, boolean overwrite) throws Exception { return "/api/upload?share=" + q(share) + "&path=&name=" + q(name) + "&overwrite=" + (overwrite ? 1 : 0); }
    private static boolean hasPath(JSONArray items, String path) { for (int i = 0; i < items.length(); i++) if (items.getJSONObject(i).getString("path").equals(path)) return true; return false; }
    private static JSONObject findItem(JSONArray items, String path) { for (int i = 0; i < items.length(); i++) if (items.getJSONObject(i).getString("path").equals(path)) return items.getJSONObject(i); throw new AssertionError("Missing item: " + path); }
    private static void write(String path, String text) throws IOException { Files.write(fixture.resolve(path), text.getBytes(StandardCharsets.UTF_8)); }
    private static void writeImage(Path path, int width, int height, java.awt.Color color) throws IOException {
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D graphics = image.createGraphics(); graphics.setColor(color); graphics.fillRect(0, 0, width, height); graphics.dispose();
        javax.imageio.ImageIO.write(image, "png", path.toFile());
    }
    private static String read(String path) throws IOException { return new String(Files.readAllBytes(fixture.resolve(path)), StandardCharsets.UTF_8); }
    private static String repeat(char value, int count) { char[] chars = new char[count]; Arrays.fill(chars, value); return new String(chars); }
    private static void verifySort(String field, boolean ascending) throws Exception {
        verifySort(field, ascending, "all");
    }
    private static void verifySort(String field, boolean ascending, String type) throws Exception {
        Response response = new Client().get(list(share, "") + "&type=" + type + "&sort=" + field + "&order=" + (ascending ? "asc" : "desc")); response.expect(200);
        JSONArray items = response.json().getJSONArray("items"); JSONObject last = null;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i); if (item.getBoolean("isDirectory")) continue;
            if (last != null) {
                int comparison = field.equals("name") ? last.getString(field).compareToIgnoreCase(item.getString(field)) : Long.compare(last.getLong(field), item.getLong(field));
                check(ascending ? comparison <= 0 : comparison >= 0, field + " sort incorrect: " + last + " then " + item);
            }
            last = item;
        }
    }
    private static byte[] readAll(InputStream stream) throws IOException {
        if (stream == null) return new byte[0]; ByteArrayOutputStream result = new ByteArrayOutputStream(); byte[] buffer = new byte[8192]; int read;
        while ((read = stream.read(buffer)) >= 0) if (read > 0) result.write(buffer, 0, read); return result.toByteArray();
    }
    private static Map<String, byte[]> unzip(byte[] bytes) throws IOException {
        Map<String, byte[]> result = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            ZipEntry entry; while ((entry = zip.getNextEntry()) != null) result.put(entry.getName(), readAll(zip));
        }
        return result;
    }
    private static boolean zipContains(Map<String, byte[]> zip, String suffix, String content) {
        for (Map.Entry<String, byte[]> entry : zip.entrySet()) if (entry.getKey().endsWith(suffix) && new String(entry.getValue(), StandardCharsets.UTF_8).equals(content)) return true;
        return false;
    }
    private static String raw(int port, byte[] request) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000); socket.getOutputStream().write(request); socket.getOutputStream().flush();
            return new String(readAll(socket.getInputStream()), StandardCharsets.UTF_8);
        }
    }
    private static final class Client {
        private final Map<String, String> cookies = new LinkedHashMap<>();
        private int readTimeoutMillis = 60000;
        Response get(String path, String... headers) throws Exception { return request("GET", path, null, null, headers); }
        Response post(String path, JSONObject body, String... headers) throws Exception { return request("POST", path, body.toString().getBytes(StandardCharsets.UTF_8), "application/json", headers); }
        Response binary(String path, byte[] bytes) throws Exception { return request("POST", path, bytes, "application/octet-stream"); }
        Response request(String method, String path, byte[] bytes, String contentType, String... headers) throws Exception {
            HttpURLConnection connection = (HttpURLConnection)new URL(base + path).openConnection();
            connection.setRequestMethod(method); connection.setConnectTimeout(5000); connection.setReadTimeout(readTimeoutMillis); connection.setInstanceFollowRedirects(false);
            if (!cookies.isEmpty()) { StringBuilder value = new StringBuilder(); for (Map.Entry<String, String> cookie : cookies.entrySet()) { if (value.length() > 0) value.append("; "); value.append(cookie.getKey()).append('=').append(cookie.getValue()); } connection.setRequestProperty("Cookie", value.toString()); }
            for (int i = 0; i < headers.length; i += 2) connection.setRequestProperty(headers[i], headers[i + 1]);
            if (bytes != null) {
                connection.setDoOutput(true); connection.setRequestProperty("Content-Type", contentType); connection.setFixedLengthStreamingMode(bytes.length);
                try (java.io.OutputStream out = connection.getOutputStream()) { out.write(bytes); }
            }
            int status = connection.getResponseCode();
            for (Map.Entry<String, List<String>> header : connection.getHeaderFields().entrySet()) if ("Set-Cookie".equalsIgnoreCase(header.getKey())) {
                for (String cookie : header.getValue()) { String[] pair = cookie.split(";", 2)[0].split("=", 2); if (pair.length == 2) cookies.put(pair[0], pair[1]); }
            }
            byte[] body;
            try (InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream()) { body = readAll(input); }
            Response response = new Response(status, body, connection.getHeaderFields()); connection.disconnect(); return response;
        }
    }
    private static final class Response {
        final int status; final byte[] bytes; final Map<String, List<String>> headers;
        Response(int status, byte[] bytes, Map<String, List<String>> headers) { this.status = status; this.bytes = bytes; this.headers = headers; }
        String text() { return new String(bytes, StandardCharsets.UTF_8); }
        JSONObject json() { return new JSONObject(text()); }
        void expect(int wanted) { check(status == wanted, "expected HTTP " + wanted + ", got " + status + " " + text().substring(0, Math.min(300, text().length()))); }
        String header(String name) { for (Map.Entry<String, List<String>> header : headers.entrySet()) if (name.equalsIgnoreCase(header.getKey())) return header.getValue().get(0); return null; }
    }
}
