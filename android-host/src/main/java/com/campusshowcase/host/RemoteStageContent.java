package com.campusshowcase.host;

import android.content.Context;
import android.content.res.AssetManager;
import android.net.ConnectivityManager;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class RemoteStageContent {
    private static final String INDEX = "remote-stages.json";
    private static final String PACKAGED_INDEX = "packaged-stages.json";
    private static final long PACKAGED_CACHE_BYTES = 512L * 1024 * 1024;
    private static final String ADDRESS = "stageCdnBase";
    private static final Object CACHE_LOCK = new Object();

    record Stage(String bundle, long bytes) {}

    static final class AddressRequired extends IOException {}

    private final Context context;
    private final LinkedHashMap<String, Stage> index = new LinkedHashMap<>();
    private final LinkedHashMap<String, Stage> sources = new LinkedHashMap<>();
    private final Stage shared;
    final String release;
    final boolean packaged;

    RemoteStageContent(Context context) throws IOException, JSONException {
        this.context = context.getApplicationContext();
        JSONObject manifest;
        packaged = hasAsset(context, PACKAGED_INDEX);
        try {
            manifest = asset(context, packaged ? PACKAGED_INDEX : INDEX);
        } catch (FileNotFoundException fullBuild) {
            release = "";
            shared = null;
            return;
        }
        release = manifest.getString("release");
        if (manifest.getInt("version") != 1 || !release.matches("[a-zA-Z0-9_-]+"))
            throw new IOException("Unknown scene content index");
        JSONObject sharedEntry = manifest.optJSONObject("shared");
        shared = sharedEntry == null ? null : stage(sharedEntry);
        JSONArray stages = manifest.getJSONArray("stages");
        for (int i = 0; i < stages.length(); i++) {
            JSONObject entry = stages.getJSONObject(i);
            Stage stage = stage(entry);
            index.put(normalize(entry.getString("key")), stage);
            String source = entry.optString("source");
            if (!source.isEmpty()) sources.put(normalize(source), stage);
        }
    }

    private static Stage stage(JSONObject entry) throws IOException, JSONException {
        String name = entry.getString("bundle");
        long bytes = entry.getLong("bytes");
        if (!name.matches("[a-z0-9_-]+\\.bundle") || bytes <= 0)
            throw new IOException("Invalid scene bundle " + name);
        return new Stage(name, bytes);
    }

    static boolean enabled(Context context) {
        return hasAsset(context, INDEX);
    }

    static boolean available(Context context) {
        return hasAsset(context, PACKAGED_INDEX) || enabled(context);
    }

    private static boolean hasAsset(Context context, String name) {
        try (var input = context.getAssets().open(name)) {
            return true;
        } catch (IOException fullBuild) {
            return false;
        }
    }

    static String baseAddress(Context context) {
        var prefs = context.getSharedPreferences("resources", Context.MODE_PRIVATE);
        String saved = prefs.getString(ADDRESS, "");
        if (!saved.isEmpty()) return saved;
        try {
            return assetText(context, "remote-cdn-base.txt").trim();
        } catch (IOException noDefault) {
            return "";
        }
    }

    static void setBaseAddress(Context context, String input) {
        String address = input.trim();
        if (!address.isEmpty()) directory(address);
        context.getSharedPreferences("resources", Context.MODE_PRIVATE).edit().putString(ADDRESS, address).apply();
    }

    private static URI directory(String address) {
        URI uri = ManagedResources.webUrl(address);
        if (uri.getQuery() != null || uri.getFragment() != null)
            throw new IllegalArgumentException("Expected a download directory");
        return URI.create(address.endsWith("/") ? address : address + "/");
    }

    static void clearCache(Context context) throws IOException {
        synchronized (CACHE_LOCK) {
            File[] releases = root(context).listFiles(File::isDirectory);
            if (releases == null) return;
            for (File release : releases) {
                File[] files = release.listFiles(File::isFile);
                if (files == null) continue;
                for (File file : files) Files.deleteIfExists(file.toPath());
                Files.deleteIfExists(release.toPath());
            }
        }
    }

    static JSONObject asset(Context context, String path) throws IOException, JSONException {
        return new JSONObject(assetText(context, path));
    }

    private static String assetText(Context context, String path) throws IOException {
        try (var input = context.getAssets().open(path); var output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int count; (count = input.read(buffer)) != -1;) output.write(buffer, 0, count);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    List<Stage> exploration(String place, String slug) {
        Stage stage = index.get(normalize(slug));
        if (stage == null && "classroom".equals(place)) {
            String label = slug.endsWith("-evening") ? "ClassroomEvening"
                    : slug.endsWith("-night") ? "ClassroomNight" : "ClassroomNoon";
            stage = index.get(normalize(label));
        }
        return stage == null ? List.of() : List.of(stage);
    }

    List<Stage> story(JSONObject script) {
        if (script == null || index.isEmpty()) return List.of();
        var stages = new LinkedHashSet<Stage>();
        JSONObject scene = script.optJSONObject("scene");
        if (scene != null) add(stages, scene.optString("runtimeSceneId"), scene.optString("backgroundSourceId"));
        JSONArray tracks = script.optJSONArray("tracks");
        if (tracks != null) for (int i = 0; i < tracks.length(); i++) {
            JSONObject track = tracks.optJSONObject(i);
            if (track == null || !"background".equals(track.optString("type"))) continue;
            JSONArray events = track.optJSONArray("events");
            if (events == null) continue;
            for (int j = 0; j < events.length(); j++) {
                JSONObject event = events.optJSONObject(j);
                if (event != null) add(stages, event.optString("runtimeAssetId"), event.optString("sourceAssetId"));
            }
        }
        return List.copyOf(stages);
    }

    List<Stage> storyScene(JSONObject scene) {
        var stages = new LinkedHashSet<Stage>();
        add(stages, scene.optString("runtimeSceneId"), scene.optString("backgroundSourceId"));
        return List.copyOf(stages);
    }

    private void add(Set<Stage> stages, String runtime, String source) {
        Stage stage = runtime.startsWith("scene.") ? index.get(normalize(runtime.substring(6))) : null;
        if (stage == null) stage = sources.get(normalize(source));
        if (stage != null) stages.add(stage);
    }

    boolean needsDownload(List<Stage> stages) {
        return !stages.isEmpty() && ((shared != null && !installed(shared))
                || stages.stream().anyMatch(stage -> !installed(stage)));
    }

    boolean canPrefetch() {
        if (packaged) return true;
        var network = context.getSystemService(ConnectivityManager.class);
        return network != null && network.getActiveNetwork() != null && !network.isActiveNetworkMetered()
                && !baseAddress(context).isEmpty();
    }

    File stageFolder() {
        return new File(packaged ? packagedRoot() : root(context), release);
    }

    void download(List<Stage> stages, IntConsumer progress, BooleanSupplier cancelled) throws Exception {
        synchronized (CACHE_LOCK) {
            if (cancelled.getAsBoolean()) return;
            if (shared != null && !stages.isEmpty()) {
                var required = new ArrayList<Stage>(stages.size() + 1);
                required.add(shared);
                required.addAll(stages);
                stages = required;
            }
            var missing = stages.stream().filter(stage -> !installed(stage)).collect(Collectors.toList());
            if (missing.isEmpty()) return;
            URI base = null;
            if (!packaged) {
                String address = baseAddress(context);
                if (address.isEmpty()) throw new AddressRequired();
                base = directory(address);
            }
            File folder = stageFolder();
            Files.createDirectories(folder.toPath());
            long total = missing.stream().mapToLong(Stage::bytes).sum();
            if (packaged) trimPackagedCache(folder, stages, total);
            long completed = 0;
            for (Stage stage : missing) {
                if (cancelled.getAsBoolean()) return;
                File pending = File.createTempFile(".scene-", ".tmp", folder);
                try {
                    long before = completed;
                    IntConsumer stageProgress = value -> progress.accept((int) ((before * 100 + stage.bytes() * value) / total));
                    if (packaged) copyPackaged(stage, pending, stageProgress, cancelled);
                    else ManagedResources.transfer(base.resolve(release + "/" + stage.bundle()), stage.bytes(),
                            pending, stageProgress, cancelled);
                    if (cancelled.getAsBoolean()) return;
                    Files.move(pending.toPath(), new File(folder, stage.bundle()).toPath(),
                            StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(pending.toPath());
                }
                completed += stage.bytes();
            }
        }
    }

    private boolean installed(Stage stage) {
        File cached = new File(stageFolder(), stage.bundle());
        return cached.isFile() && cached.length() == stage.bytes();
    }

    private void copyPackaged(Stage stage, File pending, IntConsumer progress, BooleanSupplier cancelled) throws IOException {
        try (var input = context.getAssets().open("packaged-stages/" + stage.bundle() + ".stage", AssetManager.ACCESS_STREAMING);
             var output = Files.newOutputStream(pending.toPath())) {
            byte[] buffer = new byte[256 * 1024];
            long copied = 0;
            int last = 0;
            while (!cancelled.getAsBoolean()) {
                int count = input.read(buffer);
                if (count < 0) break;
                output.write(buffer, 0, count);
                copied += count;
                int percent = (int) (copied * 100 / stage.bytes());
                if (percent != last) progress.accept(last = percent);
            }
            if (!cancelled.getAsBoolean() && copied != stage.bytes())
                throw new IOException("Incomplete packaged scene " + stage.bundle());
        }
    }

    private File packagedRoot() { return new File(context.getCacheDir(), "scene-content"); }

    private void trimPackagedCache(File folder, List<Stage> stages, long incoming) {
        var protectedFiles = stages.stream().map(stage -> new File(folder, stage.bundle())).collect(Collectors.toList());
        var files = new ArrayList<File>();
        File[] versions = packagedRoot().listFiles(File::isDirectory);
        if (versions == null) return;
        for (File version : versions) {
            File[] contents = version.listFiles(file -> file.getName().endsWith(".bundle"));
            if (contents != null) files.addAll(List.of(contents));
        }
        long total = incoming + files.stream().mapToLong(File::length).sum();
        long capacity = PACKAGED_CACHE_BYTES + (shared == null ? 0 : shared.bytes());
        files.sort(Comparator.comparingLong(File::lastModified));
        for (File file : files) {
            if (total <= capacity) break;
            if (protectedFiles.contains(file)) continue;
            long bytes = file.length();
            if (file.delete()) total -= bytes;
        }
    }

    private static File root(Context context) {
        return new File(WardrobePacks.root(context).getParentFile(), "remote-content");
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT);
    }
}
