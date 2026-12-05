package com.campusshowcase.host;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.RuntimeShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;

import java.util.Random;
import java.util.concurrent.CompletableFuture;

/** One immutable pair of wallpaper textures for the native host. */
final class GlassScenery {
    final Bitmap clear, frosted;
    private BitmapShader clearInput, softInput;
    private final boolean rotateLandscape;
    private static String cachedPath;
    private static int cachedBackground;
    private static int cachedDetail;
    private static float cachedGray, cachedBlur, cachedBrightness;
    private static CompletableFuture<GlassScenery> cachedWallpaper;

    private GlassScenery(Bitmap clear, Bitmap frosted, boolean rotateLandscape) {
        this.clear = clear;
        this.frosted = frosted;
        this.rotateLandscape = rotateLandscape;
    }

    private static class Default {
        static final GlassScenery[] SCENES = new GlassScenery[3];
    }

    private static final int PAPER = 0xffe4f1ed;

    @android.annotation.TargetApi(33)
    void bindTextures(RuntimeShader recipient) {
        if (clearInput == null) {
            clearInput = new BitmapShader(clear, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            clearInput.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            softInput = new BitmapShader(frosted, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            softInput.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
        }
        recipient.setInputShader("clearImage", clearInput);
        recipient.setInputShader("softImage", softInput);
        recipient.setFloatUniform("softScale", (float) frosted.getWidth() / clear.getWidth(),
                (float) frosted.getHeight() / clear.getHeight());
    }

    static GlassScenery surfaceStrip(Bitmap image) {
        image.setDensity(Bitmap.DENSITY_NONE);
        return new GlassScenery(image, image, false);
    }

    static GlassScenery base(int background) {
        return base(background, 1);
    }

    static GlassScenery base(int background, int detail) {
        if (background == 0) return defaultScenery(detail);
        Bitmap solid = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        solid.setDensity(Bitmap.DENSITY_NONE);
        solid.eraseColor(PAPER);
        new Canvas(solid).drawColor(background);
        return new GlassScenery(solid, solid, false);
    }

    private static synchronized GlassScenery defaultScenery(int detail) {
        GlassScenery scene = Default.SCENES[detail];
        if (scene == null) {
            int size = blurResolution(detail);
            Bitmap clear = paintScenery(Math.max(460, size));
            scene = new GlassScenery(clear, frosted(clear, detail), true);
            Default.SCENES[detail] = scene;
        }
        return scene;
    }

    static synchronized CompletableFuture<GlassScenery> load(AppTheme theme, GlassScenery base, int background, int detail) {
        if (theme.wallpaper.isEmpty()) {
            cachedPath = null;
            cachedWallpaper = null;
            return CompletableFuture.completedFuture(base);
        }
        if (!theme.wallpaper.equals(cachedPath) || background != cachedBackground || theme.wallpaperGray != cachedGray
                || theme.wallpaperBlur != cachedBlur || theme.wallpaperBrightness != cachedBrightness || detail != cachedDetail) {
            cachedPath = theme.wallpaper;
            cachedBackground = background;
            cachedDetail = detail;
            cachedGray = theme.wallpaperGray;
            cachedBlur = theme.wallpaperBlur;
            cachedBrightness = theme.wallpaperBrightness;
            cachedWallpaper = CompletableFuture.supplyAsync(() -> wallpaper(theme, base, background, detail));
        }
        return cachedWallpaper;
    }

    private static GlassScenery wallpaper(AppTheme theme, GlassScenery base, int background, int detail) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap source = BitmapFactory.decodeFile(theme.wallpaper, options);
        if (source == null) return base;
        source.setDensity(Bitmap.DENSITY_NONE);
        Bitmap image = adjustWallpaper(source, background, theme);
        if (image != source) source.recycle();
        return new GlassScenery(image, frosted(image, detail), false);
    }

    static Bitmap adjustWallpaper(Bitmap source, int background, AppTheme theme) {
        Bitmap image = theme.wallpaperBlur > 0f ? blurSize(source) : source;
        boolean dark = AppTheme.darkBackground(background);
        if (image.hasAlpha() || dark || theme.wallpaperGray > 0 || theme.wallpaperBrightness != 1f) {
            Bitmap tinted = Bitmap.createBitmap(image.getWidth(), image.getHeight(), Bitmap.Config.ARGB_8888);
            tinted.setDensity(Bitmap.DENSITY_NONE);
            Canvas canvas = new Canvas(tinted);
            canvas.drawColor(PAPER);
            canvas.drawColor(background);
            ColorMatrix color = new ColorMatrix();
            color.setSaturation(1f - theme.wallpaperGray);
            ColorMatrix brightness = new ColorMatrix();
            brightness.setScale(theme.wallpaperBrightness, theme.wallpaperBrightness, theme.wallpaperBrightness, 1f);
            color.postConcat(brightness);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            paint.setColorFilter(new ColorMatrixColorFilter(color));
            canvas.drawBitmap(image, null, new Rect(0, 0, image.getWidth(), image.getHeight()), paint);
            if (dark) canvas.drawColor(0x990c0f16);
            tinted.setHasAlpha(false);
            if (image != source) image.recycle();
            image = tinted;
        }
        if (theme.wallpaperBlur <= 0f) return image;
        Bitmap result = blur(image, Math.max(1, Math.round(theme.wallpaperBlur * 24)));
        if (image != source) image.recycle();
        return result;
    }

    static Bitmap blurSize(Bitmap image) {
        return fitInside(image, 460);
    }

    private static int blurResolution(int detail) {
        return switch (detail) {
            case 0 -> 320;
            case 2 -> 720;
            default -> 460;
        };
    }

    private static Bitmap frosted(Bitmap image, int detail) {
        Bitmap sample = fitInside(image, blurResolution(detail));
        int size = Math.max(sample.getWidth(), sample.getHeight());
        int reference = Math.min(460, Math.max(image.getWidth(), image.getHeight()));
        // A succession of box filters approximates a Gaussian without imprinting a square kernel.
        Bitmap result = blur(sample, Math.max(1, Math.round(3f * size / reference)), 3);
        if (sample != image) sample.recycle();
        return result;
    }

    private static Bitmap fitInside(Bitmap image, int size) {
        int w = image.getWidth(), h = image.getHeight();
        float scale = Math.min(1f, (float) size / Math.max(w, h));
        return Bitmap.createScaledBitmap(image, Math.max(1, Math.round(w * scale)),
                Math.max(1, Math.round(h * scale)), true);
    }

    void centerCrop(Matrix matrix, int w, int h) {
        int iw = clear.getWidth(), ih = clear.getHeight();
        matrix.reset();
        if (rotateLandscape && w > h) {
            matrix.setRotate(90);
            matrix.postTranslate(ih, 0);
            iw = clear.getHeight();
            ih = clear.getWidth();
        }
        float scale = Math.max((float) w / iw, (float) h / ih);
        matrix.postScale(scale, scale);
        matrix.postTranslate((w - iw * scale) / 2, (h - ih * scale) / 2);
    }

    private static Bitmap paintScenery(int size) {
        int width = Math.round(224f * size / 460f);
        Bitmap image = Bitmap.createBitmap(width, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(image);
        canvas.scale(width / 224f, size / 460f);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        paint.setShader(new LinearGradient(0, 0, 172, 460,
                new int[] {0xffdeeced, 0xffc9dfdc, 0xffe0eff5, 0xffc6ddcf},
                new float[] {0, .30f, .64f, 1}, Shader.TileMode.CLAMP));
        canvas.drawPaint(paint);

        // Out-of-focus sky, foliage and reflected light on the edges of the chat canvas.
        light(canvas, paint, 46, 7, 85, 54, -24, 0xcfb9def8);
        light(canvas, paint, 111, 0, 76, 20, -52, 0x888eb987);
        light(canvas, paint, 207, 52, 68, 34, -30, 0xb691bd72);
        light(canvas, paint, 23, 120, 82, 31, -43, 0xa6acd4bf);
        light(canvas, paint, 107, 153, 108, 59, -29, 0xb2e9f6ff);
        light(canvas, paint, 218, 156, 69, 25, -52, 0xaeb3cd8f);
        light(canvas, paint, 42, 272, 84, 48, -42, 0x9ab5dbe5);
        light(canvas, paint, 170, 322, 83, 38, -48, 0xaef2f7e6);
        light(canvas, paint, 220, 419, 71, 47, -62, 0xba8ab382);
        light(canvas, paint, 36, 432, 57, 25, -46, 0xa7a5c7a3);

        Random varied = new Random(245);
        foliage(canvas, paint, varied, 191, 56);
        foliage(canvas, paint, varied, 238, 149);
        foliage(canvas, paint, varied, -13, 312);
        foliage(canvas, paint, varied, 207, 406);
        for (int i = 0; i < 34; i++) {
            float radius = 4 + varied.nextFloat() * 16;
            light(canvas, paint, varied.nextFloat() * 224, varied.nextFloat() * 460,
                    radius, radius, 0, 0x50ffffff);
        }

        Path fold = new Path();
        fold.moveTo(64, 59);
        fold.cubicTo(125, 52, 133, 25, 151, -4);
        fold.cubicTo(142, 32, 125, 54, 88, 61);
        fold.close();
        paint.setShader(new LinearGradient(64, 58, 153, 0,
                new int[] {0x00ffffff, 0x93ffffff, 0x43e1ffe5, 0x00ffffff},
                null, Shader.TileMode.CLAMP));
        canvas.drawPath(fold, paint);
        image.setDensity(Bitmap.DENSITY_NONE);
        return image;
    }

    private static void foliage(Canvas canvas, Paint paint, Random varied, float x, float y) {
        int[] colors = {0x5f94b879, 0x65a9ce88, 0x6bc6da8f, 0x78ecf5d9};
        for (int i = 0; i < 16; i++) {
            float dx = varied.nextFloat() * 54 - 27;
            float dy = varied.nextFloat() * 32 - 16;
            light(canvas, paint, x + dx, y + dy - .64f * dx,
                    9 + varied.nextFloat() * 17, 4 + varied.nextFloat() * 9,
                    -22 - varied.nextFloat() * 46, colors[i % colors.length]);
        }
    }

    private static void light(Canvas canvas, Paint paint, float x, float y, float rx, float ry,
                              float angle, int color) {
        int save = canvas.save();
        canvas.translate(x, y);
        canvas.rotate(angle);
        canvas.scale(rx, ry);
        int faded = (color & 0x00ffffff) | ((Color.alpha(color) / 2) << 24);
        paint.setShader(new RadialGradient(0, 0, 1,
                new int[] {color, faded, color & 0x00ffffff},
                new float[] {0, .52f, 1}, Shader.TileMode.CLAMP));
        canvas.drawCircle(0, 0, 1, paint);
        canvas.restoreToCount(save);
    }

    // LiquidGlassView's separable sliding box blur. Transposing each pass lets both use rows.
    private static Bitmap blur(Bitmap source, int radius) {
        return blur(source, radius, 1);
    }

    private static Bitmap blur(Bitmap source, int radius, int passes) {
        int width = source.getWidth();
        int height = source.getHeight();
        int[] pixels = new int[width * height];
        int[] scratch = new int[pixels.length];
        source.getPixels(pixels, 0, width, 0, 0, width, height);
        for (int pass = 0; pass < passes; pass++) {
            blurRows(pixels, scratch, width, height, radius);
            blurRows(scratch, pixels, height, width, radius);
        }
        Bitmap image = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
        image.setDensity(Bitmap.DENSITY_NONE);
        return image;
    }

    private static void blurRows(int[] src, int[] dst, int width, int height, int radius) {
        int samples = radius * 2 + 1;
        int rounding = samples / 2;
        for (int y = 0; y < height; y++) {
            int start = y * width;
            int red = 0, green = 0, blue = 0;
            for (int k = -radius; k <= radius; k++) {
                int pixel = src[start + Math.max(0, Math.min(width - 1, k))];
                red += Color.red(pixel);
                green += Color.green(pixel);
                blue += Color.blue(pixel);
            }
            for (int x = 0; x < width; x++) {
                dst[x * height + y] = Color.rgb((red + rounding) / samples,
                        (green + rounding) / samples, (blue + rounding) / samples);
                int remove = src[start + Math.max(0, x - radius)];
                int add = src[start + Math.min(width - 1, x + radius + 1)];
                red += Color.red(add) - Color.red(remove);
                green += Color.green(add) - Color.green(remove);
                blue += Color.blue(add) - Color.blue(remove);
            }
        }
    }
}
