package com.localshare.phone;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import javax.imageio.ImageIO;

public final class ImageFixtureGenerator {
    public static void main(String[] args) throws Exception {
        Path directory=Paths.get(args[0],"tests","fixtures"); Files.createDirectories(directory);
        writePng(directory.resolve("thumbnail-test.png"));
        writeOrientedJpeg(directory.resolve("orientation-6.jpg"));
        System.out.println("IMAGE_FIXTURES_READY: "+directory);
    }
    static void writePng(Path path) throws Exception { ImageIO.write(image(),"png",path.toFile()); }
    static void writeOrientedJpeg(Path path) throws Exception {
        ByteArrayOutputStream encoded=new ByteArrayOutputStream(); ImageIO.write(image(),"jpeg",encoded); byte[] jpeg=encoded.toByteArray();
        byte[] exif={'E','x','i','f',0,0,'I','I',42,0,8,0,0,0,1,0,18,1,3,0,1,0,0,0,6,0,0,0,0,0,0,0};
        ByteArrayOutputStream tagged=new ByteArrayOutputStream(); tagged.write(jpeg,0,2); tagged.write(255); tagged.write(225);
        int size=exif.length+2; tagged.write((size>>8)&255); tagged.write(size&255); tagged.write(exif); tagged.write(jpeg,2,jpeg.length-2); Files.write(path,tagged.toByteArray());
    }
    private static BufferedImage image() {
        BufferedImage image=new BufferedImage(800,600,BufferedImage.TYPE_INT_RGB); Graphics2D graphics=image.createGraphics();
        graphics.setColor(new Color(45,120,160));graphics.fillRect(0,0,800,600);graphics.setColor(new Color(240,185,95));graphics.fillRect(0,0,240,180);
        graphics.setColor(new Color(55,95,65));graphics.fillPolygon(new int[]{0,340,520,800,800,0},new int[]{420,170,460,300,600,600},6);graphics.dispose();return image;
    }
}
