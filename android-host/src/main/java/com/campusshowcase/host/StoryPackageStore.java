package com.campusshowcase.host;

import static com.campusshowcase.host.StoryPackageValidation.hex;
import static com.campusshowcase.host.StoryPackageValidation.sha256;

import android.app.ActivityManager;
import android.content.Context;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class StoryPackageStore {
    static final String REGISTRY_ASSET = "story-assets-v1.json";
    private static final Object LOCK = new Object();
    private static final String ENCOUNTER_PREFIX = "generated_encounter_";
    private static final String WORLD_OWNER = "world-owner";
    private static final Set<Path> PLAYING = new HashSet<>();
    private final Context context;
    private final Path storage;
    private final String world;
    private JSONObject registry;

    StoryPackageStore(Context context) {
        this(context, WorldScope.capture(context).worldId());
    }

    StoryPackageStore(Context context, String world) {
        this.context = context.getApplicationContext();
        this.world = world;
        File directory = context.getExternalFilesDir(null);
        storage = directory == null ? null : directory.toPath().resolve("story-generation").toAbsolutePath().normalize();
    }

    StoryPackageStore(Path storage, JSONObject registry) {
        context = null;
        world = LivingWorld.DEFAULT_WORLD;
        this.storage = storage.toAbsolutePath().normalize();
        this.registry = registry;
    }

    JSONObject readPlaybackScript(Version version) throws IOException, JSONException {
        return StoryPackageValidation.json(versionPath(version.scriptId, version.revisionId).resolve("story.json"));
    }

    Path rollingStorage() throws IOException { return root(); }

    static final class Version {
        final String scriptId, revisionId, scriptRevision, storyInstanceId, title, language;
        final String playbackState, packageStatus;
        final List<String> characters;
        final double durationSeconds, progressSeconds;
        final int audioCount;
        final long importedAt, lastPlayedAt;
        final boolean playing;

        private Version(JSONObject manifest, JSONObject playback, long importedAt, boolean playing)
                throws IOException, JSONException {
            JSONObject metadata = manifest.getJSONObject("metadata");
            scriptId = StoryPackageValidation.string(manifest, "scriptId");
            revisionId = StoryPackageValidation.string(manifest, "revisionId");
            scriptRevision = manifest.isNull("scriptRevision") && StoryPackageValidation.ON_DEVICE_PROVIDER.equals(
                    manifest.getJSONObject("source").optString("providerKind"))
                    ? null : StoryPackageValidation.string(manifest, "scriptRevision");
            storyInstanceId = scriptId + "_" + revisionId;
            title = StoryPackageValidation.string(metadata, "title");
            language = StoryPackageValidation.string(metadata, "language");
            characters = List.copyOf(StoryPackageValidation.strings(metadata.getJSONArray("characters")));
            durationSeconds = StoryPackageValidation.seconds(metadata, "durationSeconds");
            audioCount = manifest.getJSONArray("audio").length();
            this.importedAt = importedAt;
            this.playing = playing;
            lastPlayedAt = playback.optLong("lastPlayedAt");
            progressSeconds = playback.optDouble("progressSeconds", 0d);
            playbackState = playback.optString("playbackState", "Ready");
            packageStatus = "verified";
        }
    }

    Version importPackage(InputStream input) throws IOException {
        synchronized (LOCK) {
            Path incoming = prepareIncoming();
            try {
                Map<String, StoryPackageValidation.FileRecord> entries = extract(input, incoming);
                Path manifestFile = incoming.resolve(StoryPackageValidation.MANIFEST);
                if (!Files.isRegularFile(manifestFile)) throw new IOException("剧情包缺少发布清单");
                JSONObject manifest = StoryPackageValidation.json(manifestFile);
                StoryPackageValidation.validate(incoming, manifest, entries, registry());
                return publish(incoming, manifest);
            } catch (JSONException error) {
                throw new IOException("剧情包 JSON 格式或字段无效", error);
            } finally {
                deleteTree(incoming);
            }
        }
    }

    Version saveGenerated(JSONObject script, JSONObject generation) throws IOException {
        return saveGenerated(script, generation, Map.of());
    }

    Version saveGenerated(JSONObject script, JSONObject generation, Map<String, byte[]> waves) throws IOException {
        if (waves.size() > StoryPackageValidation.MAX_FILES - 3)
            throw new IOException("生成剧情语音文件数量超出限制");
        synchronized (LOCK) {
            Path incoming = prepareIncoming();
            try {
                var entries = new HashMap<String, StoryPackageValidation.FileRecord>();
                JSONObject manifest = generatedManifest(script, generation);
                var files = new JSONArray();
                long totalBytes = 0;
                for (String name : List.of("story.json", "generation.json")) {
                    byte[] bytes = writeDocument(incoming, name, name.equals("story.json") ? script : generation);
                    var file = new StoryPackageValidation.FileRecord(bytes.length, hex(sha256().digest(bytes)));
                    totalBytes += bytes.length;
                    entries.put(name, file);
                    files.put(new JSONObject().put("path", name).put("sizeBytes", file.size()).put("sha256", file.digest()));
                }
                var audio = new JSONArray();
                for (var wave : new TreeMap<>(waves).entrySet()) {
                    byte[] bytes = wave.getValue();
                    var playback = StoryPackageValidation.generatedAudio(bytes);
                    if (!wave.getKey().equals(playback.digest())) throw new IOException("生成语音 SHA-256 不匹配");
                    totalBytes += bytes.length;
                    if (totalBytes > StoryPackageValidation.TOTAL_BYTES) throw new IOException("生成剧情大小超出限制");
                    String name = "voice/" + playback.digest() + ".wav";
                    Path audioPath = incoming.resolve(name);
                    Files.createDirectories(audioPath.getParent());
                    Files.write(audioPath, bytes, StandardOpenOption.CREATE_NEW);
                    entries.put(name, new StoryPackageValidation.FileRecord(bytes.length, playback.digest()));
                    files.put(new JSONObject().put("path", name).put("sizeBytes", bytes.length).put("sha256", playback.digest()));
                    audio.put(playback.manifest(name, bytes.length));
                }
                manifest.put("files", files);
                manifest.put("audio", audio);
                StoryPackageValidation.validateOnDevice(incoming, manifest, entries, registry());
                if (totalBytes + writeDocument(incoming, StoryPackageValidation.MANIFEST, manifest).length
                        > StoryPackageValidation.TOTAL_BYTES) throw new IOException("生成剧情大小超出限制");
                return publish(incoming, manifest);
            } catch (JSONException error) {
                throw new IOException("生成剧情的 JSON 格式或字段无效", error);
            } finally {
                deleteTree(incoming);
            }
        }
    }

    private Path prepareIncoming() throws IOException {
        Path root = root();
        Files.createDirectories(root);
        cleanTemporaryDirectories(root, ".import-*");
        cleanTemporaryDirectories(root, ".deleted-*");
        return Files.createTempDirectory(root, ".import-");
    }

    private Version publish(Path incoming, JSONObject manifest) throws IOException, JSONException {
        Path target = versionPath(StoryPackageValidation.string(manifest, "scriptId"),
                StoryPackageValidation.string(manifest, "revisionId"));
        if (Files.exists(target)) {
            Path manifestFile = incoming.resolve(StoryPackageValidation.MANIFEST);
            Path publishedManifest = target.resolve(StoryPackageValidation.MANIFEST);
            if (!belongsToWorld(target) || !Files.isRegularFile(publishedManifest)
                    || Files.size(publishedManifest) != Files.size(manifestFile)
                    || !Arrays.equals(Files.readAllBytes(manifestFile), Files.readAllBytes(publishedManifest)))
                throw new IOException("设备已保存同一版本号的不同剧情包");
            return readVersion(target);
        }
        Files.createDirectories(target.getParent());
        if (!world.equals(LivingWorld.DEFAULT_WORLD))
            Files.write(incoming.resolve(WORLD_OWNER), world.getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(incoming, FileTime.fromMillis(System.currentTimeMillis()));
        Files.move(incoming, target, StandardCopyOption.ATOMIC_MOVE);
        return readVersion(target);
    }

    private static byte[] writeDocument(Path directory, String name, JSONObject document)
            throws IOException {
        byte[] bytes = document.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > StoryPackageValidation.entryLimit(name)) throw new IOException("生成剧情文件超出大小限制 " + name);
        Files.write(directory.resolve(name), bytes, StandardOpenOption.CREATE_NEW);
        return bytes;
    }

    private static JSONObject generatedManifest(JSONObject script, JSONObject generation) throws IOException, JSONException {
        var actors = new LinkedHashSet<StoryPackageValidation.Actor>();
        var cast = new LinkedHashSet<String>();
        var assets = new LinkedHashSet<String>();
        var backgrounds = new LinkedHashSet<String>();
        var cameras = new LinkedHashSet<String>();
        for (JSONObject row : StoryPackageValidation.objects(script.getJSONArray("actors"))) {
            String role = StoryPackageValidation.string(row, "characterId");
            String outfit = StoryPackageValidation.string(row, "outfitId");
            actors.add(new StoryPackageValidation.Actor(role, outfit));
            cast.add(role);
            assets.add("character." + outfit);
        }
        JSONObject scene = script.optJSONObject("scene");
        if (scene != null && !scene.isNull("backgroundSourceId"))
            backgrounds.add("background." + StoryPackageValidation.string(scene, "backgroundSourceId"));
        if (scene != null && !scene.isNull("runtimeSceneId"))
            backgrounds.add(StoryPackageValidation.string(scene, "runtimeSceneId"));
        for (JSONObject track : StoryPackageValidation.objects(script.getJSONArray("tracks"))) {
            String type = StoryPackageValidation.string(track, "type");
            for (JSONObject event : StoryPackageValidation.objects(track.getJSONArray("events"))) {
                if (event.isNull("runtimeAssetId")) continue;
                String asset = StoryPackageValidation.string(event, "runtimeAssetId");
                assets.add(asset);
                if ("background".equals(type)) backgrounds.add(asset);
                if ("camera".equals(type)) cameras.add(asset);
            }
        }
        assets.addAll(backgrounds);
        var outfits = new JSONArray();
        for (var actor : actors) {
            outfits.put(new JSONObject().put("characterId", actor.characterId()).put("outfitId", actor.outfitId()));
        }
        var source = new JSONObject();
        for (String field : List.of("generationId", "modelId", "providerKind", "generatedAt")) {
            source.put(field, StoryPackageValidation.string(generation, field));
        }
        if (generation.has("encounterId")) source.put("encounterId", generation.getString("encounterId"));
        var metadata = new JSONObject().put("title", StoryPackageValidation.string(script, "title"))
                .put("language", StoryPackageValidation.string(generation.getJSONObject("request"), "language"))
                .put("characters", new JSONArray(cast))
                .put("durationSeconds", StoryPackageValidation.seconds(generation.getJSONObject("timing"), "durationSeconds"));
        String version = StoryPackageValidation.VERSION;
        return new JSONObject().put("scriptId", StoryPackageValidation.string(script, "scriptId"))
                .put("revisionId", StoryPackageValidation.string(generation, "revisionId"))
                .put("packageVersion", version).put("schemaVersion", version).put("sourceKind", "generated")
                .put("source", source).put("metadata", metadata)
                .put("requirements", new JSONObject().put("minimumStoryRuntimeVersion", version))
                .put("dependencies", new JSONObject().put("actorOutfits", outfits).put("assetIds", new JSONArray(assets))
                        .put("backgroundIds", new JSONArray(backgrounds)).put("cameraIds", new JSONArray(cameras)));
    }

    List<Version> list() throws IOException {
        synchronized (LOCK) {
            Path stories = root().resolve("stories");
            if (!Files.isDirectory(stories)) return List.of();
            var versions = new ArrayList<Version>();
            try (var scripts = Files.newDirectoryStream(stories)) {
                for (Path script : scripts) {
                    if (!Files.isDirectory(script) || !StoryPackageValidation.validScript(script.getFileName().toString()))
                        continue;
                    if (script.getFileName().toString().startsWith(ENCOUNTER_PREFIX)) continue;
                    try (var revisions = Files.newDirectoryStream(script)) {
                        for (Path revision : revisions) {
                            if (StoryPackageValidation.validRevision(revision.getFileName().toString())
                                    && Files.isRegularFile(revision.resolve(StoryPackageValidation.MANIFEST))
                                    && belongsToWorld(revision))
                                versions.add(readVersion(revision));
                        }
                    }
                }
            }
            versions.sort(Comparator.comparingLong((Version value) -> value.importedAt).reversed()
                    .thenComparing(value -> value.scriptId).thenComparing(value -> value.revisionId));
            return versions;
        }
    }

    Version find(String scriptId, String revisionId) throws IOException {
        synchronized (LOCK) {
            Path version = versionPath(scriptId, revisionId);
            return Files.isRegularFile(version.resolve(StoryPackageValidation.MANIFEST))
                    && belongsToWorld(version) ? readVersion(version) : null;
        }
    }

    private boolean belongsToWorld(Path version) throws IOException {
        var owner = version.resolve(WORLD_OWNER);
        return world.equals(Files.isRegularFile(owner)
                ? new String(Files.readAllBytes(owner), StandardCharsets.UTF_8) : LivingWorld.DEFAULT_WORLD);
    }

    void pruneEncounterBeats(String encounter, String keepScript) throws IOException {
        synchronized (LOCK) {
            Path stories = root().resolve("stories");
            if (!Files.isDirectory(stories)) return;
            try (var scripts = Files.newDirectoryStream(stories, ENCOUNTER_PREFIX + "*")) {
                for (Path script : scripts) {
                    if (!Files.isDirectory(script) || keepScript.equals(script.getFileName().toString())) continue;
                    try (var revisions = Files.newDirectoryStream(script)) {
                        for (Path revision : revisions) {
                            Path manifest = revision.resolve(StoryPackageValidation.MANIFEST);
                            if (!Files.isRegularFile(manifest) || !belongsToWorld(revision)) continue;
                            JSONObject source = StoryPackageValidation.json(manifest).getJSONObject("source");
                            if (!encounter.equals(source.optString("encounterId"))) continue;
                            Version version = readVersion(revision);
                            if (!version.playing) {
                                delete(version);
                                Files.deleteIfExists(playbackPath(version.scriptId, version.revisionId));
                            }
                        }
                    }
                    try (var remaining = Files.newDirectoryStream(script)) {
                        if (remaining.iterator().hasNext()) continue;
                    }
                    Files.deleteIfExists(script);
                }
            } catch (JSONException invalid) {
                throw new IOException("偶遇剧情包清单无效", invalid);
            }
        }
    }

    void deleteEncounterBeat(String scriptId, String revisionId) throws IOException {
        synchronized (LOCK) {
            if (!scriptId.startsWith(ENCOUNTER_PREFIX)) throw new IOException("偶遇剧情标识无效");
            Version version = find(scriptId, revisionId);
            if (version == null || version.playing) return;
            delete(version);
            Path playback = playbackPath(scriptId, revisionId);
            Files.deleteIfExists(playback);
            for (Path parent : List.of(versionPath(scriptId, revisionId).getParent(), playback.getParent())) {
                if (!Files.isDirectory(parent)) continue;
                try (var remaining = Files.newDirectoryStream(parent)) {
                    if (remaining.iterator().hasNext()) continue;
                }
                Files.delete(parent);
            }
        }
    }

    void markPlaying(Version version) throws IOException {
        synchronized (LOCK) {
            Path path = versionPath(version.scriptId, version.revisionId);
            if (!Files.isRegularFile(path.resolve(StoryPackageValidation.MANIFEST)))
                throw new IOException("所选剧情版本已不存在");
            updateState(version, version.progressSeconds, "Loading", System.currentTimeMillis());
            PLAYING.add(path);
        }
    }

    void markStopped(Version version) throws IOException {
        synchronized (LOCK) {
            Path path = versionPath(version.scriptId, version.revisionId);
            PLAYING.remove(path);
            JSONObject playback = readPlayback(version.scriptId, version.revisionId);
            String state = playback.optString("playbackState", "Ready");
            if (activePlayback(state))
                updateState(version, playback.optDouble("progressSeconds", 0), "Stopped", 0);
        }
    }

    void updateProgress(Version version, double currentSeconds, String state) throws IOException {
        synchronized (LOCK) {
            if (!Double.isFinite(currentSeconds) || currentSeconds < 0 || state == null || state.isEmpty())
                throw new IOException("剧情进度无效");
            updateState(version, currentSeconds, state, 0);
        }
    }

    void delete(Version version) throws IOException {
        synchronized (LOCK) {
            Path path = versionPath(version.scriptId, version.revisionId);
            if (!Files.isDirectory(path)) return;
            if (isPlaying(path, readPlayback(version.scriptId, version.revisionId)))
                throw new IOException("请先退出正在播放的剧情版本");
            Path trash = Files.createTempDirectory(root(), ".deleted-");
            try {
                Files.move(path, trash.resolve("revision"), StandardCopyOption.ATOMIC_MOVE);
            } finally {
                deleteTree(trash);
            }
        }
    }

    private Path root() throws IOException {
        if (storage == null) throw new IOException("应用的剧情存储目录不可用");
        return storage;
    }

    private JSONObject registry() throws IOException, JSONException {
        if (registry == null) {
            try (var input = context.getAssets().open(REGISTRY_ASSET)) {
                var bytes = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
                registry = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            }
        }
        return registry;
    }

    private Path versionPath(String scriptId, String revisionId) throws IOException {
        if (!StoryPackageValidation.validScript(scriptId) || !StoryPackageValidation.validRevision(revisionId))
            throw new IOException("剧情或版本标识无效");
        return root().resolve("stories").resolve(scriptId).resolve(revisionId);
    }

    private Path playbackPath(String scriptId, String revisionId) throws IOException {
        versionPath(scriptId, revisionId);
        return root().resolve("index").resolve(scriptId).resolve(revisionId + ".json");
    }

    private Version readVersion(Path version) throws IOException {
        try {
            String scriptId = version.getParent().getFileName().toString();
            String revisionId = version.getFileName().toString();
            JSONObject manifest = StoryPackageValidation.json(version.resolve(StoryPackageValidation.MANIFEST));
            if (!scriptId.equals(manifest.optString("scriptId")) || !revisionId.equals(manifest.optString("revisionId")))
                throw new IOException("已保存剧情版本与其目录不一致");
            JSONObject playback = readPlayback(scriptId, revisionId);
            return new Version(manifest, playback, Files.getLastModifiedTime(version).toMillis(), isPlaying(version, playback));
        } catch (JSONException error) {
            throw new IOException("已保存的剧情清单无效", error);
        }
    }

    private boolean isPlaying(Path path, JSONObject playback) {
        if (PLAYING.contains(path)) return true;
        if (!PLAYING.isEmpty() || context == null || !activePlayback(playback.optString("playbackState"))) return false;

        // The presentation process can outlive the host and its in-memory pins.
        var manager = context.getSystemService(ActivityManager.class);
        var processes = manager == null ? null : manager.getRunningAppProcesses();
        if (processes == null) return false;
        String presentation = context.getPackageName() + ":presentation";
        int uid = context.getApplicationInfo().uid;
        return processes.stream().anyMatch(process -> process.uid == uid && presentation.equals(process.processName));
    }

    private static boolean activePlayback(String state) {
        return switch (state) {
            case "Loading", "Playing", "Paused", "WaitingForChoice" -> true;
            default -> false;
        };
    }

    private JSONObject readPlayback(String scriptId, String revisionId) throws IOException {
        Path path = playbackPath(scriptId, revisionId);
        if (!Files.exists(path)) return new JSONObject();
        try {
            return StoryPackageValidation.json(path);
        } catch (JSONException error) {
            throw new IOException("本地剧情进度索引无效", error);
        }
    }

    private void updateState(Version version, double seconds, String state, long playedAt) throws IOException {
        Path path = playbackPath(version.scriptId, version.revisionId);
        Files.createDirectories(path.getParent());
        JSONObject values = readPlayback(version.scriptId, version.revisionId);
        try {
            values.put("scriptId", version.scriptId);
            values.put("scriptRevisionId", version.revisionId);
            values.put("storyInstanceId", version.storyInstanceId);
            values.put("progressSeconds", seconds);
            values.put("playbackState", state);
            if (playedAt != 0) values.put("lastPlayedAt", playedAt);
            Path temporary = Files.createTempFile(path.getParent(), ".progress-", ".tmp");
            try {
                Files.write(temporary, values.toString().getBytes(StandardCharsets.UTF_8));
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (JSONException error) {
            throw new IOException("无法写入剧情进度索引", error);
        }
    }

    private static Map<String, StoryPackageValidation.FileRecord> extract(InputStream input, Path into) throws IOException {
        var entries = new HashMap<String, StoryPackageValidation.FileRecord>();
        byte[] buffer = new byte[32768];
        long total = 0;
        try (var zip = new ZipInputStream(new FilterInputStream(input) {
            @Override public void close() {}
        })) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                long limit = StoryPackageValidation.entryLimit(name);
                if (entry.isDirectory() || entries.containsKey(name) || entries.size() == StoryPackageValidation.MAX_FILES
                        || entry.getSize() > limit)
                    throw new IOException("剧情包文件数量、大小或路径无效 " + name);
                var path = into.resolve(name);
                Files.createDirectories(path.getParent());
                MessageDigest digest = sha256();
                long fileBytes = 0;
                try (var output = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW)) {
                    int count;
                    while ((count = zip.read(buffer)) != -1) {
                        fileBytes += count;
                        total += count;
                        if (fileBytes > limit || total > StoryPackageValidation.TOTAL_BYTES)
                            throw new IOException("剧情包展开后超出大小限制");
                        output.write(buffer, 0, count);
                        digest.update(buffer, 0, count);
                    }
                }
                if (fileBytes == 0) throw new IOException("剧情包含有空文件 " + name);
                entries.put(name, new StoryPackageValidation.FileRecord(fileBytes, hex(digest.digest())));
                zip.closeEntry();
            }
        }
        return entries;
    }

    private static void cleanTemporaryDirectories(Path root, String glob) throws IOException {
        try (DirectoryStream<Path> staging = Files.newDirectoryStream(root, glob)) {
            for (Path path : staging) deleteTree(path);
        }
    }

    static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var descendants = Files.walk(root)) {
            for (Path path : descendants.sorted(Comparator.reverseOrder()).toArray(Path[]::new))
                Files.delete(path);
        }
    }
}
