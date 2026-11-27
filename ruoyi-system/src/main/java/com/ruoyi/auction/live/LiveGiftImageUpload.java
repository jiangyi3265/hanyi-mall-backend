package com.ruoyi.auction.live;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.stereotype.Service;

@Service
public class LiveGiftImageUpload {
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final int MAX_PIXELS = 8_000_000;
    private final Semaphore processing = new Semaphore(1);

    public String upload(String name, InputStream stream, boolean removeBackground) throws IOException {
        String extension = extension(name);
        if (!processing.tryAcquire()) throw new ServiceException("另一张礼物图片正在处理，请稍后重试");
        Path output = null;
        try {
            byte[] source = stream.readNBytes(MAX_BYTES + 1);
            if (source.length == 0 || source.length > MAX_BYTES) throw new ServiceException("请选择5MB以内的礼物图片");
            BufferedImage image = decode(source, extension);
            output = Files.createTempFile("gift-image-", ".tmp");
            if (removeBackground && "png".equals(extension) && animatedPng(source)) {
                throw new ServiceException("此文件为动态PNG。请使用静态礼物封面，或取消自动去背景以保留原文件。");
            }
            if (removeBackground) {
                byte[] rgba = rgba(image);
                if (!GiftFrameMatte.hasAlpha(rgba)) {
                    int width = image.getWidth(), height = image.getHeight();
                    if (!GiftFrameMatte.apply(rgba, width, height)) {
                        throw new ServiceException("无法识别这张图的背景。请上传透明PNG，或取消自动去背景后重新上传。");
                    }
                    if (!ImageIO.write(argb(rgba, width, height), "png", output.toFile())) {
                        throw new IOException("无法保存透明礼物图片");
                    }
                    return LiveGiftMediaUpload.publish(output, "png", false);
                }
            }
            // Preserve existing transparency, including soft edges and indexed alpha.
            Files.write(output, source);
            return LiveGiftMediaUpload.publish(output, extension, false);
        } finally {
            try {
                if (output != null) Files.deleteIfExists(output);
            } finally {
                processing.release();
            }
        }
    }

    private static String extension(String name) {
        if (name == null || name.length() > 100 || name.matches("(?s).*[\\\\/\\p{Cntrl}].*") || !name.contains(".")) {
            throw new ServiceException("礼物图片文件名不符合要求");
        }
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if ("jpeg".equals(extension)) return "jpg";
        if (!"jpg".equals(extension) && !"png".equals(extension)) throw new ServiceException("礼物图片支持JPG或PNG");
        return extension;
    }

    private static BufferedImage decode(byte[] source, String extension) throws IOException {
        try (MemoryCacheImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(source))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new ServiceException("礼物图片格式无效");
            ImageReader reader = readers.next();
            try {
                String expected = "jpg".equals(extension) ? "JPEG" : "PNG";
                if (!expected.equalsIgnoreCase(reader.getFormatName())) throw new ServiceException("图片扩展名与文件内容不一致");
                reader.setInput(input, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width < 1 || height < 1 || width > 8192 || height > 8192 || (long) width * height > MAX_PIXELS) {
                    throw new ServiceException("请将礼物图片缩小至800万像素以内，单边不超过8192像素");
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (javax.imageio.IIOException malformed) {
            throw new ServiceException("礼物图片损坏，请重新选择文件");
        }
    }

    private static boolean animatedPng(byte[] source) {
        ByteBuffer chunks = ByteBuffer.wrap(source);
        chunks.position(8); // PNG signature
        while (chunks.remaining() >= 12) {
            long length = Integer.toUnsignedLong(chunks.getInt());
            int type = chunks.getInt();
            if (length > chunks.remaining() - 4) break;
            if (type == 0x6163544c) return true;  // acTL
            if (type == 0x49444154) break;       // IDAT
            chunks.position(chunks.position() + (int) length + 4);
        }
        return false;
    }

    private static byte[] rgba(BufferedImage image) {
        int width = image.getWidth(), height = image.getHeight();
        byte[] bytes = new byte[width * height * 4];
        int[] row = new int[width];
        int i = 0;
        for (int y = 0; y < height; y++) {
            image.getRGB(0, y, width, 1, row, 0, width);
            for (int pixel : row) {
                bytes[i++] = (byte) (pixel >>> 16);
                bytes[i++] = (byte) (pixel >>> 8);
                bytes[i++] = (byte) pixel;
                bytes[i++] = (byte) (pixel >>> 24);
            }
        }
        return bytes;
    }

    private static BufferedImage argb(byte[] rgba, int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int[] row = new int[width];
        int i = 0;
        boolean hasSubject = false;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++, i += 4) {
                int alpha = rgba[i + 3] & 255;
                hasSubject |= alpha >= 128;
                row[x] = alpha << 24 | (rgba[i] & 255) << 16 | (rgba[i + 1] & 255) << 8 | (rgba[i + 2] & 255);
            }
            image.setRGB(0, y, width, 1, row, 0, width);
        }
        if (!hasSubject) throw new ServiceException("去背景后看不到礼物主体。请上传透明PNG，或取消自动去背景后重新上传。");
        return image;
    }
}
