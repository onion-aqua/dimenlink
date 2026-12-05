package com.campusshowcase.host;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.os.Build;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Base64;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONObject;

final class ChatImages {
    private static final java.util.concurrent.Executor WORKER = Executors.newFixedThreadPool(2);
    private static final LruCache<String, Bitmap> THUMBNAILS = new LruCache<>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap image) { return image.getByteCount(); }
    };

    static void load(ImageView view, String path, int edge, boolean thumbnail, Consumer<Boolean> loaded) {
        load(view, edge + ":" + path, thumbnail, () -> decode(path, edge), loaded);
    }

    static void loadSticker(ImageView view, ChatStickers.Sticker sticker, int edge, Consumer<Boolean> loaded) {
        var assets = view.getContext().getAssets();
        String asset = sticker.asset();
        load(view, edge + ":asset:" + asset, true, () -> {
            try (var input = assets.open(asset)) {
                Bitmap bitmap = BitmapFactory.decodeStream(input);
                if (bitmap == null || bitmap.getWidth() <= edge) return bitmap;
                int height = Math.max(1, Math.round(bitmap.getHeight() * edge / (float) bitmap.getWidth()));
                Bitmap scaled = Bitmap.createScaledBitmap(bitmap, edge, height, true);
                bitmap.recycle();
                return scaled;
            }
        }, loaded);
    }

    private interface Decode { Bitmap run() throws IOException; }

    private static void load(ImageView view, String key, boolean thumbnail, Decode decode, Consumer<Boolean> loaded) {
        view.setTag(key);
        view.setImageDrawable(null);
        Bitmap cached = thumbnail ? THUMBNAILS.get(key) : null;
        if (cached != null) {
            view.setImageBitmap(cached);
            loaded.accept(true);
            return;
        }
        var main = new android.os.Handler(android.os.Looper.getMainLooper());
        WORKER.execute(() -> {
            Bitmap result = null;
            try {
                result = decode.run();
                if (thumbnail && result != null) THUMBNAILS.put(key, result);
            } catch (IOException | RuntimeException ignored) {}
            Bitmap image = result;
            main.post(() -> {
                if (!key.equals(view.getTag())) return;
                view.setImageBitmap(image);
                loaded.accept(image != null);
            });
        });
    }

    static JSONObject modelInput(String path) throws Exception {
        Bitmap bitmap = decode(path, 1600);
        try {
            var data = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 88, data)) throw new IOException("image_encode_failed");
            return new JSONObject().put("mime_type", "image/jpeg").put("data",
                    Base64.getEncoder().encodeToString(data.toByteArray()));
        } finally { bitmap.recycle(); }
    }

    static Bitmap decode(String path, int edge) throws IOException {
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(new File(path)),
                    (decoder, info, source) -> {
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                        var size = info.getSize();
                        double scale = Math.min(1d, edge / (double) Math.max(size.getWidth(), size.getHeight()));
                        decoder.setTargetSize(Math.max(1, (int) Math.round(size.getWidth() * scale)),
                                Math.max(1, (int) Math.round(size.getHeight() * scale)));
                    });
        }
        var options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, options);
        int size = Math.max(options.outWidth, options.outHeight);
        options.inSampleSize = 1;
        while (size / options.inSampleSize > 2 * edge) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        Bitmap bitmap = BitmapFactory.decodeFile(path, options);
        if (bitmap == null) throw new IOException("image_decode_failed");
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        float scale = Math.min(1f, edge / (float) Math.max(width, height));
        if (scale == 1f) return bitmap;
        Bitmap scaled = Bitmap.createScaledBitmap(bitmap,
                Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale)), true);
        bitmap.recycle();
        return scaled;
    }

    static ImageView tile(android.content.Context context, int radius) {
        var image = new ImageView(context);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        image.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(),
                        radius * view.getResources().getDisplayMetrics().density);
            }
        });
        image.setClipToOutline(true);
        return image;
    }
}
