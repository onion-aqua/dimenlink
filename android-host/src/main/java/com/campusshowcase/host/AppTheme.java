package com.campusshowcase.host;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

public final class AppTheme {
    static final int NIGHT_BASE = 0xff191c23, NIGHT_PANEL = 0xff444955, NIGHT_TEXT = 0xfff2f3f6;

    static int resolvedBackground(Context context, int value) {
        boolean night = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (value == 0) return night ? NIGHT_BASE : 0;
        if (Color.alpha(value) == 255) return value;
        int under = night ? NIGHT_BASE : 0xffe4f1ed;
        float alpha = Color.alpha(value) / 255f;
        return Color.rgb(Math.round(Color.red(value) * alpha + Color.red(under) * (1 - alpha)),
                Math.round(Color.green(value) * alpha + Color.green(under) * (1 - alpha)),
                Math.round(Color.blue(value) * alpha + Color.blue(under) * (1 - alpha)));
    }

    static boolean darkBackground(int resolved) {
        return resolved != 0 && Color.luminance(resolved) < .18f;
    }
    private static final int WALLPAPER_EDGE = 2048;
    static final int UI_MIN_PERCENT = 90, UI_MAX_PERCENT = 115;
    static final int FROST_MAX_TRANSPARENCY = 80;
    static final int WALLPAPER_MIN_BRIGHTNESS = 50, WALLPAPER_MAX_BRIGHTNESS = 150;
    static final float SETTINGS_GLASS_DEFAULT_TRANSPARENCY = .60f;
    static final float SETTINGS_GLASS_DEFAULT_BLUR = .85f;

    public final float scale;
    public final float uiScale;
    public final int background;
    public final int foreground;
    public final String wallpaper;
    public final boolean experimentalGlass;
    public final boolean allGlassSurfaces;
    public final float frostTransparency;
    public final float wallpaperGray;
    public final float wallpaperBlur;
    public final float wallpaperBrightness;
    public final float settingsGlassTransparency;
    public final float settingsGlassBlur;

    public AppTheme(float scale, int background, int foreground, String wallpaper,
                    boolean experimentalGlass, boolean allGlassSurfaces, float uiScale) {
        this(scale, background, foreground, wallpaper, experimentalGlass, allGlassSurfaces, uiScale, 0f);
    }

    public AppTheme(float scale, int background, int foreground, String wallpaper,
                    boolean experimentalGlass, boolean allGlassSurfaces, float uiScale, float frostTransparency) {
        this(scale, background, foreground, wallpaper, experimentalGlass, allGlassSurfaces, uiScale, frostTransparency, 0f);
    }

    public AppTheme(float scale, int background, int foreground, String wallpaper,
                    boolean experimentalGlass, boolean allGlassSurfaces, float uiScale,
                    float frostTransparency, float wallpaperGray) {
        this(scale, background, foreground, wallpaper, experimentalGlass, allGlassSurfaces, uiScale,
                frostTransparency, wallpaperGray, SETTINGS_GLASS_DEFAULT_TRANSPARENCY, SETTINGS_GLASS_DEFAULT_BLUR);
    }

    public AppTheme(float scale, int background, int foreground, String wallpaper,
                    boolean experimentalGlass, boolean allGlassSurfaces, float uiScale,
                    float frostTransparency, float wallpaperGray, float settingsGlassTransparency, float settingsGlassBlur) {
        this(scale, background, foreground, wallpaper, experimentalGlass, allGlassSurfaces, uiScale,
                frostTransparency, wallpaperGray, settingsGlassTransparency, settingsGlassBlur, 0f, 1f);
    }

    public AppTheme(float scale, int background, int foreground, String wallpaper,
                    boolean experimentalGlass, boolean allGlassSurfaces, float uiScale,
                    float frostTransparency, float wallpaperGray, float settingsGlassTransparency, float settingsGlassBlur,
                    float wallpaperBlur, float wallpaperBrightness) {
        this.scale = Float.isFinite(scale) && scale > 0 ? scale : 1f;
        this.uiScale = Float.isFinite(uiScale)
                ? Math.max(UI_MIN_PERCENT / 100f, Math.min(UI_MAX_PERCENT / 100f, uiScale)) : 1f;
        this.background = background;
        this.foreground = foreground;
        this.wallpaper = wallpaper == null ? "" : wallpaper;
        this.experimentalGlass = experimentalGlass;
        this.allGlassSurfaces = allGlassSurfaces;
        this.frostTransparency = Float.isFinite(frostTransparency)
                ? Math.max(0f, Math.min(FROST_MAX_TRANSPARENCY / 100f, frostTransparency)) : 0f;
        this.wallpaperGray = Float.isFinite(wallpaperGray) ? Math.max(0f, Math.min(1f, wallpaperGray)) : 0f;
        this.wallpaperBlur = normalized(wallpaperBlur, 0f);
        this.wallpaperBrightness = Float.isFinite(wallpaperBrightness)
                ? Math.max(WALLPAPER_MIN_BRIGHTNESS / 100f,
                        Math.min(WALLPAPER_MAX_BRIGHTNESS / 100f, wallpaperBrightness)) : 1f;
        this.settingsGlassTransparency = normalized(settingsGlassTransparency, SETTINGS_GLASS_DEFAULT_TRANSPARENCY);
        this.settingsGlassBlur = normalized(settingsGlassBlur, SETTINGS_GLASS_DEFAULT_BLUR);
    }

    private static float normalized(float value, float fallback) {
        return Float.isFinite(value) ? Math.max(0f, Math.min(1f, value)) : fallback;
    }

    AppTheme withSettingsGlass(float transparency, float blur) {
        return new AppTheme(scale, background, foreground, wallpaper, experimentalGlass, allGlassSurfaces, uiScale,
                frostTransparency, wallpaperGray, transparency, blur, wallpaperBlur, wallpaperBrightness);
    }

    AppTheme withWallpaperAdjustments(float gray, float blur, float brightness) {
        return new AppTheme(scale, background, foreground, wallpaper, experimentalGlass, allGlassSurfaces, uiScale,
                frostTransparency, gray, settingsGlassTransparency, settingsGlassBlur, blur, brightness);
    }

    float frostStrength() { return 1f - frostTransparency; }

    static Context interfaceContext(Context context, float scale) {
        if (scale == 1f) return context;
        Configuration base = context.getResources().getConfiguration();
        Configuration override = new Configuration();
        override.fontScale = 0;
        override.densityDpi = Math.round(base.densityDpi * scale);
        float ratio = (float) base.densityDpi / override.densityDpi;
        override.screenWidthDp = Math.round(base.screenWidthDp * ratio);
        override.screenHeightDp = Math.round(base.screenHeightDp * ratio);
        override.smallestScreenWidthDp = Math.round(base.smallestScreenWidthDp * ratio);
        return context.createConfigurationContext(override);
    }

    static int touchSize(Context context) {
        float interfaceDensity = context.getResources().getDisplayMetrics().density;
        float deviceDensity = context.getApplicationContext().getResources().getDisplayMetrics().density;
        return Math.round(48 * Math.max(interfaceDensity, deviceDensity));
    }

    private static File directory(Context context) {
        return context.getDir("app_theme", Context.MODE_PRIVATE);
    }

    private static boolean isWallpaper(File directory, File file) {
        return directory.equals(file.getParentFile()) && file.getName().startsWith("wallpaper-")
                && file.getName().endsWith(".webp");
    }

    public static synchronized AppTheme load(Context context) {
        File dir = directory(context);
        Properties data = new Properties();
        try (InputStream input = Files.newInputStream(new File(dir, "theme.properties").toPath())) {
            data.load(input);
        } catch (NoSuchFileException firstUse) {
            return new AppTheme(1f, 0, 0, "", false, false, 1f);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        File file = new File(dir, data.getProperty("wallpaper", ""));
        return new AppTheme(Float.parseFloat(data.getProperty("scale", "1")),
                Integer.parseInt(data.getProperty("background", "0")),
                Integer.parseInt(data.getProperty("foreground", "0")),
                isWallpaper(dir, file) && file.isFile() ? file.getAbsolutePath() : "",
                Boolean.parseBoolean(data.getProperty("experimentalGlass", "false")),
                Boolean.parseBoolean(data.getProperty("allGlassSurfaces", "false")),
                Float.parseFloat(data.getProperty("uiScale", "1")),
                Float.parseFloat(data.getProperty("frostTransparency", "0")),
                Float.parseFloat(data.getProperty("wallpaperGray", "0")),
                Float.parseFloat(data.getProperty("settingsGlassTransparency", Float.toString(SETTINGS_GLASS_DEFAULT_TRANSPARENCY))),
                Float.parseFloat(data.getProperty("settingsGlassBlur", Float.toString(SETTINGS_GLASS_DEFAULT_BLUR))),
                Float.parseFloat(data.getProperty("wallpaperBlur", "0")),
                Float.parseFloat(data.getProperty("wallpaperBrightness", "1")));
    }

    public void save(Context context) {
        synchronized (AppTheme.class) {
            File dir = directory(context);
            File next = wallpaper.isEmpty() ? null : new File(wallpaper);
            if (next != null && (!isWallpaper(dir, next) || !next.isFile())) {
                throw new IllegalArgumentException("壁纸文件不存在或不属于本应用");
            }
            String previous = load(context).wallpaper;
            Properties data = new Properties();
            data.setProperty("scale", Float.toString(scale));
            data.setProperty("uiScale", Float.toString(uiScale));
            data.setProperty("frostTransparency", Float.toString(frostTransparency));
            data.setProperty("wallpaperGray", Float.toString(wallpaperGray));
            data.setProperty("wallpaperBlur", Float.toString(wallpaperBlur));
            data.setProperty("wallpaperBrightness", Float.toString(wallpaperBrightness));
            data.setProperty("settingsGlassTransparency", Float.toString(settingsGlassTransparency));
            data.setProperty("settingsGlassBlur", Float.toString(settingsGlassBlur));
            data.setProperty("background", Integer.toString(background));
            data.setProperty("foreground", Integer.toString(foreground));
            data.setProperty("wallpaper", next == null ? "" : next.getName());
            data.setProperty("experimentalGlass", Boolean.toString(experimentalGlass));
            data.setProperty("allGlassSurfaces", Boolean.toString(allGlassSurfaces));
            Path pending = new File(dir, "theme.tmp").toPath();
            try {
                try (OutputStream output = Files.newOutputStream(pending)) {
                    data.store(output, null);
                }
                Files.move(pending, pending.resolveSibling("theme.properties"),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException error) {
                remove(pending.toFile());
                throw new UncheckedIOException(error);
            }
            if (!previous.isEmpty() && !previous.equals(wallpaper)) remove(new File(previous));
        }
    }

    public static synchronized void discard(Context context, String path) {
        if (path == null || path.isEmpty()) return;
        File file = new File(path);
        if (isWallpaper(directory(context), file) && !file.equals(new File(load(context).wallpaper))) {
            remove(file);
        }
    }

    private static void remove(File file) {
        if (!file.delete() && file.exists()) Log.w("AppTheme", "未能删除 " + file.getName());
    }

    /** Call on a worker thread. The returned private file is ready for preview, save or discard. */
    public static String importWallpaper(Context context, Uri uri) throws IOException {
        if (uri == null) throw new IOException("未选择壁纸");
        Bitmap bitmap;
        try {
            bitmap = decodeWallpaper(context.getContentResolver(), uri);
        } catch (SecurityException error) {
            throw new IOException("无法读取所选壁纸", error);
        }
        try {
            File file = File.createTempFile("wallpaper-", ".webp", directory(context));
            try (OutputStream output = Files.newOutputStream(file.toPath())) {
                Bitmap.CompressFormat format = Build.VERSION.SDK_INT >= 30
                        ? Bitmap.CompressFormat.WEBP_LOSSY : Bitmap.CompressFormat.WEBP;
                if (!bitmap.compress(format, 92, output)) throw new IOException("无法写入壁纸");
            } catch (IOException | RuntimeException error) {
                remove(file);
                throw error;
            }
            return file.getAbsolutePath();
        } finally {
            bitmap.recycle();
        }
    }

    private static Bitmap decodeWallpaper(ContentResolver resolver, Uri uri) throws IOException {
        if (Build.VERSION.SDK_INT >= 28) {
            // ImageDecoder includes the encoded rotation and reflection in its output dimensions.
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri), (decoder, info, source) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                float ratio = Math.min(1f, WALLPAPER_EDGE / (float) Math.max(w, h));
                decoder.setTargetSize(Math.max(1, Math.round(w * ratio)), Math.max(1, Math.round(h * ratio)));
            });
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream input = open(resolver, uri)) {
            BitmapFactory.decodeStream(input, null, options);
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("无法识别所选壁纸");
        int longest = Math.max(options.outWidth, options.outHeight);
        options.inSampleSize = 1;
        while (longest > (long) WALLPAPER_EDGE * options.inSampleSize) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        Matrix orientation = new Matrix();
        try (InputStream input = open(resolver, uri)) {
            int exif = new ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
            switch (exif) {
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: orientation.setScale(-1, 1); break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL: orientation.setScale(1, -1); break;
                case ExifInterface.ORIENTATION_ROTATE_180: orientation.setRotate(180); break;
                case ExifInterface.ORIENTATION_ROTATE_90: orientation.setRotate(90); break;
                case ExifInterface.ORIENTATION_ROTATE_270: orientation.setRotate(-90); break;
                case ExifInterface.ORIENTATION_TRANSPOSE:
                case ExifInterface.ORIENTATION_TRANSVERSE:
                    orientation.setRotate(exif == ExifInterface.ORIENTATION_TRANSPOSE ? 90 : -90);
                    orientation.postScale(-1, 1);
                    break;
            }
        }
        Bitmap decoded;
        try (InputStream input = open(resolver, uri)) {
            decoded = BitmapFactory.decodeStream(input, null, options);
        }
        if (decoded == null) throw new IOException("无法解码所选壁纸");
        if (orientation.isIdentity()) return decoded;
        try {
            return Bitmap.createBitmap(decoded, 0, 0, decoded.getWidth(), decoded.getHeight(), orientation, true);
        } finally {
            decoded.recycle();
        }
    }

    private static InputStream open(ContentResolver resolver, Uri uri) throws IOException {
        InputStream input = resolver.openInputStream(uri);
        if (input == null) throw new IOException("无法打开所选壁纸");
        return input;
    }
}
