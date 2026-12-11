package com.aiscam.antiscam.video.render;

import com.aiscam.antiscam.video.snapshot.FinalCutSnapshot;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import com.aiscam.antiscam.video.VideoException;
import javax.imageio.ImageIO;

/** Renders one private still frame per line. All text comes from the sanitized snapshot; nothing is user-supplied HTML. */
final class SlideRenderer {
    private static final Color BACKGROUND = new Color(0x0F172A);
    private static final Color CARD = new Color(0x1E293B);
    private static final Color TEXT = new Color(0xF1F5F9);
    private static final Color MUTED = new Color(0x94A3B8);
    private static final Color ACCENT = new Color(0x38BDF8);
    private static final Color SCAMMER = new Color(0xFB7185);
    private static final Color VICTIM = new Color(0x60A5FA);
    private static final Color CHIP = new Color(0xF59E0B);

    private SlideRenderer() {}

    private static BufferedImage image(FinalCutSnapshot.FinalCutLine line,
            Map<String, FinalCutSnapshot.FinalCutLine> roundMessages, Map<String, byte[]> avatars, String title,
            boolean partial, int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setColor(BACKGROUND);
            g.fillRect(0, 0, width, height);

            // The layout is authored on a 1280x720 canvas and scaled as vector drawing: a 1920x1080 source is
            // rendered natively (crisp text, avatar and chips) instead of upscaling an older 720p frame.
            int designWidth = 1280;
            int designHeight = 720;
            double scaleX = width / (double) designWidth;
            double scaleY = height / (double) designHeight;
            if (scaleX != 1.0 || scaleY != 1.0) {
                g.scale(scaleX, scaleY);
            }

            Font titleFont = font(Font.BOLD, 26);
            Font chipFont = font(Font.BOLD, 20);


            Font smallFont = font(Font.PLAIN, 18);

            g.setFont(titleFont);
            g.setColor(MUTED);
            g.drawString(clip(title, 46), 170, 56);

            // "AI 模拟" chip, top-left.
            g.setColor(CHIP);
            g.fillRoundRect(48, 32, 104, 38, 19, 19);
            g.setColor(new Color(0x111827));
            g.setFont(chipFont);
            g.drawString("AI 模拟", 66, 58);

            // Completion chip, top-right.
            String kindText = partial ? "未完成演练 · 仅本人可看" : "完整演练";
            g.setFont(smallFont);
            int kindWidth = g.getFontMetrics().stringWidth(kindText);
            g.setColor(CARD);
            g.fillRoundRect(designWidth - kindWidth - 66, 32, kindWidth + 28, 36, 18, 18);
            g.setColor(partial ? CHIP : ACCENT);
            g.drawString(kindText, designWidth - kindWidth - 52, 56);

            if (line.roundNo() > 0) {
                String round = "\u7b2c " + line.roundNo() + " \u8f6e";
                g.setFont(smallFont);
                g.setColor(MUTED);
                g.drawString(round, (designWidth - g.getFontMetrics().stringWidth(round)) / 2, 114);
            }

            var left = roundMessages.get("SCAMMER");
            var right = roundMessages.get("VICTIM");
            if (left != null) drawMessage(g, left, avatars, SCAMMER, 66, left == line);
            if (right != null) drawMessage(g, right, avatars, VICTIM, 674, right == line);

            g.setFont(smallFont);
            g.setColor(MUTED);
            String footer = "本视频由 AI 模拟生成，仅用于反诈教学，不包含真实个人信息";
            g.drawString(footer, 48, designHeight - 44);
            String site = "知御情景 · 反诈演练";
            g.drawString(site, designWidth - g.getFontMetrics().stringWidth(site) - 48, designHeight - 44);

            return image;
        } finally {
            g.dispose();
        }
    }

    static byte[] png(FinalCutSnapshot.FinalCutLine line,
            Map<String, FinalCutSnapshot.FinalCutLine> roundMessages, Map<String, byte[]> avatars, String title, boolean partial,
            int width, int height) {
        try {
            var out = new ByteArrayOutputStream();
            if (!ImageIO.write(image(line, roundMessages, avatars, title, partial, width, height), "png", out)) {
                throw new IOException("PNG writer unavailable");
            }
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("still frame encoding failed", ex);
        }
    }

    private static void drawAvatar(Graphics2D g, byte[] avatar, String name, Color ring, int x, int y, int size) {
        g.setColor(new Color(0x0B1220));
        g.fillOval(x, y, size, size);
        if (avatar != null && avatar.length > 0) {
            try {
                var image = ImageIO.read(new ByteArrayInputStream(avatar));
                if (image != null) {
                    var old = g.getClip();
                    g.setClip(new Ellipse2D.Double(x, y, size, size));
                    double scale = Math.max(size / (double) image.getWidth(), size / (double) image.getHeight());
                    int w = (int) Math.round(image.getWidth() * scale);
                    int h = (int) Math.round(image.getHeight() * scale);
                    g.drawImage(image, x + (size - w) / 2, y + (size - h) / 2, w, h, null);
                    g.setClip(old);
                }
            } catch (IOException ignored) {
                // Fall through to the initial-letter placeholder.
            }
        } else {
            String initial = name == null || name.isBlank() ? "?" : clip(name, 1);
            g.setFont(font(Font.BOLD, Math.max(12, size * 5 / 12)));
            g.setColor(ring);
            int w = g.getFontMetrics().stringWidth(initial);
            g.drawString(initial, x + (size - w) / 2, y + (size + g.getFontMetrics().getAscent() - g.getFontMetrics().getDescent()) / 2);
        }
        g.setColor(ring);
        g.setStroke(new BasicStroke(6f));
        g.drawOval(x, y, size, size);
    }

    private static List<String> wrap(Graphics2D g, Font font, String text, int maxWidth) {
        g.setFont(font);
        FontMetrics metrics = g.getFontMetrics();
        List<String> lines = new ArrayList<>();
        for (String paragraph : text.split("\n", -1)) {
            StringBuilder current = new StringBuilder();
            for (int offset = 0; offset < paragraph.length(); ) {
                int codePoint = paragraph.codePointAt(offset);
                String character = new String(Character.toChars(codePoint));
                if (metrics.stringWidth(current + character) > maxWidth && current.length() > 0) {
                    lines.add(current.toString());
                    current.setLength(0);
                }
                current.append(character);
                offset += Character.charCount(codePoint);
            }
            lines.add(current.toString());
        }
        return lines;
    }

    private static void drawMessage(Graphics2D g, FinalCutSnapshot.FinalCutLine line, Map<String, byte[]> avatars,
            Color color, int x, boolean active) {
        int bubbleWidth = 540;
        int bubbleHeight = 292;
        int boxTop = 342;
        int avatarSize = 132;
        int centerX = x + bubbleWidth / 2;
        String role = "SCAMMER".equals(line.speaker()) ? "\u9a97\u5b50" : "\u53d7\u5bb3\u8005";
        String label = role + "  " + clip(line.speakerName(), 12);
        byte[] avatar = line.avatarRef() == null ? null : avatars.get(line.avatarRef());
        drawAvatar(g, avatar, line.speakerName(), active ? color : MUTED, centerX - avatarSize / 2, 154, avatarSize);

        g.setFont(font(Font.BOLD, 20));
        g.setColor(color);
        g.drawString(label, centerX - g.getFontMetrics().stringWidth(label) / 2, 321);

        g.setColor(CARD);
        g.fillRoundRect(x, boxTop, bubbleWidth, bubbleHeight, 28, 28);
        if (active) {
            g.setColor(color);
            g.fillRoundRect(centerX - 22, boxTop + 12, 44, 3, 3, 3);
        }

        List<String> wrapped = fitDialogue(g, line.text(), bubbleWidth - 48, bubbleHeight - 41);
        FontMetrics metrics = g.getFontMetrics();
        g.setColor(TEXT);
        int baseline = boxTop + 21 + metrics.getAscent();
        for (String row : wrapped) {
            g.drawString(row, x + 24, baseline);
            baseline += metrics.getHeight() + 5;
        }
    }

    static List<String> fitDialogue(Graphics2D g, String text, int width, int height) {
        for (int size = 34; size >= 10; size -= 2) {
            Font candidate = font(Font.PLAIN, size);
            List<String> lines = wrap(g, candidate, text, width);
            FontMetrics metrics = g.getFontMetrics();
            if (lines.size() * (metrics.getHeight() + 5) <= height
                    && lines.stream().allMatch(row -> metrics.stringWidth(row) <= width)) return lines;
        }
        // Never publish a frame with silently truncated dialogue.
        throw new VideoException("DIALOGUE_LAYOUT_OVERFLOW");
    }


    private static String clip(String value, int max) {
        if (value == null) return "";
        return value.codePointCount(0, value.length()) <= max ? value
                : value.substring(0, value.offsetByCodePoints(0, max));
    }

    private static Font font(int style, int size) {
        Font font = new Font("Microsoft YaHei", style, size);
        if (!"Microsoft YaHei".equals(font.getFamily())) font = new Font("SansSerif", style, size);
        return font;
    }
}
