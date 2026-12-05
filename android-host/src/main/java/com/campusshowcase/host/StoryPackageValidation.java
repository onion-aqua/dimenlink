package com.campusshowcase.host;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class StoryPackageValidation {
    static final String MANIFEST = "story-package.json";
    static final long TOTAL_BYTES = 256L << 20;
    static final long WAV_BYTES = 24L << 20;
    static final int MAX_FILES = 256;
    static final String VERSION = "1.0.0";
    static final String ON_DEVICE_PROVIDER = "android_chat_llm";
    private static final Pattern SCRIPT = Pattern.compile("generated_[A-Za-z0-9_-]{1,54}");
    private static final Pattern REVISION = Pattern.compile("rev_[a-f0-9]{32}");
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern VOICE = Pattern.compile("voice/[0-9a-f]{64}\\.wav");
    private static final Set<String> NODES = Set.of("dialogue", "narration", "choice", "state_change", "wait", "end");
    private static final Set<String> TRACKS = Set.of("background", "actor_layout", "body_motion", "face_motion",
            "expression", "voice", "bgm", "sfx", "camera", "effect", "actor_behavior", "transition");
    private static final Set<String> ACTOR_TRACKS = Set.of("actor_layout", "body_motion", "face_motion",
            "expression", "actor_behavior");

    record FileRecord(long size, String digest) {}
    record Actor(String characterId, String outfitId) {}
    record Audio(String digest, int rate, int channels, int frames, double duration) {
        JSONObject reference() throws JSONException {
            return new JSONObject().put("audioId", digest).put("sha256", digest).put("sampleRate", rate)
                    .put("channels", channels).put("frameCount", frames).put("durationSeconds", duration);
        }

        JSONObject manifest(String path, long size) throws JSONException {
            return new JSONObject().put("path", path).put("sha256", digest).put("sizeBytes", size)
                    .put("sampleRate", rate).put("channels", channels).put("bitsPerSample", 16)
                    .put("sampleCount", frames).put("durationSeconds", duration);
        }
    }

    static boolean validScript(String id) { return id != null && SCRIPT.matcher(id).matches(); }
    static boolean validRevision(String id) { return id != null && REVISION.matcher(id).matches(); }
    static boolean isVoice(String path) { return VOICE.matcher(path).matches(); }

    static long entryLimit(String path) throws IOException {
        if (path.equals(MANIFEST)) return 512L << 10;
        if (path.equals("story.json") || path.equals("generation.json")) return 16L << 20;
        if (isVoice(path)) return WAV_BYTES;
        throw new IOException("剧情包含有无效文件路径 " + path);
    }

    static JSONObject json(Path path) throws IOException, JSONException {
        return new JSONObject(new String(Files.readAllBytes(path), StandardCharsets.UTF_8));
    }

    static void validate(Path root, JSONObject manifest, Map<String, FileRecord> extracted, JSONObject registry)
            throws IOException, JSONException {
        validate(root, manifest, extracted, registry, false);
    }

    static void validateOnDevice(Path root, JSONObject manifest, Map<String, FileRecord> extracted, JSONObject registry)
            throws IOException, JSONException {
        validate(root, manifest, extracted, registry, true);
    }

    private static void validate(Path root, JSONObject manifest, Map<String, FileRecord> extracted, JSONObject registry,
                                 boolean onDevice) throws IOException, JSONException {
        String scriptId = string(manifest, "scriptId");
        String revisionId = string(manifest, "revisionId");
        String contentId = optional(manifest, "scriptRevision");
        boolean validContentId = onDevice
                ? contentId == null && ON_DEVICE_PROVIDER.equals(string(manifest.getJSONObject("source"), "providerKind"))
                : contentId != null && contentId.startsWith("sha256:") && DIGEST.matcher(contentId.substring(7)).matches();
        require(validScript(scriptId) && validRevision(revisionId) && validContentId, "剧情版本标识无效");
        require(VERSION.equals(string(manifest, "packageVersion")) && VERSION.equals(string(manifest, "schemaVersion"))
                && VERSION.equals(string(manifest.getJSONObject("requirements"), "minimumStoryRuntimeVersion")),
                "该剧情包需要其他剧情运行时版本");
        require("generated".equals(string(manifest, "sourceKind")), "仅支持导入生成剧情");

        var declared = new HashSet<String>();
        for (JSONObject row : objects(manifest.getJSONArray("files"))) {
            String path = string(row, "path");
            FileRecord actual = extracted.get(path);
            require(!MANIFEST.equals(path) && declared.add(path) && actual != null
                    && integer(row, "sizeBytes") == actual.size && string(row, "sha256").equals(actual.digest),
                    "文件大小或 SHA-256 不匹配 " + path);
        }
        require(declared.contains("story.json") && declared.contains("generation.json")
                && declared.size() == extracted.size() - (onDevice ? 0 : 1), "剧情包的清单与文件不一致");

        var audio = new HashMap<String, Audio>();
        for (JSONObject row : objects(manifest.getJSONArray("audio"))) {
            String path = string(row, "path");
            FileRecord actual = extracted.get(path);
            require(isVoice(path) && actual != null && !audio.containsKey(path)
                    && path.equals("voice/" + actual.digest + ".wav")
                    && actual.size == integer(row, "sizeBytes") && actual.digest.equals(string(row, "sha256"))
                    && integer(row, "bitsPerSample") == 16, "语音文件声明无效 " + path);
            Audio wav;
            try (var stream = new DataInputStream(Files.newInputStream(root.resolve(path)))) {
                wav = readAudio(stream, actual.size, actual.digest, path);
            }
            require(wav.rate == integer(row, "sampleRate") && wav.channels == integer(row, "channels")
                    && wav.frames == integer(row, "sampleCount")
                    && Math.abs(wav.duration - seconds(row, "durationSeconds")) <= 1d / wav.rate,
                    "语音采样参数不匹配 " + path);
            audio.put(path, wav);
        }
        require(declared.stream().filter(StoryPackageValidation::isVoice).allMatch(audio::containsKey),
                "剧情包含有未登记的 WAV");

        JSONObject story = json(root.resolve("story.json"));
        JSONObject generation = json(root.resolve("generation.json"));
        require(scriptId.equals(string(story, "scriptId")) && scriptId.equals(string(generation, "scriptId"))
                && revisionId.equals(string(generation, "revisionId"))
                && java.util.Objects.equals(contentId, optional(story, "scriptRevision"))
                && java.util.Objects.equals(contentId, optional(generation, "scriptRevision"))
                && VERSION.equals(string(story, "schemaVersion"))
                && "generated".equals(string(story, "sourceKind")), "剧情内容与发布版本不一致");
        validateProvenance(story, generation, manifest);
        validateStory(story, manifest, registry, audio);
    }

    private static void validateProvenance(JSONObject story, JSONObject generation, JSONObject manifest)
            throws IOException, JSONException {
        JSONObject source = manifest.getJSONObject("source");
        for (String key : List.of("generationId", "modelId", "providerKind", "generatedAt")) {
            require(string(source, key).equals(string(generation, key)), "发布清单的生成来源不匹配 " + key);
        }
        require(string(story.getJSONObject("generation"), "generationId").equals(string(generation, "generationId")),
                "剧情与生成记录的来源标识不一致");
        generation.getJSONArray("sourceEvidence");
        JSONObject metadata = manifest.getJSONObject("metadata");
        require(string(metadata, "language").equals(string(generation.getJSONObject("request"), "language"))
                && seconds(metadata, "durationSeconds") == seconds(generation.getJSONObject("timing"), "durationSeconds"),
                "发布清单的语言或时长不一致");
    }

    private static void validateStory(JSONObject story, JSONObject manifest, JSONObject registry, Map<String, Audio> audio)
            throws IOException, JSONException {
        var actors = new HashMap<String, Actor>();
        var assets = new HashSet<String>();
        var cast = new LinkedHashSet<String>();
        for (JSONObject row : objects(story.getJSONArray("actors"))) {
            String slot = string(row, "slotId");
            var actor = new Actor(string(row, "characterId"), string(row, "outfitId"));
            require(!"{user}".equals(slot) && actors.put(slot, actor) == null, "剧情演员槽重复或无效 " + slot);
            String id = "character." + actor.outfitId;
            checkAsset(registry, id, "character", actor.characterId, actor);
            cast.add(actor.characterId);
            assets.add(id);
        }
        JSONObject metadata = manifest.getJSONObject("metadata");
        require(!actors.isEmpty() && cast.equals(strings(metadata.getJSONArray("characters")))
                && story.getString("title").equals(string(metadata, "title")), "剧情演员表或标题不匹配");
        string(metadata, "language");
        seconds(metadata, "durationSeconds");

        var backgrounds = new HashSet<String>();
        var cameras = new HashSet<String>();
        JSONObject scene = story.optJSONObject("scene");
        String background = scene == null ? null : optional(scene, "backgroundSourceId");
        if (background != null) {
            String id = "background." + background;
            checkAsset(registry, id, "background", background, null);
            backgrounds.add(id);
            assets.add(id);
        }
        String stage = scene == null ? null : optional(scene, "runtimeSceneId");
        if (stage != null) {
            checkAsset(registry, stage, "scene", null, null);
            backgrounds.add(stage);
            assets.add(stage);
        }
        var trackIds = new HashSet<String>();
        var eventIds = new HashSet<String>();
        var voiceActors = new HashMap<String, String>();
        var usedAudio = new HashSet<String>();
        for (JSONObject track : objects(story.getJSONArray("tracks"))) {
            String type = string(track, "type");
            String slot = optional(track, "actorSlotId");
            Actor actor = actors.get(slot);
            require(TRACKS.contains(type) && trackIds.add(string(track, "trackId"))
                    && (slot == null ? !ACTOR_TRACKS.contains(type) : actor != null), "剧情轨道或角色绑定无效");
            for (JSONObject event : objects(track.getJSONArray("events"))) {
                String eventId = string(event, "eventId");
                require(eventIds.add(eventId), "剧情事件重复 " + eventId);
                seconds(event, "startSeconds");
                string(event, "branchScope");
                optionalSeconds(event, "durationSeconds");
                optionalSeconds(event, "transitionSeconds");
                optionalSeconds(event, "clipInSeconds");
                JSONObject data = event.optJSONObject("data");
                JSONObject generated = data == null ? null : data.optJSONObject("generatedVoice");
                if (generated != null) {
                    require("voice".equals(type) && actor != null, "生成语音缺少有效演员绑定");
                    String digest = string(generated, "sha256");
                    String path = "voice/" + digest + ".wav";
                    Audio wav = audio.get(path);
                    require(wav != null && digest.equals(string(generated, "audioId"))
                            && wav.rate == integer(generated, "sampleRate")
                            && wav.channels == integer(generated, "channels")
                            && wav.frames == integer(generated, "frameCount")
                            && Math.abs(wav.duration - seconds(generated, "durationSeconds")) <= 1d / wav.rate
                            && Math.abs(wav.duration - seconds(event, "durationSeconds")) <= 1d / wav.rate,
                            "剧情引用了缺失或不匹配的语音 " + eventId);
                    usedAudio.add(path);
                }
                String runtime = optional(event, "runtimeAssetId");
                String source = optional(event, "sourceAssetId");
                if (runtime != null) {
                    checkAsset(registry, runtime, type, source, actor);
                    assets.add(runtime);
                    if ("background".equals(type)) backgrounds.add(runtime);
                    if ("camera".equals(type)) cameras.add(runtime);
                } else if (generated == null && (Set.of("body_motion", "face_motion", "expression", "voice",
                        "sfx", "background", "camera").contains(type))) {
                    throw new IOException("剧情事件缺少注册资源 " + eventId);
                }
                if ("voice".equals(type)) voiceActors.put(eventId, slot);
            }
        }
        require(usedAudio.equals(audio.keySet()), "剧情中的语音引用与发布清单不一致");

        JSONObject dependencies = manifest.getJSONObject("dependencies");
        var declaredActors = new HashSet<Actor>();
        for (JSONObject row : objects(dependencies.getJSONArray("actorOutfits"))) {
            require(declaredActors.add(new Actor(string(row, "characterId"), string(row, "outfitId"))),
                    "发布清单含重复服装绑定");
        }
        require(declaredActors.equals(new HashSet<>(actors.values()))
                && backgrounds.equals(strings(dependencies.getJSONArray("backgroundIds")))
                && cameras.equals(strings(dependencies.getJSONArray("cameraIds")))
                && assets.equals(strings(dependencies.getJSONArray("assetIds"))), "发布清单与剧情资源依赖不一致");
        validateGraph(story, actors, voiceActors);
    }

    private static void checkAsset(JSONObject registry, String id, String type, String source, Actor actor)
            throws IOException, JSONException {
        JSONObject binding = registry.optJSONObject(id);
        require(binding != null && type.equals(string(binding, "type"))
                && (source == null || source.equals(string(binding, "sourceAssetId"))), "此版本缺少剧情资源 " + id);
        Set<String> roles = strings(binding.getJSONArray("characterIds"));
        Set<String> outfits = strings(binding.getJSONArray("outfitIds"));
        require((roles.isEmpty() || actor != null && roles.contains(actor.characterId))
                && (outfits.isEmpty() || actor != null && outfits.contains(actor.outfitId)),
                "剧情资源和角色服装不兼容 " + id);
    }

    private static void validateGraph(JSONObject story, Map<String, Actor> actors, Map<String, String> voices)
            throws IOException, JSONException {
        var nodes = new HashMap<String, JSONObject>();
        var graph = new HashMap<String, Set<String>>();
        var incoming = new HashMap<String, Integer>();
        for (JSONObject node : objects(story.getJSONArray("nodes"))) {
            String id = string(node, "nodeId");
            String type = string(node, "type");
            require(nodes.put(id, node) == null && NODES.contains(type), "剧情节点无效 " + id);
            string(node, "branchScope");
            seconds(node, "sourceTimeSeconds");
            optionalSeconds(node, "durationSeconds");
            String speaker = optional(node, "speakerSlotId");
            require(!"dialogue".equals(type) || actors.containsKey(speaker) || "{user}".equals(speaker),
                    "对白角色未声明 " + id);
            String voice = optional(node, "voiceEventId");
            require(voice == null || voices.containsKey(voice) && java.util.Objects.equals(voices.get(voice), speaker),
                    "对白语音引用无效 " + id);
            graph.put(id, new HashSet<>());
            incoming.put(id, 0);
        }
        require(nodes.containsKey(string(story, "entryNodeId")), "剧情入口节点不存在");
        for (Map.Entry<String, JSONObject> node : nodes.entrySet()) {
            String next = optional(node.getValue(), "nextNodeId");
            if (next != null) addLink(graph, incoming, node.getKey(), next);
        }
        var choices = new HashMap<String, String>();
        for (JSONObject choice : objects(story.getJSONArray("choices"))) {
            String id = string(choice, "choiceId");
            String from = string(choice, "nodeId");
            require(nodes.containsKey(from) && "choice".equals(nodes.get(from).getString("type"))
                    && choices.put(id, from) == null, "剧情选择项无效 " + id);
            String target = optional(choice, "targetNodeId");
            if (target != null) addLink(graph, incoming, from, target);
        }
        for (JSONObject edge : objects(story.getJSONArray("edges"))) {
            String from = string(edge, "fromNodeId");
            String choice = optional(edge, "choiceId");
            require(choice == null || from.equals(choices.get(choice)), "剧情链接的选择项无效");
            addLink(graph, incoming, from, string(edge, "toNodeId"));
        }
        var queue = new ArrayDeque<String>();
        incoming.forEach((id, count) -> { if (count == 0) queue.add(id); });
        int visited = 0;
        while (!queue.isEmpty()) {
            for (String to : graph.get(queue.remove())) {
                int count = incoming.get(to) - 1;
                incoming.put(to, count);
                if (count == 0) queue.add(to);
            }
            visited++;
        }
        require(visited == nodes.size(), "剧情图含循环链接");
    }

    private static void addLink(Map<String, Set<String>> graph, Map<String, Integer> incoming, String from, String to)
            throws IOException {
        require(graph.containsKey(from) && graph.containsKey(to), "剧情链接指向未知节点 " + to);
        if (graph.get(from).add(to)) incoming.put(to, incoming.get(to) + 1);
    }

    static JSONObject generatedVoice(byte[] bytes) throws IOException, JSONException {
        return generatedAudio(bytes).reference();
    }

    static Audio generatedAudio(byte[] bytes) throws IOException {
        require(bytes != null && bytes.length >= 44 && bytes.length <= WAV_BYTES, "生成语音 WAV 大小无效");
        try (var stream = new DataInputStream(new ByteArrayInputStream(bytes))) {
            return readAudio(stream, bytes.length, hex(sha256().digest(bytes)), "生成语音");
        }
    }

    private static Audio readAudio(DataInputStream stream, long length, String digest, String label) throws IOException {
        require(length >= 44 && stream.readInt() == 0x52494646 && unsignedInt(stream) + 8 == length
                && stream.readInt() == 0x57415645, "文件不是完整的 RIFF WAV " + label);
        int rate = 0;
        int channels = 0;
        long dataBytes = -1;
        long remaining = length - 12;
        while (remaining >= 8) {
            int chunk = stream.readInt();
            long size = unsignedInt(stream);
            long padded = size + (size & 1);
            remaining -= 8;
            require(padded <= remaining, "WAV 区块不完整 " + label);
            int rawBytes = (int)padded;
            if (chunk == 0x666d7420) {
                require(size >= 16 && rate == 0 && unsignedShort(stream) == 1, "WAV 必须是 PCM");
                channels = unsignedShort(stream);
                long frequency = unsignedInt(stream);
                long byteRate = unsignedInt(stream);
                int alignment = unsignedShort(stream);
                require(frequency >= 8000 && frequency <= 96000 && (channels == 1 || channels == 2)
                        && alignment == channels * 2 && byteRate == frequency * alignment
                        && unsignedShort(stream) == 16, "WAV 采样格式无效");
                rate = (int)frequency;
                rawBytes -= 16;
            } else if (chunk == 0x64617461) {
                require(dataBytes < 0, "WAV 存在多个数据区块");
                dataBytes = size;
            }
            require(stream.skipBytes(rawBytes) == rawBytes, "WAV 区块不完整 " + label);
            remaining -= padded;
        }
        require(rate > 0 && dataBytes > 0 && remaining == 0 && dataBytes % (channels * 2L) == 0,
                "WAV 缺少完整采样数据");
        int frames = (int)(dataBytes / (channels * 2));
        return new Audio(digest, rate, channels, frames, (double)frames / rate);
    }

    private static long unsignedInt(DataInputStream stream) throws IOException {
        return Integer.toUnsignedLong(Integer.reverseBytes(stream.readInt()));
    }

    private static int unsignedShort(DataInputStream stream) throws IOException {
        return Short.toUnsignedInt(Short.reverseBytes(stream.readShort()));
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] result = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; ++i) {
            int value = bytes[i] & 255;
            result[2 * i] = digits[value >>> 4];
            result[2 * i + 1] = digits[value & 15];
        }
        return new String(result);
    }

    static List<JSONObject> objects(JSONArray value) throws JSONException {
        var result = new ArrayList<JSONObject>();
        for (int i = 0; i < value.length(); ++i) result.add(value.getJSONObject(i));
        return result;
    }

    static Set<String> strings(JSONArray value) throws IOException, JSONException {
        var result = new LinkedHashSet<String>();
        for (int i = 0; i < value.length(); ++i) {
            Object item = value.get(i);
            require(item instanceof String && !((String)item).trim().isEmpty() && result.add((String)item),
                    "发布清单含无效或重复的标识");
        }
        return result;
    }

    static String string(JSONObject source, String key) throws IOException, JSONException {
        String value = optional(source, key);
        require(value != null, "剧情包缺少字段 " + key);
        return value;
    }

    private static String optional(JSONObject source, String key) throws IOException {
        Object value = source.opt(key);
        if (value == null || value == JSONObject.NULL) return null;
        require(value instanceof String && !((String)value).trim().isEmpty(), "剧情字段无效 " + key);
        return (String)value;
    }

    private static long integer(JSONObject source, String key) throws IOException, JSONException {
        Object value = source.get(key);
        require(value instanceof Number, "剧情包数值无效 " + key);
        Number number = (Number)value;
        require(number.doubleValue() == number.longValue() && number.longValue() >= 0, "剧情包整数无效 " + key);
        return number.longValue();
    }

    static double seconds(JSONObject source, String key) throws IOException, JSONException {
        Object value = source.get(key);
        require(value instanceof Number && Double.isFinite(((Number)value).doubleValue())
                && ((Number)value).doubleValue() >= 0, "剧情时间无效 " + key);
        return ((Number)value).doubleValue();
    }

    private static void optionalSeconds(JSONObject source, String key) throws IOException, JSONException {
        if (!source.isNull(key)) seconds(source, key);
    }

    private static void require(boolean condition, String reason) throws IOException {
        if (!condition) throw new IOException(reason);
    }

    private StoryPackageValidation() {}
}
