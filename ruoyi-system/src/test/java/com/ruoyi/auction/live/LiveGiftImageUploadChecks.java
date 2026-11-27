package com.ruoyi.auction.live;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import javax.imageio.ImageIO;
import com.ruoyi.common.config.RuoYiConfig;
import com.ruoyi.common.exception.ServiceException;

/** Exercises the gift image upload with the same input and output as the admin form. */
public class LiveGiftImageUploadChecks {
    public static void main(String[] args) throws Exception {
        LiveGiftImageUpload uploader = new LiveGiftImageUpload();
        Path root = Files.createTempDirectory("gift-cover-test");
        new RuoYiConfig().setProfile(root.toString());
        try {
            BufferedImage input = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < 64; y++) {
                for (int x = 0; x < 64; x++) {
                    int color = (x / 8 + y / 8) % 2 == 0 ? 0xffcccccc : 0xffeeeeee;
                    if (x >= 16 && x < 48 && y >= 16 && y < 48) color = 0xffc53317;
                    input.setRGB(x, y, color);
                }
            }
            input.setRGB(32, 32, 0xffeeeeee);
            byte[] original = encode(input);
            Path result = upload(root, uploader, "cover.png", original, true);
            BufferedImage decoded = ImageIO.read(result.toFile());
            check(decoded.getRGB(1,1) >>> 24 == 0 && decoded.getRGB(9,1) >>> 24 == 0, "both checker colours removed");
            check(decoded.getRGB(32,32) == input.getRGB(32,32), "enclosed highlight kept");
            check(decoded.getRGB(20,25) == input.getRGB(20,25), "gift body preserved");
            check(Arrays.equals(original, Files.readAllBytes(upload(root, uploader, "cover.png", original, false))), "manual keep exact");
            input.setRGB(1, 1, 0x308899aa);
            byte[] transparent = encode(input);
            check(Arrays.equals(transparent, Files.readAllBytes(upload(root, uploader, "soft.png", transparent, true))), "existing alpha exact");
            rejected(uploader, "wrong.jpg", transparent);
            rejected(uploader, "cover.png", new byte[] {0, 1});
            rejected(uploader, "blank.png", encode(new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB)));
            rejected(uploader, "blue.png", solidBlue());
            System.out.println("PASS gift covers: checker removed, body and highlight intact, existing alpha and manual keep exact, blank/complex/corrupt/type mismatch blocked");
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                for (Path path : (Iterable<Path>) paths.sorted(Comparator.reverseOrder())::iterator) Files.deleteIfExists(path);
            }
        }
    }

    private static byte[] solidBlue() throws Exception {
        BufferedImage blue = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++) blue.setRGB(x, y, 0x1144cc);
        return encode(blue);
    }

    private static byte[] encode(BufferedImage image) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }

    private static Path upload(Path root, LiveGiftImageUpload uploader, String name, byte[] bytes, boolean remove) throws Exception {
        String url = uploader.upload(name, new ByteArrayInputStream(bytes), remove);
        check(url.startsWith("/profile/upload/gifts/"), "gift output folder");
        return root.resolve(url.substring("/profile/".length()));
    }

    private static void rejected(LiveGiftImageUpload uploader, String name, byte[] bytes) throws Exception {
        try { uploader.upload(name, new ByteArrayInputStream(bytes), true); }
        catch (ServiceException expected) { return; }
        throw new AssertionError("Unexpectedly accepted " + name);
    }

    private static void check(boolean success, String message) {
        if (!success) throw new AssertionError(message);
    }
}
