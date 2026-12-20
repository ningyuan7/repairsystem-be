package com.gaofeng.repair.seed;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public final class MinimalJpegGenerator {

    private MinimalJpegGenerator() {}

    /**
     * 生成确定性的最小合法 JPEG 文件（16x16 RGB），包含合法 JPEG SOI/EOI 标记，
     * 可被浏览器、Java ImageIO 及应用 ImageSanitizer 正常解码。
     */
    public static byte[] generateMinimalJpeg(String labelSeed) {
        int hash = labelSeed == null ? 0 : labelSeed.hashCode();
        int r = 40 + (Math.abs(hash) % 180);
        int g = 40 + (Math.abs(hash / 31) % 180);
        int b = 40 + (Math.abs(hash / 997) % 180);

        BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(new Color(r, g, b));
            graphics.fillRect(0, 0, 16, 16);
            graphics.setColor(new Color(255 - r, 255 - g, 255 - b));
            graphics.fillRect(4, 4, 8, 8);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(image, "jpeg", out)) {
                throw new IllegalStateException("JDK ImageIO 缺少 JPEG 编码器");
            }
        } catch (IOException ex) {
            throw new IllegalStateException("生成最小合法 JPG 失败", ex);
        }
        return out.toByteArray();
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }
}
