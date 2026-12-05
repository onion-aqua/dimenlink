package com.campusshowcase.host;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Function;

final class ModelLoadingArt {
    private static final String DIRECTORY = "model-loading/";
    private static final ExecutorService LOADER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Catalog catalog;

    record Sprite(Rect source, int gravity, int widthDp, int heightDp, boolean corner) {}
    record Edge(String id, String file, int base, int accent, int dark) {}
    enum Motion {
        POP_IN, BOUNCE, SHAKE, SPARKLE, SWEAT_DROP, SPEEDLINE, FLOAT_ZZZ, ZOOM_PUNCH,
        HEART_POP, FREEZE_FRAME, SLIDE_IN, FADE_SOFT
    }
    record Panel(Rect source, String caption, Motion motion, int startMs, int durationMs, String easing) {}
    record Artwork(String comicId, String description, Bitmap comic, List<Panel> panels,
                   Edge edge, Bitmap atlas, List<Sprite> sprites) {}

    private record Comic(String id, String file, String description, List<Panel> panels) {}
    private record Catalog(List<Comic> comics, List<Edge> edges, List<Sprite> sprites) {}

    private ModelLoadingArt() {}

    static Future<?> load(Context context, String channel, Consumer<Artwork> completed) {
        Context app = context.getApplicationContext();
        return LOADER.submit(() -> {
            try {
                AssetManager files = app.getAssets();
                if (catalog == null) catalog = readCatalog(files);
                if (Thread.currentThread().isInterrupted()) return;

                var history = app.getSharedPreferences("model_loading_art", Context.MODE_PRIVATE);
                String comicKey = channel + "_comic";
                String edgeKey = channel + "_edge";
                Comic comic = pick(catalog.comics(), Comic::id, history.getString(comicKey, ""));
                Edge edge = pick(catalog.edges(), Edge::id, history.getString(edgeKey, ""));
                Bitmap atlas = decode(files, edge.file());
                if (Thread.currentThread().isInterrupted()) return;
                Bitmap page = decode(files, comic.file());
                if (Thread.currentThread().isInterrupted()) return;

                // The presentation process may be restarted between visits.
                history.edit().putString(comicKey, comic.id()).putString(edgeKey, edge.id()).commit();
                Artwork art = new Artwork(comic.id(), comic.description(), page, comic.panels(),
                        edge, atlas, catalog.sprites());
                MAIN.post(() -> completed.accept(art));
            } catch (IOException | JSONException invalidAsset) {
                Log.w("ModelLoadingView", "Could not load the comic artwork", invalidAsset);
            }
        });
    }

    private static <T> T pick(List<T> values, Function<T, String> key, String previous) {
        if (values.size() == 1) return values.get(0);
        int last = 0;
        while (last < values.size() && !key.apply(values.get(last)).equals(previous)) last++;
        int limit = last == values.size() ? values.size() : values.size() - 1;
        int selected = ThreadLocalRandom.current().nextInt(limit);
        return values.get(selected >= last ? selected + 1 : selected);
    }

    private static Bitmap decode(AssetManager files, String path) throws IOException {
        try (var stream = files.open(DIRECTORY + path)) {
            var options = new BitmapFactory.Options();
            options.inScaled = false;
            Bitmap bitmap = BitmapFactory.decodeStream(stream, null, options);
            if (bitmap == null) throw new IOException("Invalid loading artwork " + path);
            return bitmap;
        }
    }

    private static Catalog readCatalog(AssetManager files) throws IOException, JSONException {
        JSONObject manifest;
        try (var reader = new InputStreamReader(files.open(DIRECTORY + "manifest.json"), StandardCharsets.UTF_8)) {
            var contents = new StringBuilder();
            char[] buffer = new char[4096];
            int count;
            while ((count = reader.read(buffer)) != -1) contents.append(buffer, 0, count);
            manifest = new JSONObject(contents.toString());
        }

        List<Rect> panelRects = new ArrayList<>();
        JSONArray rectRows = manifest.getJSONArray("panelRects");
        for (int index = 0; index < rectRows.length(); index++) {
            JSONArray rect = rectRows.getJSONArray(index);
            panelRects.add(new Rect(rect.getInt(0), rect.getInt(1), rect.getInt(2), rect.getInt(3)));
        }

        List<Comic> comics = new ArrayList<>();
        JSONObject comicRows = manifest.getJSONObject("comics");
        for (var keys = comicRows.keys(); keys.hasNext();) {
            String id = keys.next();
            JSONObject row = comicRows.getJSONObject(id);
            var description = new StringBuilder(row.getString("title"));
            JSONArray panels = row.getJSONArray("panels");
            List<Panel> cues = new ArrayList<>(panels.length());
            for (int index = 0; index < panels.length(); index++) {
                JSONObject panel = panels.getJSONObject(index);
                String dialogue = panel.getString("dialogue");
                String caption = dialogue.trim().isEmpty() ? panel.getString("sfx") : dialogue;
                if (!caption.trim().isEmpty()) description.append('\n').append(caption);
                Motion motion = Motion.valueOf(panel.getString("motion_tag").toUpperCase(Locale.ROOT));
                cues.add(new Panel(panelRects.get(index), caption, motion, panel.getInt("start_ms"),
                        panel.getInt("duration_ms"), panel.getString("easing")));
            }
            comics.add(new Comic(id, row.getString("file"), description.toString(), cues));
        }

        List<Edge> edges = new ArrayList<>();
        JSONObject edgeRows = manifest.getJSONObject("edges");
        for (var keys = edgeRows.keys(); keys.hasNext();) {
            String id = keys.next();
            JSONObject row = edgeRows.getJSONObject(id);
            JSONObject colors = row.getJSONObject("colors");
            edges.add(new Edge(id, row.getString("file"), Color.parseColor(colors.getString("base")),
                    Color.parseColor(colors.getString("accent")), Color.parseColor(colors.getString("dark"))));
        }

        List<Sprite> sprites = new ArrayList<>();
        JSONArray spriteRows = manifest.getJSONArray("sprites");
        for (int index = 0; index < spriteRows.length(); index++) {
            JSONObject row = spriteRows.getJSONObject(index);
            JSONObject bounds = row.getJSONObject("sourceRectPx");
            JSONObject size = row.getJSONObject("logicalSizeDp");
            int left = bounds.getInt("x"), top = bounds.getInt("y");
            Rect source = new Rect(left, top, left + bounds.getInt("width"), top + bounds.getInt("height"));
            String anchor = row.getString("anchor");
            int gravity = switch (anchor) {
                case "topLeft" -> Gravity.TOP | Gravity.LEFT;
                case "topCenter" -> Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                case "topRight" -> Gravity.TOP | Gravity.RIGHT;
                case "centerLeft" -> Gravity.CENTER_VERTICAL | Gravity.LEFT;
                case "centerRight" -> Gravity.CENTER_VERTICAL | Gravity.RIGHT;
                case "bottomLeft" -> Gravity.BOTTOM | Gravity.LEFT;
                case "bottomCenter" -> Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                case "bottomRight" -> Gravity.BOTTOM | Gravity.RIGHT;
                default -> throw new JSONException("Unknown loading artwork anchor " + anchor);
            };
            boolean corner = (gravity & Gravity.FILL_HORIZONTAL) != Gravity.CENTER_HORIZONTAL &&
                    (gravity & Gravity.FILL_VERTICAL) != Gravity.CENTER_VERTICAL;
            sprites.add(new Sprite(source, gravity, size.getInt("width"), size.getInt("height"), corner));
        }
        if (comics.isEmpty() || edges.isEmpty()) throw new JSONException("Empty loading artwork collection");
        return new Catalog(comics, edges, sprites);
    }
}
