package com.ruoyi.auction.live;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import com.ruoyi.common.config.RuoYiConfig;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/** Gift uploads are converted before their URL is returned to the editor. */
@Service
public class LiveGiftMediaUpload {
    static final int MAX_BYTES = 20 * 1024 * 1024;
    private final Semaphore conversion = new Semaphore(1);

    @Value("${auction.live.media.ffmpeg:/usr/local/bin/ffmpeg}")
    String ffmpeg = "/usr/local/bin/ffmpeg";

    public String upload(MultipartFile file) throws IOException { return upload(file, false, "auto"); }

    public String upload(MultipartFile file, String background) throws IOException { return upload(file, false, background); }

    public String uploadPresentation(MultipartFile file) throws IOException { return upload(file, true, "keep"); }

    private String upload(MultipartFile file, boolean presentation, String background) throws IOException {
        if (!Arrays.asList("auto", "keep", "black", "white", "green", "alpha").contains(background))
            throw new ServiceException("不支持的礼物背景处理方式");
        if (file == null || file.isEmpty() || file.getSize() > MAX_BYTES)
            throw new ServiceException("请选择20MB以内的媒体文件");
        String name = file.getOriginalFilename();
        if (name == null || name.length() > 100 || name.matches("(?s).*[\\\\/\\p{Cntrl}].*"))
            throw new ServiceException("媒体文件名不符合要求");
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (!Arrays.asList("mp4", "webm", "gif", "webp").contains(extension))
            throw new ServiceException("媒体仅支持MP4、WebM、GIF或WebP");
        if (presentation && !Arrays.asList("mp4", "webm").contains(extension))
            throw new ServiceException("讲解视频仅支持MP4或WebM");
        if (!"keep".equals(background) && !"auto".equals(background) && !Arrays.asList("mp4", "webm", "gif").contains(extension))
            throw new ServiceException("透明WebP可直接保留原图；去底请上传MP4、WebM或GIF");
        if ("alpha".equals(background) && !"webm".equals(extension))
            throw new ServiceException("保留视频透明通道请上传VP9透明WebM");
        byte[] bytes;
        try (InputStream input = file.getInputStream()) {
            bytes = input.readNBytes(MAX_BYTES + 1);
        }
        if (bytes.length == 0 || bytes.length > MAX_BYTES)
            throw new ServiceException("请选择20MB以内的媒体文件");
        validateHeader(bytes, extension);
        if (!conversion.tryAcquire()) throw new ServiceException("另一个媒体文件正在处理，请稍后重试");
        Path work = null;
        try {
            // The original file never enters the publicly served profile directory.
            work = Files.createTempDirectory("hanyi-gift-media-");
            Path source = work.resolve("source." + extension);
            Files.write(source, bytes);
            Path result = source;
            boolean automatic = "auto".equals(background);
            Path transparent = work.resolve("transparent.webp");
            if (automatic && !"webp".equals(extension) && autoMatte(source, transparent, extension, bytes)) {
                result = transparent;
                extension = "webp";
            } else if (!automatic && !"keep".equals(background)) {
                result = work.resolve("transparent.webp");
                convertTransparent(source, result, extension, background);
                extension = "webp";
            } else if ("mp4".equals(extension) || "webm".equals(extension)) {
                result = work.resolve("compatible.mp4");
                convert(source, result, extension, presentation);
                extension = "mp4";
            }
            return publish(result, extension, presentation);
        } finally {
            try {
                if (work != null) {
                    try (java.util.stream.Stream<Path> paths = Files.list(work)) {
                        for (Path path : (Iterable<Path>) paths::iterator) Files.deleteIfExists(path);
                    } finally {
                        Files.deleteIfExists(work);
                    }
                }
            } finally {
                conversion.release();
            }
        }
    }

    private void convert(Path source, Path target, String extension, boolean presentation) throws IOException {
        // A fixed demuxer and disabled external references prevent uploaded playlists
        // from reaching URLs or arbitrary local paths. No shell interprets arguments.
        List<String> command = new java.util.ArrayList<>(Arrays.asList(ffmpeg, "-hide_banner", "-loglevel", "error",
                "-nostdin", "-y", "-xerror", "-max_alloc", "67108864", "-threads", "1", "-protocol_whitelist", "file,pipe",
                "-f", "mp4".equals(extension) ? "mov" : "matroska"));
        if ("mp4".equals(extension)) command.addAll(Arrays.asList("-enable_drefs", "0", "-use_absolute_path", "0"));
        command.addAll(Arrays.asList("-i", source.toString(), "-map", "0:v:0"));
        command.addAll(presentation ? Arrays.asList("-map", "0:a:0?", "-c:a", "aac", "-b:a", "128k", "-ac", "2") : Arrays.asList("-an"));
        command.addAll(Arrays.asList("-sn", "-dn",
                "-vf", "scale=w='min(1280,iw)':h='min(1280,ih)':force_original_aspect_ratio=decrease:force_divisible_by=2,fps=30",
                "-c:v", "libx264", "-threads", "1", "-preset", "veryfast", "-crf", "23", "-pix_fmt", "yuv420p",
                "-profile:v", "main", "-maxrate", "4M", "-bufsize", "8M", "-movflags", "+faststart", target.toString()));
        runConversion(command, target);
    }

    private void convertTransparent(Path source, Path target, String extension, String background) throws IOException {
        List<String> command = new java.util.ArrayList<>(Arrays.asList(ffmpeg, "-hide_banner", "-loglevel", "error",
                "-nostdin", "-y", "-xerror", "-max_alloc", "67108864", "-threads", "1", "-protocol_whitelist", "file,pipe",
                "-f", "mp4".equals(extension) ? "mov" : "webm".equals(extension) ? "matroska" : "gif"));
        if ("mp4".equals(extension)) command.addAll(Arrays.asList("-enable_drefs", "0", "-use_absolute_path", "0"));
        // libvpx decodes VP9's separate alpha plane; the native decoder drops it.
        if ("alpha".equals(background)) command.addAll(Arrays.asList("-c:v", "libvpx-vp9"));
        String color = "black".equals(background) ? "0x000000" : "white".equals(background) ? "0xffffff" : "0x00ff00";
        String filter = "format=rgba" + ("alpha".equals(background) ? "" : ",colorkey=" + color + ":0.12:0.04")
                + ",scale=w='min(640,iw)':h='min(640,ih)':force_original_aspect_ratio=decrease,fps=20";
        command.addAll(Arrays.asList("-i", source.toString(), "-map", "0:v:0", "-an", "-sn", "-dn", "-t", "15",
                "-vf", filter + ",format=bgra", "-c:v", "libwebp_anim", "-threads", "1", "-lossless", "1", "-q:v", "85",
                "-loop", "0", target.toString()));
        runConversion(command, target);
    }

    private static final int AUTO_SIDE = 384;
    private static final int AUTO_FPS = 15;
    private static final int AUTO_FRAMES = AUTO_FPS * 15;

    // PAM stores an RGBA frame and its dimensions together. Process one frame
    // in memory at a time, inside the private, size-limited conversion directory.
    private boolean autoMatte(Path source, Path target, String extension, byte[] original) throws IOException {
        String demuxer = "mp4".equals(extension) ? "mov" : "webm".equals(extension) ? "matroska" : "gif";
        List<String> decode = new java.util.ArrayList<>(Arrays.asList(ffmpeg, "-hide_banner", "-loglevel", "error",
                "-nostdin", "-y", "-xerror", "-max_alloc", "67108864", "-threads", "1", "-protocol_whitelist", "file,pipe", "-f", demuxer));
        if ("mp4".equals(extension)) decode.addAll(Arrays.asList("-enable_drefs", "0", "-use_absolute_path", "0"));
        if ("webm".equals(extension)) {
            String header = new String(original, 0, Math.min(original.length, 16384), StandardCharsets.ISO_8859_1);
            if (header.contains("V_VP9")) decode.addAll(Arrays.asList("-c:v", "libvpx-vp9"));
            else if (header.contains("V_VP8")) decode.addAll(Arrays.asList("-c:v", "libvpx"));
        }
        Path frames = source.resolveSibling("frames.pam");
        String scale = "scale=w='min(" + AUTO_SIDE + ",iw)':h='min(" + AUTO_SIDE
                + ",ih)':force_original_aspect_ratio=decrease,fps=" + AUTO_FPS + ":round=up";
        decode.addAll(Arrays.asList("-i", source.toString(), "-map", "0:v:0", "-an", "-sn", "-dn",
                "-t", "15", "-frames:v", Integer.toString(AUTO_FRAMES), "-vf", scale, "-threads", "1", "-c:v", "pam",
                "-pix_fmt", "rgba", "-f", "image2pipe", frames.toString()));
        runConversion(decode, frames, (AUTO_SIDE * AUTO_SIDE * 4L + 256) * AUTO_FRAMES);
        if (!prepareFrames(frames, extension)) return false;
        runConversion(Arrays.asList(ffmpeg, "-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-xerror",
                "-threads", "1", "-protocol_whitelist", "file,pipe", "-f", "image2pipe", "-framerate", String.valueOf(AUTO_FPS),
                "-c:v", "pam", "-i", frames.toString(), "-an", "-sn", "-dn", "-c:v", "libwebp_anim", "-threads", "1",
                "-quality", "88", "-loop", "0", target.toString()), target);
        return true;
    }

    private static boolean prepareFrames(Path path, String extension) throws IOException {
        try (RandomAccessFile frames = new RandomAccessFile(path.toFile(), "rw")) {
            if (!"P7".equals(frames.readLine())) throw new IOException("Invalid decoded gift frame");
            int width = 0, height = 0;
            String line;
            while ((line = frames.readLine()) != null && !"ENDHDR".equals(line)) {
                if (frames.getFilePointer() > 256) throw new IOException("Invalid decoded gift frame header");
                if (line.startsWith("WIDTH ")) width = Integer.parseInt(line.substring(6));
                if (line.startsWith("HEIGHT ")) height = Integer.parseInt(line.substring(7));
            }
            if (line == null || width < 1 || height < 1 || width > AUTO_SIDE || height > AUTO_SIDE)
                throw new IOException("Invalid decoded gift frame dimensions");
            int header = (int) frames.getFilePointer();
            byte[] rgba = new byte[width * height * 4];
            long stride = header + rgba.length;
            long length = frames.length();
            if (length % stride != 0 || length / stride > AUTO_FRAMES) throw new IOException("Incomplete gift animation");
            // An alpha GIF stays byte-for-byte intact. For alpha WebM, encode the
            // original decoded planes without ever running a colour key on them.
            if (!"mp4".equals(extension)) {
                for (long offset = header; offset < length; offset += stride) {
                    frames.seek(offset);
                    frames.readFully(rgba);
                    if (GiftFrameMatte.hasAlpha(rgba)) return !"gif".equals(extension);
                }
            }
            for (long offset = header; offset < length; offset += stride) {
                frames.seek(offset);
                frames.readFully(rgba);
                if (!GiftFrameMatte.apply(rgba, width, height)) return false;
                frames.seek(offset);
                frames.write(rgba);
            }
            return true;
        }
    }

    private void runConversion(List<String> command, Path target) throws IOException {
        runConversion(command, target, MAX_BYTES);
    }

    private void runConversion(List<String> command, Path target, long outputLimit) throws IOException {
        Process process;
        try {
            process = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException error) {
            throw new ServiceException("视频转换服务未就绪，请联系管理员后重试");
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        try {
            while (!process.waitFor(250, TimeUnit.MILLISECONDS)) {
                if (System.nanoTime() >= deadline)
                    throw new ServiceException("媒体处理超时，请压缩视频后重新上传");
                if (Files.exists(target) && Files.size(target) > outputLimit)
                    throw new ServiceException("转换后的媒体过大，请压缩后重新上传");
            }
            if (process.exitValue() != 0 || !Files.exists(target) || Files.size(target) == 0)
                throw new ServiceException("媒体无法解码，请重新导出视频后上传");
            if (Files.size(target) > outputLimit)
                throw new ServiceException("转换后的媒体过大，请压缩后重新上传");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new ServiceException("媒体处理已中断，请重新上传");
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                try { process.waitFor(5, TimeUnit.SECONDS); }
                catch (InterruptedException error) { Thread.currentThread().interrupt(); }
            }
        }
    }

    static String publish(Path result, String extension, boolean presentation) throws IOException {
        Path profile = Paths.get(RuoYiConfig.getProfile()).toAbsolutePath().normalize();
        Files.createDirectories(profile);
        profile = profile.toRealPath();
        String directory = (presentation ? "upload/presentations/" : "upload/gifts/") + LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy/MM/dd"));
        Path destination = profile.resolve(directory);
        Files.createDirectories(destination);
        if (!destination.toRealPath().startsWith(profile)) throw new IOException("Gift upload directory is invalid");
        String filename = UUID.randomUUID().toString().replace("-", "") + "." + extension;
        Path pending = Files.createTempFile(destination, ".gift-", ".tmp");
        try {
            Files.copy(result, pending, StandardCopyOption.REPLACE_EXISTING);
            if (Files.getFileStore(pending).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(pending, PosixFilePermissions.fromString("rw-r--r--"));
            Files.move(pending, destination.resolve(filename), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(pending);
        }
        return "/profile/" + directory + "/" + filename;
    }

    static void validateHeader(byte[] bytes, String extension) throws IOException {
        boolean valid;
        if ("mp4".equals(extension)) valid = ascii(bytes, 4, "ftyp");
        else if ("webm".equals(extension)) valid = bytes.length >= 4 && (bytes[0] & 255) == 0x1a
                && (bytes[1] & 255) == 0x45 && (bytes[2] & 255) == 0xdf && (bytes[3] & 255) == 0xa3;
        else if ("gif".equals(extension)) {
            valid = (ascii(bytes, 0, "GIF87a") || ascii(bytes, 0, "GIF89a")) && bytes.length >= 14;
            if (valid) {
                long width = (bytes[6] & 255) | (bytes[7] & 255) << 8;
                long height = (bytes[8] & 255) | (bytes[9] & 255) << 8;
                valid = width > 0 && height > 0 && width * height <= 16_000_000;
            }
            if (valid) {
                try (javax.imageio.stream.ImageInputStream input = ImageIO.createImageInputStream(new java.io.ByteArrayInputStream(bytes))) {
                    javax.imageio.ImageReader reader = ImageIO.getImageReadersByFormatName("gif").next();
                    try {
                        reader.setInput(input);
                        int frames = reader.getNumImages(true);
                        valid = frames > 0;
                        for (int frame = 0; valid && frame < frames; frame++) {
                            long width = reader.getWidth(frame), height = reader.getHeight(frame);
                            valid = width > 0 && height > 0 && width * height <= 16_000_000;
                        }
                        if (valid) valid = reader.read(0) != null;
                    } finally { reader.dispose(); }
                }
            }
        } else valid = validWebp(bytes);
        if (!valid) throw new ServiceException("媒体内容与文件类型不匹配，请重新导出后上传");
    }

    private static boolean validWebp(byte[] bytes) {
        if (bytes.length < 20 || !ascii(bytes, 0, "RIFF") || !ascii(bytes, 8, "WEBP")
                || littleEndian(bytes, 4) != bytes.length - 8) return false;
        boolean image = false;
        for (int offset = 12; offset < bytes.length;) {
            if (bytes.length - offset < 8) return false;
            long length = littleEndian(bytes, offset + 4);
            if (length > bytes.length - offset - 8) return false;
            if (ascii(bytes, offset, "VP8 ")) image |= length >= 10 && ascii(bytes, offset + 11, "\u009d\u0001\u002a");
            if (ascii(bytes, offset, "VP8L")) image |= length >= 5 && (bytes[offset + 8] & 255) == 0x2f;
            if (ascii(bytes, offset, "ANMF")) image |= length >= 24 && (ascii(bytes, offset + 24, "VP8 ")
                    || ascii(bytes, offset + 24, "VP8L") || ascii(bytes, offset + 24, "ALPH"));
            offset += 8 + (int) length + ((int) length & 1);
        }
        return image;
    }

    private static long littleEndian(byte[] bytes, int offset) {
        return (bytes[offset] & 255L) | (bytes[offset + 1] & 255L) << 8
                | (bytes[offset + 2] & 255L) << 16 | (bytes[offset + 3] & 255L) << 24;
    }

    private static boolean ascii(byte[] bytes, int offset, String value) {
        byte[] expected = value.getBytes(StandardCharsets.ISO_8859_1);
        if (offset + expected.length > bytes.length) return false;
        for (int index = 0; index < expected.length; index++)
            if (bytes[offset + index] != expected[index]) return false;
        return true;
    }
}
