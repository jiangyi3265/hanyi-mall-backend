package com.ruoyi.auction.live;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.concurrent.Semaphore;
import com.ruoyi.common.config.RuoYiConfig;
import com.ruoyi.common.exception.ServiceException;
import org.springframework.web.multipart.MultipartFile;

/** Uses local fixtures and an isolated temporary upload directory only. */
public class LiveGiftMediaUploadChecks {
    public static void main(String[] args) throws Exception {
        if (args.length < 4) throw new IllegalArgumentException("ffmpeg executable, HEVC MP4, GIF and WebP fixture paths required");
        Path profile = Files.createTempDirectory("gift-upload-check-");
        new RuoYiConfig().setProfile(profile.toString());
        LiveGiftMediaUpload uploader = new LiveGiftMediaUpload();
        uploader.ffmpeg = args[0];
        byte[] video = Files.readAllBytes(Paths.get(args[1]));
        try {
            rejected(() -> uploader.upload(new Upload("wrong.gif", video)));
            rejected(() -> uploader.upload(new Upload("wrong.webp", video)));
            rejected(() -> uploader.upload(new Upload("../../escape.mp4", video)));
            rejected(() -> uploader.upload(new Upload("bad\nname.mp4", video)));
            rejected(() -> uploader.upload(new Upload("wrong.mp4", new byte[32])));
            rejected(() -> uploader.upload(new Upload("too-large.mp4", new byte[LiveGiftMediaUpload.MAX_BYTES + 1])));
            byte[] corrupt = new byte[32];
            System.arraycopy("ftyp".getBytes(StandardCharsets.US_ASCII), 0, corrupt, 4, 4);
            rejected(() -> uploader.upload(new Upload("corrupt.mp4", corrupt)));
            byte[] oversizedFrame = java.util.Base64.getDecoder().decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7");
            int descriptor = new String(oversizedFrame, StandardCharsets.ISO_8859_1).indexOf(',');
            check(descriptor >= 13, "GIF fixture has an image descriptor");
            Arrays.fill(oversizedFrame, descriptor + 5, descriptor + 9, (byte) 255);
            rejected(() -> uploader.upload(new Upload("oversized-frame.gif", oversizedFrame)));
            check(fileCount(profile) == 0, "failed conversions must not publish a file");

            for (int index = 2; index < 4; index++) {
                Path input = Paths.get(args[index]);
                byte[] original = Files.readAllBytes(input);
                String url = uploader.upload(new Upload(input.getFileName().toString(), original));
                Path saved = resolve(profile, url);
                check(Arrays.equals(Files.readAllBytes(saved), original), "GIF/WebP animation must be preserved");
            }
            String result = uploader.upload(new Upload("mobile-hevc.mp4", video));
            Path saved = resolve(profile, result);
            String boxes = new String(Files.readAllBytes(saved), StandardCharsets.ISO_8859_1);
            check(boxes.contains("avc1"), "output must contain H.264 video");
            check(!boxes.contains("hvc1") && !boxes.contains("hev1"), "HEVC must be converted");
            check(!boxes.contains("mp4a"), "gift video output must have no AAC track");
            check(boxes.indexOf("moov") < boxes.indexOf("mdat"), "MP4 must use fast start");

            String teaching = uploader.uploadPresentation(new Upload("teaching-hevc.mp4", video));
            check(teaching.startsWith("/profile/upload/presentations/"), "teaching video uses its own public path");
            Path teachingFile=profile.resolve(teaching.substring("/profile/".length())).normalize();
            String teachingBoxes=new String(Files.readAllBytes(teachingFile),StandardCharsets.ISO_8859_1);
            check(teachingBoxes.contains("avc1")&&!teachingBoxes.contains("hvc1")&&!teachingBoxes.contains("hev1"),"teaching video is H.264");
            if(new String(video,StandardCharsets.ISO_8859_1).contains("mp4a"))check(teachingBoxes.contains("mp4a"),"teaching video retains AAC audio");
            check(teachingBoxes.indexOf("moov")<teachingBoxes.indexOf("mdat"),"teaching MP4 has fast start");
            rejected(()->uploader.uploadPresentation(new Upload("teaching.gif",Files.readAllBytes(Paths.get(args[2])))));

            rejected(() -> uploader.upload(new Upload("gift.mp4", video), "unknown"));
            rejected(() -> uploader.upload(new Upload("gift.mp4", video), "alpha"));
            if (args.length > 4) {
                Path fixtures = Paths.get(args[4]);
                for (String mode : Arrays.asList("black", "white", "green", "alpha")) {
                    String name = mode + ("alpha".equals(mode) ? ".webm" : ".mp4");
                    String url = uploader.upload(new Upload(name, Files.readAllBytes(fixtures.resolve(name))), mode);
                    check(url.endsWith(".webp"), "transparent animation must be a WebP image");
                    byte[] output = Files.readAllBytes(resolve(profile, url));
                    LiveGiftMediaUpload.validateHeader(output, "webp");
                    Files.write(fixtures.resolve(mode + "-result.webp"), output);
                }
            }

            java.lang.reflect.Field gate = LiveGiftMediaUpload.class.getDeclaredField("conversion");
            gate.setAccessible(true);
            Semaphore permit = (Semaphore) gate.get(uploader);
            permit.acquire();
            try { rejected(() -> uploader.upload(new Upload("busy.mp4", video))); }
            finally { permit.release(); }
            long files = fileCount(profile);
            uploader.ffmpeg = profile.resolve("missing-ffmpeg").toString();
            rejected(() -> uploader.upload(new Upload("unavailable.mp4", video)));
            check(fileCount(profile) == files, "missing transcoder must leave no published original");
            check(permit.availablePermits() == 1, "conversion slot must be released after failure");
            System.out.println("PASS media upload: wrong types/paths/oversize/corrupt media rejected, GIF and WebP preserved, gifts become silent H.264, teaching H.264 retains source audio, faststart, one conversion at a time, failure cleanup");
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(profile)) {
                for (Path path : (Iterable<Path>) paths.sorted(java.util.Comparator.reverseOrder())::iterator) Files.deleteIfExists(path);
            }
        }
    }

    private static Path resolve(Path profile, String url) {
        check(url.startsWith("/profile/upload/gifts/"), "public URL prefix");
        Path saved = profile.resolve(url.substring("/profile/".length())).normalize();
        check(saved.startsWith(profile), "published file stays in upload root");
        return saved;
    }

    private static long fileCount(Path directory) throws Exception {
        try (java.util.stream.Stream<Path> paths = Files.walk(directory)) { return paths.filter(Files::isRegularFile).count(); }
    }

    private interface Work { void run() throws Exception; }
    private static void rejected(Work work) throws Exception {
        try { work.run(); } catch (ServiceException | java.io.IOException expected) { return; }
        throw new AssertionError("Invalid upload unexpectedly succeeded");
    }

    private static void check(boolean passed, String message) { if (!passed) throw new AssertionError(message); }

    private static class Upload implements MultipartFile {
        private final String name;
        private final byte[] bytes;
        Upload(String name, byte[] bytes) { this.name = name; this.bytes = bytes; }
        public String getName() { return "file"; }
        public String getOriginalFilename() { return name; }
        public String getContentType() { return "application/octet-stream"; }
        public boolean isEmpty() { return bytes.length == 0; }
        public long getSize() { return bytes.length; }
        public byte[] getBytes() { return bytes; }
        public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
        public void transferTo(File file) throws java.io.IOException { Files.write(file.toPath(), bytes); }
    }
}
