package com.ruoyi.web.controller.auction;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Iterator;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.common.config.RuoYiConfig;

/** Fixed-size previews of existing public catalogue PNG uploads, also usable for older listings. */
@RestController
public class StorefrontCoverController {
    private static final int EDGE = 720;
    private static final long MAX_BYTES = 20L * 1024 * 1024;
    private static final Semaphore ENCODERS = new Semaphore(2, true);
    private static final Object[] LOCKS = new Object[32];

    static {
        for (int i = 0; i < LOCKS.length; i++) LOCKS[i] = new Object();
    }

    @Anonymous
    @GetMapping("/app/storefront-cover/{year}/{month}/{day}/{name:.+}")
    public ResponseEntity<FileSystemResource> cover(@PathVariable String year, @PathVariable String month,
            @PathVariable String day, @PathVariable String name) throws IOException {
        if (!year.matches("[0-9]{4}") || !month.matches("[0-9]{2}") || !day.matches("[0-9]{2}")
                || !name.matches("(?i)[\\p{L}\\p{N} _().（）-]{1,180}\\.png")) {
            return ResponseEntity.notFound().build();
        }
        Path uploads = Paths.get(RuoYiConfig.getUploadPath()).toRealPath();
        Path relative = Paths.get(year, month, day, name);
        Path source = uploads.resolve(relative);
        if (!Files.isRegularFile(source) || !source.toRealPath().startsWith(uploads)) return ResponseEntity.notFound().build();

        long stamp = Files.getLastModifiedTime(source).toMillis();
        long bytes = Files.size(source);
        Path chosen = source;
        if (bytes > 96 * 1024 && bytes <= MAX_BYTES) {
            Path cache = Paths.get(RuoYiConfig.getProfile(), "storefront-covers-v1").resolve(relative);
            Path key = cache.resolveSibling(name + "." + stamp + "." + bytes);
            try {
                chosen = preview(source, key);
            } catch (IOException e) {
                // A read-only/full cache directory or an unsupported PNG must not hide the product.
                chosen = source;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        MediaType type = chosen.toString().endsWith(".jpg") ? MediaType.IMAGE_JPEG : MediaType.IMAGE_PNG;
        return ResponseEntity.ok().contentType(type).lastModified(stamp)
                .cacheControl(CacheControl.maxAge(1, TimeUnit.DAYS).cachePublic()).body(new FileSystemResource(chosen));
    }

    private static Path preview(Path source, Path key) throws IOException, InterruptedException {
        Path jpeg = key.resolveSibling(key.getFileName() + ".jpg");
        Path png = key.resolveSibling(key.getFileName() + ".png");
        Path keep = key.resolveSibling(key.getFileName() + ".original");
        synchronized (LOCKS[Math.floorMod(key.hashCode(), LOCKS.length)]) {
            if (Files.isRegularFile(jpeg)) return jpeg;
            if (Files.isRegularFile(png)) return png;
            if (Files.isRegularFile(keep) || !ENCODERS.tryAcquire(1500, TimeUnit.MILLISECONDS)) return source;
            try {
                Files.createDirectories(key.getParent());
                BufferedImage scaled = scaledPng(source);
                if (scaled == null) {
                    Files.write(keep, new byte[0]);
                    return source;
                }
                boolean transparent = scaled.getColorModel().hasAlpha();
                Path temp = Files.createTempFile(key.getParent(), ".cover-", ".tmp");
                try {
                    if (!ImageIO.write(scaled, transparent ? "png" : "jpeg", temp.toFile())) return source;
                    if (Files.size(temp) >= Files.size(source)) {
                        Files.write(keep, new byte[0]);
                        return source;
                    }
                    Path result = transparent ? png : jpeg;
                    Files.move(temp, result, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    return result;
                } finally {
                    Files.deleteIfExists(temp);
                }
            } finally {
                ENCODERS.release();
            }
        }
    }

    private static BufferedImage scaledPng(Path source) throws IOException {
        // APNG's animation control chunk, if present, precedes the first image data.
        try (DataInputStream header = new DataInputStream(Files.newInputStream(source))) {
            if (header.readLong() != 0x89504e470d0a1a0aL) return null;
            for (;;) {
                int size = header.readInt(), type = header.readInt();
                if (type == 0x49444154) break;  // IDAT
                if (type == 0x6163544c || size < 0 || size > MAX_BYTES || header.skipBytes(size + 4) != size + 4) return null;
            }
        }
        try (ImageInputStream stream = ImageIO.createImageInputStream(source.toFile())) {
            Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("png");
            if (!readers.hasNext()) return null;
            ImageReader reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width < 1 || height < 1 || (long)width * height > 40_000_000 || Math.max(width, height) > 16_384) return null;
                double ratio = Math.min(1d, (double)EDGE / Math.max(width, height));
                int w = Math.max(1, (int)Math.round(width * ratio)), h = Math.max(1, (int)Math.round(height * ratio));
                int sample = Math.max(1, Math.max(width, height) / (EDGE * 2));
                ImageReadParam param = reader.getDefaultReadParam();
                param.setSourceSubsampling(sample, sample, 0, 0);
                BufferedImage input = reader.read(0, param);
                BufferedImage scaled = new BufferedImage(w, h, input.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = scaled.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    graphics.drawImage(input, 0, 0, w, h, null);
                } finally {
                    graphics.dispose();
                }
                if (!scaled.getColorModel().hasAlpha()) return scaled;
                int[] row = new int[w];
                for (int y = 0; y < h; y++) {
                    scaled.getRGB(0, y, w, 1, row, 0, w);
                    for (int pixel : row) if ((pixel >>> 24) != 255) return scaled;
                }
                BufferedImage opaque = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                opaque.getRaster().setRect(scaled.getRaster().createChild(0, 0, w, h, 0, 0, new int[] {0, 1, 2}));
                return opaque;
            } finally {
                reader.dispose();
            }
        }
    }
}
