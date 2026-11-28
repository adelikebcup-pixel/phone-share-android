package com.localshare.phone;

import android.content.Context;
import org.json.JSONObject;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import javax.imageio.ImageIO;

/** Temporary UI fixture; never packaged in the Android application. */
public final class PreviewServer {
    public static void main(String[] args) throws Exception {
        Path run = new File(args[1]).toPath();
        Path shared = Files.createDirectories(run.resolve("preview-share"));
        Path pictures = Files.createDirectories(shared.resolve("照片"));
        Path docs = Files.createDirectories(shared.resolve("文档/项目资料"));
        Path music = Files.createDirectories(shared.resolve("音乐"));
        Files.write(shared.resolve("欢迎使用.txt"), "用于浏览器验证的独立测试文件。".getBytes(StandardCharsets.UTF_8));
        Files.write(docs.resolve("测试说明.md"), "# 测试说明\n递归搜索、排序、下载、改名、上传。".getBytes(StandardCharsets.UTF_8));
        Files.write(shared.resolve("下载示例.bin"), new byte[2048]);
        BufferedImage photo = new BufferedImage(800, 600, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = photo.createGraphics();
        for (int y = 0; y < 600; y++) { graphics.setColor(new Color(70 + y / 5, 120 + y / 12, 160 + y / 20)); graphics.drawLine(0, y, 800, y); }
        graphics.setColor(new Color(240, 233, 204)); graphics.fillOval(550, 75, 130, 130);
        graphics.setColor(new Color(50, 95, 72)); graphics.fillPolygon(new int[]{0, 180, 450, 620, 800, 800, 0}, new int[]{420, 230, 480, 300, 490, 600, 600}, 7);
        graphics.dispose(); ImageIO.write(photo, "png", pictures.resolve("山间日落.png").toFile());
        BufferedImage portrait = new BufferedImage(600, 800, BufferedImage.TYPE_INT_RGB);
        Graphics2D second = portrait.createGraphics(); second.setColor(new Color(230, 171, 103)); second.fillRect(0, 0, 600, 800);
        second.setColor(new Color(245, 235, 208)); second.fillOval(220, 100, 150, 150);
        second.setColor(new Color(52, 98, 76)); second.fillPolygon(new int[]{0, 220, 390, 600, 600, 0}, new int[]{600, 380, 620, 420, 800, 800}, 6);
        second.dispose(); ImageIO.write(portrait, "png", pictures.resolve("林间晚霞.png").toFile());
        writeTone(music.resolve("播放测试.wav"));
        Path recordedVideo = new File(args[0], "tests/fixtures/playback-test.mp4").toPath();
        if (Files.isRegularFile(recordedVideo)) {
            Files.copy(recordedVideo, shared.resolve("视频播放测试.mp4"));
            Path videoFolder = Files.createDirectories(shared.resolve("视频/旅行片段"));
            Files.copy(recordedVideo, videoFolder.resolve("第二段视频.mp4"));
        }
        Path programs = Files.createDirectories(shared.resolve("程序/工具/安装包"));
        Files.write(programs.resolve("安装示例.EXE"), "EXE 分类测试文件；不包含可执行程序。".getBytes(StandardCharsets.UTF_8));
        Files.write(programs.resolve("setup.exe"), "Lowercase executable classification fixture; not an executable program.".getBytes(StandardCharsets.UTF_8));
        Path protectedFolder = Files.createDirectories(shared.resolve("密码保护"));
        Files.write(protectedFolder.resolve("内部文件.txt"), "受密码保护的测试文件".getBytes(StandardCharsets.UTF_8));
        Context context = new Context(new File(args[0], "app/src/main/assets"), run.resolve("app-files").toFile());
        ShareStore store = new ShareStore(context);
        store.updateSettings(new JSONObject().put("adminPassword", "preview-admin-8080").put("deviceName", "测试手机").put("title", "手机共享空间").put("subtitle", "照片、音乐和文档，随时从浏览器访问。"));
        store.addShare(shared.toString(), ""); store.addShare(protectedFolder.toString(), "preview-share-8080");
        CountDownLatch stopped = new CountDownLatch(1);
        final HttpServer[] server = new HttpServer[1];
        server[0] = new HttpServer(context, store, () -> { server[0].stop(); stopped.countDown(); });
        int port = Integer.parseInt(args[2]); server[0].start(port);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> server[0].stop()));
        System.out.println("PREVIEW_READY: http://127.0.0.1:" + port);
        System.out.println("PREVIEW_ADMIN: preview-admin-8080");
        System.out.println("PREVIEW_SHARE_PASSWORD: preview-share-8080");
        System.out.println("PREVIEW_FIXTURE: " + shared);
        stopped.await();
    }
    private static void writeTone(Path target) throws Exception {
        int rate = 16000, samples = rate * 2, bytes = samples * 2;
        ByteArrayOutputStream wav = new ByteArrayOutputStream();
        wav.write("RIFF".getBytes(StandardCharsets.US_ASCII)); little(wav, bytes + 36, 4); wav.write("WAVEfmt ".getBytes(StandardCharsets.US_ASCII));
        little(wav, 16, 4); little(wav, 1, 2); little(wav, 1, 2); little(wav, rate, 4); little(wav, rate * 2, 4); little(wav, 2, 2); little(wav, 16, 2);
        wav.write("data".getBytes(StandardCharsets.US_ASCII)); little(wav, bytes, 4);
        for (int i = 0; i < samples; i++) little(wav, (int)(Math.sin(i * 2 * Math.PI * 440 / rate) * 2000), 2);
        Files.write(target, wav.toByteArray());
    }
    private static void little(ByteArrayOutputStream out, int value, int count) { for (int i = 0; i < count; i++) out.write((value >>> (i * 8)) & 255); }
}
