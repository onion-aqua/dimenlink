package com.campusshowcase.host;

import android.content.res.AssetManager;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The packaged registry decides what can play. ADV annotations decide which of those clips fit a line. */
final class PerformanceCatalog {
    static final String BODY = "body_motion", FACE = "face_motion", EXPRESSION = "expression";
    private record Role(String character, String outfit) {}
    private record Track(String type, String family) {}
    private record Pair(String bodySource, String faceFamily) {}

    private static final class Variants {
        final List<String> ids = new ArrayList<>();
        int next = -1;

        String select(Collection<String> avoid, JSONObject registry, Predicate<String> compatibleSource) {
            if (next < 0) next = ThreadLocalRandom.current().nextInt(ids.size());
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.get(next);
                next = (next + 1) % ids.size();
                String source = registry.optJSONObject(id).optString("sourceAssetId");
                if (!avoid.contains(id) && !avoid.contains(source) && (compatibleSource == null || compatibleSource.test(source)))
                    return id;
            }
            return "";
        }
    }

    private static final class OutfitAssets {
        final Map<String, Map<String, String>> bySource = new HashMap<>();
        final Map<Track, Variants> tracks = new HashMap<>();
        final Map<Pair, Variants> pairs = new HashMap<>();
        final Map<Pair, String> companionFaces = new HashMap<>();
        final Set<String> families = new TreeSet<>();
    }

    private static PerformanceCatalog packaged;
    final JSONObject registry;
    final List<String> characterBindingIds;
    private final JSONObject labels;
    private final JSONObject effectFamilies;
    private final Map<Role, OutfitAssets> actors = new HashMap<>();
    private final Map<String, String> outfits = new HashMap<>();

    static synchronized PerformanceCatalog load(AssetManager assets) throws Exception {
        if (packaged == null) {
            try (var bindings = assets.open(StoryPackageStore.REGISTRY_ASSET);
                 var annotations = assets.open("performance-semantics.json")) {
                packaged = new PerformanceCatalog(CharacterCardFile.object(CharacterCardFile.read(bindings, 8 * 1024 * 1024)),
                        CharacterCardFile.object(CharacterCardFile.read(annotations, 4 * 1024 * 1024)));
            }
        }
        return packaged;
    }

    PerformanceCatalog(JSONObject registry, JSONObject semantics) {
        this.registry = registry;
        labels = semantics.optJSONObject("families");
        effectFamilies = semantics.optJSONObject("effects");
        List<String> ids = new ArrayList<>();
        List<String> characterAssets = new ArrayList<>();
        registry.keys().forEachRemaining(ids::add);
        Collections.sort(ids);
        for (String id : ids) {
            JSONObject binding = registry.optJSONObject(id);
            String type = binding.optString("type"), source = binding.optString("sourceAssetId");
            if ("character".equals(type)) characterAssets.add(id);
            JSONArray characters = binding.optJSONArray("characterIds"), clothes = binding.optJSONArray("outfitIds");
            if (characters == null || clothes == null) continue;
            JSONObject tags = semantics.optJSONObject(BODY.equals(type) ? "body" : "face");
            for (int ci = 0; ci < characters.length(); ci++) {
                String character = characters.optString(ci);
                for (int oi = 0; oi < clothes.length(); oi++) {
                    String outfit = clothes.optString(oi);
                    if ("character".equals(type) && id.equals("character." + outfit)) {
                        outfits.putIfAbsent(character, outfit);
                        continue;
                    }
                    if (!BODY.equals(type) && !FACE.equals(type) && !EXPRESSION.equals(type)) continue;
                    var actor = actors.computeIfAbsent(new Role(character, outfit), k -> new OutfitAssets());
                    actor.bySource.computeIfAbsent(type, k -> new HashMap<>()).put(source, id);
                    JSONArray families = tags == null ? null : tags.optJSONArray(source);
                    for (int i = 0; families != null && i < families.length(); i++) {
                        String family = families.optString(i);
                        actor.families.add(family);
                        actor.tracks.computeIfAbsent(new Track(type, family), k -> new Variants()).ids.add(id);
                    }
                }
            }
        }
        characterBindingIds = List.copyOf(characterAssets);
        JSONObject pairs = semantics.optJSONObject("pairs"), faces = semantics.optJSONObject("face");
        if (faces == null) return;
        for (var actor : actors.values()) {
            for (var body : actor.bySource.getOrDefault(BODY, Map.of()).keySet()) {
                String faceId = actor.bySource.getOrDefault(FACE, Map.of()).get(body);
                if (faceId == null) continue;
                actor.companionFaces.put(new Pair(body, ""), faceId);
                JSONArray tags = faces.optJSONArray(body);
                for (int i = 0; tags != null && i < tags.length(); i++)
                    actor.companionFaces.put(new Pair(body, tags.optString(i)), faceId);
            }
        }
        if (pairs == null) return;
        for (var it = pairs.keys(); it.hasNext();) {
            String character = it.next();
            JSONArray entries = pairs.optJSONArray(character);
            for (int i = 0; entries != null && i < entries.length(); i++) {
                JSONArray row = entries.optJSONArray(i);
                if (row == null || row.length() < 3) continue;
                var actor = actors.get(new Role(character, row.optString(0)));
                if (actor == null) continue;
                String body = row.optString(1), face = row.optString(2);
                if (!actor.bySource.getOrDefault(BODY, Map.of()).containsKey(body)) continue;
                String id = actor.bySource.getOrDefault(FACE, Map.of()).get(face);
                if (id == null) continue;
                actor.pairs.computeIfAbsent(new Pair(body, ""), k -> new Variants()).ids.add(id);
                JSONArray tags = faces.optJSONArray(face);
                for (int j = 0; tags != null && j < tags.length(); j++) {
                    String family = tags.optString(j);
                    actor.pairs.computeIfAbsent(new Pair(body, family), k -> new Variants()).ids.add(id);
                }
            }
        }
    }

    String defaultOutfit(String character) { return outfits.getOrDefault(character, ""); }

    String sourceId(String registeredId) {
        JSONObject binding = registry.optJSONObject(registeredId);
        return binding == null ? "" : binding.optString("sourceAssetId");
    }

    String assetForSource(String character, String outfit, String type, String source) {
        var actor = actors.get(new Role(character, outfit));
        return actor == null ? "" : actor.bySource.getOrDefault(type, Map.of()).getOrDefault(source, "");
    }

    boolean available(String character, String outfit, String type, String id) {
        JSONObject entry = registry.optJSONObject(id);
        return entry != null && type.equals(entry.optString("type"))
                && includes(entry.optJSONArray("characterIds"), character) && includes(entry.optJSONArray("outfitIds"), outfit);
    }

    private static boolean includes(JSONArray values, String target) {
        for (int i = 0; values != null && i < values.length(); i++) if (target.equals(values.optString(i))) return true;
        return false;
    }

    static void remember(List<String> recent, String id) {
        if (id.isEmpty()) return;
        recent.remove(id);
        recent.add(id);
        if (recent.size() > 3) recent.remove(0);
    }

    String families(String character, String outfit) {
        var actor = actors.get(new Role(character, outfit));
        if (actor == null) return "";
        var choices = new ArrayList<String>();
        for (String family : actor.families)
            choices.add(family + " " + (labels == null ? "" : labels.optString(family)));
        return String.join(" / ", choices);
    }

    JSONObject palette(String character, String outfit) throws JSONException {
        var result = new JSONObject().put("characterId", character).put("outfitId", outfit);
        var actor = actors.get(new Role(character, outfit));
        var actions = new JSONArray();
        var expressions = new JSONArray();
        if (actor != null) for (String family : actor.families) {
            if (actor.tracks.containsKey(new Track(BODY, family))) actions.put(family);
            if (actor.tracks.containsKey(new Track(FACE, family)) || actor.tracks.containsKey(new Track(EXPRESSION, family)))
                expressions.put(family);
        }
        return result.put("actionIntent", actions).put("expressionIntent", expressions);
    }

    boolean hasEffectFamily(String effectId, String family) {
        JSONArray list = effectFamilies == null ? null : effectFamilies.optJSONArray(effectId);
        for (int i = 0; list != null && i < list.length(); i++) if (family.equals(list.optString(i))) return true;
        return false;
    }

    String pickForLine(String character, String outfit, String track, String family, List<String> recent, String counterpart) {
        String id = pick(character, outfit, track, family, recent, counterpart);
        // A scene can stay in one emotion for several lines. Reuse its oldest variant before repeating the held pose.
        for (int i = 1; id.isEmpty() && i < recent.size(); i++)
            id = pick(character, outfit, track, family, recent.subList(i, recent.size()), counterpart);
        return id;
    }

    /** A body can request a face family (or "pair" for any authored face). A face can name its selected body. */
    synchronized String pick(String character, String outfit, String track, String family,
                             Collection<String> avoid, String counterpart) {
        var actor = actors.get(new Role(character, outfit));
        if (actor == null) return "";
        if (FACE.equals(track) && counterpart != null && !counterpart.isEmpty()) {
            String body = sourceId(counterpart);
            var key = new Pair(body.isEmpty() ? counterpart : body, family);
            var pair = actor.pairs.get(key);
            if (pair != null) {
                String id = pair.select(avoid, registry, null);
                if (!id.isEmpty()) return id;
            }
            String companion = actor.companionFaces.get(key);
            if (companion != null && !avoid.contains(companion) && !avoid.contains(key.bodySource())) return companion;
        }
        var variants = actor.tracks.get(new Track(track, family));
        if (variants == null) return "";
        if (BODY.equals(track) && counterpart != null && !counterpart.isEmpty()) {
            String faceFamily = counterpart.equals("pair") ? "" : counterpart;
            String id = variants.select(avoid, registry, source -> {
                var pair = new Pair(source, faceFamily);
                return actor.pairs.containsKey(pair) || actor.companionFaces.containsKey(pair);
            });
            if (!id.isEmpty()) return id;
        }
        return variants.select(avoid, registry, null);
    }
}
