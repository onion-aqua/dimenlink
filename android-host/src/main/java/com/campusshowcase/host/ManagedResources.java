package com.campusshowcase.host;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

final class ManagedResources {
    enum Kind { WARDROBE, SCENE }
    static final String SHARED = "@shared", SCENES = "@scenes";
    private static final Pattern ROLE_ASSET = Pattern.compile("^(?:mdl_chr_|img_cos_(?:costume_head_)?)([a-z0-9]+)-");

    record Item(Kind kind, String id, String title, long bytes, URI url, boolean original) {
        String key() { return kind + "/" + original + "/" + id; }
        String group() {
            if (kind == Kind.SCENE) return SCENES;
            if (!original) return id;
            var match = ROLE_ASSET.matcher(id);
            if (match.find() && !match.group(1).equals("cmmn")) return match.group(1);
            return SHARED;
        }
    }
    record Storage(long voice, List<Item> files) {}
    record Batch(int total, int processed, int failed, boolean stopped) {}

    private static ManagedResources shared;
    static synchronized ManagedResources open(Context context) {
        if (shared == null) shared = new ManagedResources(context.getApplicationContext());
        return shared;
    }

    private final Context context;
    private final android.content.SharedPreferences preferences;
    private final java.util.concurrent.Executor worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private List<Item> original = List.of(), available = List.of();
    private Storage storage = new Storage(0, List.of());
    private Runnable listener;
    private boolean busy;
    private int status, percent = -1;
    private Batch batch;
    private boolean downloading;
    private volatile boolean stopRequested;

    private ManagedResources(Context context) {
        this.context = context;
        preferences = context.getSharedPreferences("resources", Context.MODE_PRIVATE);
    }

    void attach(Runnable listener) {
        this.listener = listener;
        if (busy) changed();
        else {
            boolean needsCatalog = original.isEmpty();
            perform(0, 0, R.string.resources_failed, () -> {
                if (needsCatalog) {
                    List<Item> catalog = readCatalog(context.getAssets().open("resource_catalog.json"), null, true);
                    main.post(() -> original = catalog);
                }
                String saved = catalogAddress();
                var cached = new File(context.getFilesDir(), "resource-catalog.json");
                if (!saved.isEmpty() && cached.isFile()) {
                    List<Item> catalog = readCatalog(Files.newInputStream(cached.toPath()), webUrl(saved), false);
                    main.post(() -> available = catalog);
                }
            });
        }
    }

    void detach(Runnable listener) { if (this.listener == listener) this.listener = null; }
    private void changed() { if (listener != null) listener.run(); }
    boolean busy() { return busy; }
    int status() { return status; }
    int percent() { return percent; }
    Batch batch() { return batch; }
    boolean downloading() { return downloading; }
    boolean stopping() { return downloading && stopRequested; }
    Storage storage() { return storage; }
    String catalogAddress() { return preferences.getString("catalog", ""); }
    List<Item> catalog() {
        var all = new ArrayList<>(available);
        all.addAll(original);
        return all;
    }

    List<Item> missing(List<Item> candidates) {
        var installed = new LinkedHashMap<String, Item>();
        for (Item item : storage.files()) installed.put(item.key(), item);
        var pending = new ArrayList<Item>();
        for (Item item : candidates) {
            Item local = installed.get(item.key());
            if (local == null || (item.original() && item.bytes() > 0 && item.bytes() != local.bytes()))
                pending.add(item);
        }
        return pending;
    }

    void loadCatalog(String address) {
        perform(R.string.resources_loading, R.string.resources_catalog_loaded, R.string.resources_download_failed, () -> {
            var cached = new File(context.getFilesDir(), "resource-catalog.json");
            List<Item> catalog = List.of();
            if (address.isEmpty()) Files.deleteIfExists(cached.toPath());
            else {
                URI url = webUrl(address);
                byte[] data = fetchCatalog(url);
                catalog = readCatalog(new java.io.ByteArrayInputStream(data), url, false);
                File pending = new File(context.getFilesDir(), "resource-catalog.tmp");
                Files.write(pending.toPath(), data);
                Files.move(pending.toPath(), cached.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            preferences.edit().putString("catalog", address).apply();
            List<Item> updated = catalog;
            main.post(() -> available = updated);
        });
    }

    void clearVoice() {
        perform(0, R.string.resources_voice_cleared, R.string.resources_failed,
                () -> PhoneClient.open(context).voiceCacheBytes(true));
    }

    void remove(List<Item> items) {
        perform(0, R.string.resources_removed, R.string.resources_failed, () -> {
            for (Item item : items) {
                if (!item.original() && item.kind() == Kind.WARDROBE)
                    WardrobePacks.remove(context, item.id());
                else {
                    Files.deleteIfExists(file(item).toPath());
                    if (isWardrobePreview(item)) Files.deleteIfExists(wardrobeThumbnail(item).toPath());
                }
            }
        });
    }

    private static boolean isWardrobePreview(Item item) {
        return item.kind() == Kind.WARDROBE && item.original() && item.id().startsWith("img_cos_");
    }

    void loadWardrobePreviews(Consumer<List<Item>> callback, Runnable failed) {
        worker.execute(() -> {
            try {
                List<Item> catalog = readCatalog(context.getAssets().open("resource_catalog.json"), null, true)
                        .stream().filter(item -> isWardrobePreview(item) ||
                                (item.id().startsWith("mdl_chr_") &&
                                        (item.id().endsWith("_hair") || item.id().endsWith("_body"))))
                        .collect(java.util.stream.Collectors.toList());
                main.post(() -> callback.accept(catalog));
            } catch (Exception error) {
                Log.w("ManagedResources", "Could not open wardrobe preview index", error);
                main.post(failed);
            }
        });
    }

    File wardrobeThumbnail(Item item) {
        return new File(filesRoot(), "wardrobe-thumbnails/" + item.id() + ".png");
    }

    boolean hasWardrobeModel(Item item) {
        File source = file(item);
        return source.isFile() && (item.bytes() == 0 || item.bytes() == source.length());
    }

    void getWardrobeModel(Item item, IntConsumer progress, Runnable downloaded, Runnable failed) {
        worker.execute(() -> {
            try {
                File source = file(item);
                if (!hasWardrobeModel(item))
                    downloadOne(item, value -> main.post(() -> progress.accept(value)), () -> false);
                restoreBundleHeader(source, item.id());
                main.post(downloaded);
            } catch (Exception error) {
                Log.w("ManagedResources", "Could not download wardrobe model " + item.id(), error);
                main.post(failed);
            }
        });
    }

    // The Octo CDN masks the first 256 bytes using the bundle's catalog name.
    private static void restoreBundleHeader(File file, String id) throws IOException {
        byte[] magic = "UnityFS\0".getBytes(StandardCharsets.US_ASCII);
        try (var bundle = new java.io.RandomAccessFile(file, "rw")) {
            byte[] header = new byte[(int) Math.min(256, bundle.length())];
            bundle.readFully(header);
            if (java.util.Arrays.equals(java.util.Arrays.copyOf(header, magic.length), magic)) return;

            byte[] name = id.getBytes(StandardCharsets.US_ASCII);
            byte[] mask = new byte[name.length * 2];
            for (int index = 0; index < name.length; index++) {
                mask[index * 2] = name[index];
                mask[mask.length - 1 - index * 2] = (byte) ~name[index];
            }
            int seed = 0x9b;
            for (byte value : mask) seed = ((seed >>> 1) | ((seed & 1) << 7)) ^ (value & 255);
            for (int index = 0; index < header.length; index++) header[index] ^= mask[index % mask.length] ^ seed;
            if (!java.util.Arrays.equals(java.util.Arrays.copyOf(header, magic.length), magic))
                throw new IOException("Unsupported wardrobe bundle");
            bundle.seek(0);
            bundle.write(header);
        }
    }

    void download(List<Item> candidates) {
        if (busy) return;
        List<Item> pending = missing(candidates);
        if (pending.isEmpty()) return;
        perform(R.string.resources_downloading, R.string.resources_batch_done, R.string.resources_download_failed,
                () -> downloadBatch(pending));
    }

    void stopDownload() { if (downloading) stopRequested = true; }

    private void downloadBatch(List<Item> pending) {
        int total = pending.size(), processed = 0, failed = 0;
        int reported = -1;
        var unreachable = new HashSet<String>();
        for (Item item : pending) {
            if (stopRequested) break;
            String host = item.url().getAuthority();
            int completed = processed;
            if (unreachable.contains(host)) {
                failed++;
            } else {
                try {
                    downloadOne(item, progress -> setProgress(completed, total, progress), () -> stopRequested);
                } catch (Exception error) {
                    if (stopRequested && error instanceof InterruptedIOException) break;
                    failed++;
                    if (failed <= 5) Log.w("ManagedResources", "Download failed for " + item.id(), error);
                    if (error instanceof UnknownHostException || error instanceof ConnectException
                            || error instanceof java.net.SocketTimeoutException || error instanceof javax.net.ssl.SSLException) {
                        unreachable.add(host);
                    }
                }
            }
            processed++;
            int done = processed, errors = failed;
            int whole = done * 100 / total;
            if (whole == reported) continue;
            reported = whole;
            main.post(() -> {
                batch = new Batch(total, done, errors, false);
                percent = whole;
                changed();
            });
        }
        var result = new Batch(total, processed, failed, processed < total && stopRequested);
        main.post(() -> batch = result);
    }

    private void setProgress(int completed, int total, int current) {
        int overall = (completed * 100 + current) / total;
        if (overall == completed * 100 / total) return;
        main.post(() -> {
            if (percent == overall) return;
            percent = overall;
            changed();
        });
    }

    private void downloadOne(Item item, IntConsumer progress, java.util.function.BooleanSupplier cancelled) throws Exception {
        File target = file(item);
        Files.createDirectories(target.getParentFile().toPath());
        File partial = File.createTempFile(".resource-download", ".tmp", target.getParentFile());
        try {
            transfer(item, partial, progress, cancelled);
            if (!item.original() && item.kind() == Kind.WARDROBE) {
                try (var zip = Files.newInputStream(partial.toPath())) {
                    WardrobePacks.install(context, zip, item.id());
                }
                return;
            }
            if (!item.original()) {
                try (var bundle = new java.io.DataInputStream(Files.newInputStream(partial.toPath()))) {
                    byte[] magic = new byte[8];
                    bundle.readFully(magic);
                    if (!"UnityFS\0".equals(new String(magic, StandardCharsets.US_ASCII)))
                        throw new IOException("Expected an Android Unity AssetBundle");
                }
            }
            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(partial.toPath()); }
    }

    private void transfer(Item item, File destination, IntConsumer update,
                          java.util.function.BooleanSupplier cancelled) throws Exception {
        transfer(item.url(), item.bytes(), destination, update, cancelled);
    }

    static void transfer(URI url, long expectedBytes, File destination, IntConsumer update,
                         java.util.function.BooleanSupplier cancelled) throws Exception {
        HttpURLConnection connection = connect(url);
        try (var input = connection.getInputStream(); var output = Files.newOutputStream(destination.toPath())) {
            long total = expectedBytes > 0 ? expectedBytes : connection.getContentLengthLong();
            long written = 0;
            int lastPercent = -1;
            byte[] buffer = new byte[65536];
            for (int count; (count = input.read(buffer)) != -1;) {
                if (cancelled.getAsBoolean()) throw new InterruptedIOException("Download stopped");
                output.write(buffer, 0, count);
                written += count;
                int progress = total > 0 ? (int) Math.min(100, written * 100 / total) : -1;
                if (progress != lastPercent) {
                    lastPercent = progress;
                    update.accept(progress);
                }
            }
            if (written == 0 || (total > 0 && written != total)) throw new IOException("Incomplete download");
        } finally { connection.disconnect(); }
    }

    private static byte[] fetchCatalog(URI url) throws Exception {
        HttpURLConnection connection = connect(url);
        try (var input = connection.getInputStream()) {
            return catalogBytes(input);
        } finally { connection.disconnect(); }
    }

    private static HttpURLConnection connect(URI url) throws Exception {
        var connection = (HttpURLConnection) url.toURL().openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(25000);
        return connection;
    }

    static URI webUrl(String text) {
        URI url = URI.create(text);
        if (url.getHost() != null && ("https".equalsIgnoreCase(url.getScheme())
                || ("http".equalsIgnoreCase(url.getScheme()) && "127.0.0.1".equals(url.getHost())))) return url;
        throw new IllegalArgumentException("Expected HTTPS resource URL");
    }

    private static byte[] catalogBytes(InputStream input) throws IOException {
        var data = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int count; (count = input.read(buffer)) != -1;) {
            if (data.size() + count > 2 * 1024 * 1024) throw new IOException("Resource catalog is too large");
            data.write(buffer, 0, count);
        }
        return data.toByteArray();
    }

    private static List<Item> readCatalog(InputStream input, URI base, boolean original) throws Exception {
        try (input) {
            JSONArray rows = new JSONObject(new String(catalogBytes(input), StandardCharsets.UTF_8)).getJSONArray("items");
            var items = new LinkedHashMap<String, Item>();
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                Kind kind = Kind.valueOf(row.getString("kind"));
                String id = row.getString("id");
                if (!id.matches("[a-zA-Z0-9_-]+") || (!original && kind == Kind.WARDROBE && !id.matches("[a-z0-9]+"))
                        || (!original && kind == Kind.SCENE && !id.equals("wardrobe-room")))
                    throw new IOException("Unsupported resource ID: " + id);
                String address = row.getString("url");
                URI url = webUrl(base == null ? address : base.resolve(address).toString());
                var item = new Item(kind, id, row.optString("title", id), row.optLong("bytes"), url, original);
                items.put(item.key(), item);
            }
            var result = new ArrayList<>(items.values());
            result.sort(Comparator.comparing(Item::title));
            return result;
        }
    }

    private File filesRoot() { return WardrobePacks.root(context).getParentFile(); }

    private File originalFolder(Kind kind) {
        return new File(filesRoot(), kind == Kind.WARDROBE ? "wardrobe-sources" : "scene-sources");
    }

    private File file(Item item) {
        if (item.original()) return new File(originalFolder(item.kind()), item.id() + ".unity3d");
        if (item.kind() == Kind.SCENE) return new File(filesRoot(), "scene-packs/" + item.id() + ".bundle");
        return new File(WardrobePacks.root(context), item.id());
    }

    private Storage scan() throws IOException {
        var installed = new ArrayList<Item>();
        var outfits = WardrobePacks.root(context).listFiles(file -> file.isDirectory()
                && file.getName().matches("[a-z0-9]+") && new File(file, "models.bundle").isFile());
        if (outfits != null) for (File folder : outfits) {
            String id = folder.getName();
            ModelContacts.Person person = ModelContacts.find(id);
            installed.add(new Item(Kind.WARDROBE, id, person == null ? id : person.name, size(folder), null, false));
        }
        var room = new Item(Kind.SCENE, "wardrobe-room", "", 0, null, false);
        if (file(room).isFile()) installed.add(new Item(room.kind(), room.id(), "", file(room).length(), null, false));
        for (Kind kind : Kind.values()) {
            File[] sources = originalFolder(kind).listFiles((directory, name) -> name.endsWith(".unity3d"));
            if (sources == null) continue;
            for (File source : sources) {
                String id = source.getName().substring(0, source.getName().length() - ".unity3d".length());
                installed.add(new Item(kind, id, id, source.length(), null, true));
            }
        }
        installed.sort(Comparator.comparing(Item::title));
        return new Storage(PhoneClient.open(context).voiceCacheBytes(false), installed);
    }

    private static long size(File file) {
        if (file.isFile()) return file.length();
        File[] children = file.listFiles();
        long bytes = 0;
        if (children != null) for (File child : children) bytes += size(child);
        return bytes;
    }

    private interface Task { void run() throws Exception; }

    private void perform(int start, int success, int failure, Task task) {
        if (busy) return;
        busy = true;
        status = start;
        percent = -1;
        batch = null;
        downloading = start == R.string.resources_downloading;
        stopRequested = false;
        changed();
        worker.execute(() -> {
            int result = success;
            Storage updated = null;
            try { task.run(); }
            catch (Exception error) {
                Log.w("ManagedResources", "Resource operation failed", error);
                result = failure;
            }
            try { updated = scan(); }
            catch (IOException error) { Log.w("ManagedResources", "Resource storage scan failed", error); }
            int outcome = result;
            Storage next = updated;
            main.post(() -> {
                if (next != null) storage = next;
                status = outcome;
                percent = -1;
                busy = false;
                downloading = false;
                changed();
            });
        });
    }
}
