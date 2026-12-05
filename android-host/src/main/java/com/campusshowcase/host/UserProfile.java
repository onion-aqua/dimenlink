package com.campusshowcase.host;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.widget.ImageView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.Properties;

public final class UserProfile {
    private static final int AVATAR_EDGE = 512;
    private static final int MAX_DECODE_EDGE = 2048;

    public final String nickname;
    public final String birthday;
    public final String bio;
    public final String avatar;

    private UserProfile(Context context, Properties data) {
        nickname = data.getProperty("nickname", "");
        birthday = data.getProperty("birthday", "");
        bio = data.getProperty("bio", "");
        String name = data.getProperty("avatar", "");
        File file = new File(directory(context), name);
        avatar = isAvatar(context, file) && file.isFile() ? file.getAbsolutePath() : "";
    }

    private static File directory(Context context) {
        return context.getDir("user_profile", Context.MODE_PRIVATE);
    }

    private static boolean isAvatar(Context context, File file) {
        return directory(context).equals(file.getParentFile())
                && file.getName().startsWith("avatar-") && file.getName().endsWith(".png");
    }

    public static synchronized UserProfile load(Context context) {
        Properties data = new Properties();
        Path profile = new File(directory(context), "profile.properties").toPath();
        try (InputStream input = Files.newInputStream(profile)) {
            data.load(input);
        } catch (NoSuchFileException firstUse) {
            // All fields are empty until the first save.
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        return new UserProfile(context, data);
    }

    public static synchronized void save(Context context, String nickname, String birthday,
                                         String bio, String avatar) {
        File next = avatar == null || avatar.isEmpty() ? null : new File(avatar);
        if (next != null && (!isAvatar(context, next) || !next.isFile())) {
            throw new IllegalArgumentException("头像文件不存在或不属于本应用");
        }
        Properties data = new Properties();
        data.setProperty("nickname", nickname == null ? "" : nickname);
        data.setProperty("birthday", birthday == null || birthday.isEmpty() ? "" : LocalDate.parse(birthday).toString());
        data.setProperty("bio", bio == null ? "" : bio);
        data.setProperty("avatar", next == null ? "" : next.getName());

        String previous = load(context).avatar;
        Path profile = new File(directory(context), "profile.properties").toPath();
        Path pending = profile.resolveSibling("profile.tmp");
        try {
            try (OutputStream output = Files.newOutputStream(pending)) {
                data.store(output, null);
            }
            Files.move(pending, profile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException error) {
            remove(pending.toFile());
            throw new UncheckedIOException(error);
        }
        if (!previous.isEmpty() && !new File(previous).equals(next)) remove(new File(previous));
    }

    public static synchronized void discard(Context context, String path) {
        if (path == null || path.isEmpty()) return;
        File file = new File(path);
        if (isAvatar(context, file) && !file.equals(new File(load(context).avatar))) remove(file);
    }

    private static void remove(File file) {
        if (!file.delete() && file.exists()) Log.w("UserProfile", "未能删除 " + file.getName());
    }

    /** Call on a worker thread. The returned file can be previewed before save or discard. */
    public static String importAvatar(Context context, Uri uri) throws IOException {
        if (uri == null) throw new IOException("未选择图片");
        Bitmap square;
        try {
            square = decodeSquare(context.getContentResolver(), uri);
        } catch (SecurityException error) {
            throw new IOException("无法读取所选图片", error);
        }
        try {
            File file = File.createTempFile("avatar-", ".png", directory(context));
            try (OutputStream output = Files.newOutputStream(file.toPath())) {
                if (!square.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    throw new IOException("无法保存头像图片");
                }
            } catch (IOException | RuntimeException error) {
                remove(file);
                throw error;
            }
            return file.getAbsolutePath();
        } finally {
            square.recycle();
        }
    }

    private static Bitmap decodeSquare(ContentResolver resolver, Uri uri) throws IOException {
        Matrix transform = new Matrix();
        Bitmap decoded;
        if (Build.VERSION.SDK_INT >= 28) {
            // ImageDecoder applies the encoded orientation, including reflections.
            decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri), (decoder, info, source) -> {
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                decoder.setTargetSampleSize(sampleSize(info.getSize().getWidth(), info.getSize().getHeight()));
            });
        } else {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            try (InputStream input = openImage(resolver, uri)) {
                BitmapFactory.decodeStream(input, null, options);
            }
            if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("无法识别所选图片");
            options.inSampleSize = sampleSize(options.outWidth, options.outHeight);
            options.inJustDecodeBounds = false;
            try (InputStream input = openImage(resolver, uri)) {
                ExifInterface exif = new ExifInterface(input);
                applyOrientation(transform, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL));
            }
            try (InputStream input = openImage(resolver, uri)) {
                decoded = BitmapFactory.decodeStream(input, null, options);
            }
            if (decoded == null) throw new IOException("无法解码所选图片");
        }

        int edge = Math.min(decoded.getWidth(), decoded.getHeight());
        float scale = Math.min(1f, (float) AVATAR_EDGE / edge);
        transform.postScale(scale, scale);
        Bitmap square = null;
        try {
            square = Bitmap.createBitmap(decoded, (decoded.getWidth() - edge) / 2,
                    (decoded.getHeight() - edge) / 2, edge, edge, transform, true);
            return square;
        } finally {
            if (decoded != square) decoded.recycle();
        }
    }

    private static int sampleSize(int width, int height) {
        int sample = 1;
        int shortEdge = Math.min(width, height);
        int longEdge = Math.max(width, height);
        while (longEdge > (long) MAX_DECODE_EDGE * sample || shortEdge / sample >= 2 * AVATAR_EDGE) {
            sample *= 2;
        }
        return sample;
    }

    private static InputStream openImage(ContentResolver resolver, Uri uri) throws IOException {
        InputStream input = resolver.openInputStream(uri);
        if (input == null) throw new IOException("无法打开所选图片");
        return input;
    }

    private static void applyOrientation(Matrix transform, int orientation) {
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: transform.setScale(-1, 1); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: transform.setScale(1, -1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: transform.setRotate(180); break;
            case ExifInterface.ORIENTATION_ROTATE_90: transform.setRotate(90); break;
            case ExifInterface.ORIENTATION_ROTATE_270: transform.setRotate(-90); break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
            case ExifInterface.ORIENTATION_TRANSVERSE:
                transform.setRotate(orientation == ExifInterface.ORIENTATION_TRANSPOSE ? 90 : -90);
                transform.postScale(-1, 1);
                break;
        }
    }

    public static void showAvatar(ImageView view, String avatar) {
        if (avatar != null && !avatar.isEmpty() && isAvatar(view.getContext(), new File(avatar))) {
            Bitmap bitmap = BitmapFactory.decodeFile(avatar);
            if (bitmap != null) {
                view.setImageBitmap(bitmap);
                return;
            }
        }
        view.setImageResource(R.drawable.portrait_hrnm);
    }
}
