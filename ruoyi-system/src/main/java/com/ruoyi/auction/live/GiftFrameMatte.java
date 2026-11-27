package com.ruoyi.auction.live;

/** Keys common gift export mattes. Only connected background can lose opacity. */
final class GiftFrameMatte {
    private enum Tone { LIGHT, DARK, GREEN }

    private GiftFrameMatte() {}

    static boolean hasAlpha(byte[] rgba) {
        for (int i = 3; i < rgba.length; i += 4) {
            if ((rgba[i] & 255) < 255) return true;
        }
        return false;
    }

    static boolean matches(byte[] rgba, int width, int height) {
        return detect(rgba, width, height) != null;
    }

    static boolean apply(byte[] rgba, int width, int height) {
        Matte matte = detect(rgba, width, height);
        if (matte == null) return false;
        // Opaque pixels are barriers. A light reflection enclosed by a coloured
        // heart or a white stroke within a gold outline keeps its original RGBA.
        int count = width * height;
        byte[] opacity = new byte[count];
        int[] queue = new int[count];
        int used = 0;
        for (int p = 0; p < count; p++) {
            int i = p * 4;
            int alpha = p < width * matte.top ? 0 : matte.opacity(rgba[i] & 255, rgba[i+1] & 255, rgba[i+2] & 255);
            opacity[p] = (byte)alpha;
            if (p < width || p >= count - width || p % width == 0 || p % width == width-1) {
                used = enqueue(p, opacity, queue, used, rgba);
            }
        }
        for (int index = 0; index < used; index++) {
            int p = queue[index], x = p % width;
            if (x > 0) used = enqueue(p-1, opacity, queue, used, rgba);
            if (x+1 < width) used = enqueue(p+1, opacity, queue, used, rgba);
            if (p >= width) used = enqueue(p-width, opacity, queue, used, rgba);
            if (p+width < count) used = enqueue(p+width, opacity, queue, used, rgba);
        }
        return used > 0;
    }

    private static int enqueue(int p, byte[] opacity, int[] queue, int used, byte[] rgba) {
        if ((opacity[p] & 255) == 255) return used;
        rgba[4*p+3] = opacity[p];
        opacity[p] = (byte)255;
        queue[used] = p;
        return used + 1;
    }

    private static final class Matte {
        final Tone tone;
        final int top;
        final int backgroundLow;

        Matte(Tone tone, int top, int backgroundLow) {
            this.tone = tone;
            this.top = top;
            this.backgroundLow = backgroundLow;
        }

        int opacity(int r, int g, int b) {
            int peak = Math.max(r, Math.max(g,b));
            int chroma = peak - Math.min(r, Math.min(g,b));
            if (tone == Tone.DARK) return ramp(Math.max(peak-14, chroma-6), 38);
            if (tone == Tone.GREEN) return 255 - ramp(g-Math.max(r,b)-15, 68);
            // Light and dark checker squares share low chroma. Use their spread
            // rather than a single white key, and retain dark neutral subject details.
            return ramp(Math.max(chroma-15, backgroundLow-38-peak), 40);
        }
    }

    private static int ramp(int difference, int span) {
        return Math.max(0, Math.min(255, difference*255/span));
    }

    private static Matte detect(byte[] rgba, int width, int height) {
        if (rgba == null || width < 4 || height < 4 || (long)width*height*4 != rgba.length || hasAlpha(rgba)) return null;
        // An exported JPEG thumbnail can have a narrow, solid black trim at the top.
        int top = 0;
        while (top < height / 32 && blackLine(rgba, width, top)) top++;
        if (top == height/32) top = 0;
        int light = 0, dark = 0, green = 0, samples = 0;
        int[] lightLevels = new int[256];
        int stepX = Math.max(1, width / 120), stepY = Math.max(1, height / 120);
        int bandX = Math.max(1, width/22), bandY = Math.max(1, height/22);
        for (int y = top; y < height; y += stepY) {
            for (int x = 0; x < width; x += stepX) {
                if (x >= bandX && x < width-bandX && y >= top+bandY && y < height-bandY) continue;
                int i = (y*width+x)*4;
                int r = rgba[i]&255, g = rgba[i+1]&255, b = rgba[i+2]&255;
                int peak = Math.max(r, Math.max(g,b)), low = Math.min(r, Math.min(g,b));
                if (peak-low <= 24 && low >= 105) {
                    light++;
                    lightLevels[peak]++;
                } else if (peak < 46 && peak-low < 20) {
                    dark++;
                } else if (g >= 95 && g - Math.max(r,b) >= 80) {
                    green++;
                }
                samples++;
            }
        }
        if (samples == 0) return null;
        if (light >= samples*0.82) {
            int low = percentile(lightLevels, light, 10), high = percentile(lightLevels, light, 90);
            if (high-low <= 52) return new Matte(Tone.LIGHT, top, low);
        }
        if (dark >= samples*0.94) return new Matte(Tone.DARK, 0, 0);
        if (green >= samples*0.94) return new Matte(Tone.GREEN, 0, 0);
        return null;
    }

    private static int percentile(int[] histogram, int count, int percent) {
        int cumulative = 0;
        for (int i = 0; i < histogram.length; i++) {
            cumulative += histogram[i];
            if (cumulative * 100 >= count * percent) return i;
        }
        return 255;
    }

    private static boolean blackLine(byte[] rgba, int width, int y) {
        for (int x = 0; x < width; x += Math.max(1,width/100)) {
            int i = (y*width+x)*4;
            if ((rgba[i]&255)>80 || (rgba[i+1]&255)>80 || (rgba[i+2]&255)>80) return false;
        }
        return true;
    }
}
