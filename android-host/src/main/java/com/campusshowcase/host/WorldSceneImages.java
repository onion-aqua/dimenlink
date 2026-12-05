package com.campusshowcase.host;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.IOException;
import java.util.concurrent.Executors;

final class WorldSceneImages {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final java.util.concurrent.Executor DECODER = Executors.newFixedThreadPool(2);
    private static final LruCache<String, Bitmap> THUMBNAILS = new LruCache<>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String path, Bitmap image) { return image.getByteCount(); }
    };

    private WorldSceneImages() {}

    static void cover(ImageView view, WorldScenes.Scene scene) {
        String portrait = scene.cover();
        load(view, portrait != null ? portrait : "images/" + scene.slug() + ".webp",
                true, WorldScenes.legacyCover(scene.id()));
    }

    static void thumbnail(ImageView view, WorldScenes.Scene scene) {
        load(view, "thumbs/" + scene.slug() + ".webp", true, WorldScenes.legacyCover(scene.id()));
    }

    static void preview(ImageView view, WorldScenes.Scene scene) {
        load(view, "images/" + scene.slug() + ".webp", false, WorldScenes.legacyCover(scene.id()));
    }

    static void clear(ImageView view) {
        view.setTag(null);
        view.setImageDrawable(null);
    }

    private static void load(ImageView view, String path, boolean cache, int fallback) {
        Object request = new Object();
        view.setTag(request);
        view.setImageResource(fallback);
        Bitmap previous = cache ? THUMBNAILS.get(path) : null;
        if (previous != null) {
            view.setImageBitmap(previous);
            return;
        }
        var assets = view.getContext().getAssets();
        DECODER.execute(() -> {
            try (var stream = assets.open("world-scenes/" + path)) {
                Bitmap image = BitmapFactory.decodeStream(stream);
                if (image == null) throw new IOException("Cannot decode scene art");
                if (cache) THUMBNAILS.put(path, image);
                MAIN.post(() -> {
                    if (view.getTag() == request) view.setImageBitmap(image);
                });
            } catch (IOException error) {
                Log.w("CampusWorld", "Unable to load " + path, error);
            }
        });
    }
}
