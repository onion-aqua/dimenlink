package com.campusshowcase.host;

import android.content.Context;
import android.util.Log;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONObject;

final class CharacterContentManifest {
    private final Map<String, JSONObject> characters;

    private CharacterContentManifest(Map<String, JSONObject> characters) {
        this.characters = Map.copyOf(characters);
    }

    static CharacterContentManifest load(Context context) {
        try {
            return parse(LivingWorld.readAsset(context, "character-content-v1.json"));
        } catch (Exception error) {
            Log.e("LivingWorld", "Unable to read character capabilities", error);
            return new CharacterContentManifest(Map.of());
        }
    }

    static CharacterContentManifest parse(JSONObject document) throws Exception {
        if (document.getInt("schemaVersion") != 1) throw new IllegalArgumentException("character content version");
        var rows = document.getJSONArray("characters");
        var bindings = new LinkedHashMap<String, JSONObject>();
        for (int index = 0; index < rows.length(); index++) {
            var row = rows.getJSONObject(index);
            if (bindings.putIfAbsent(row.getString("characterId"), row) != null)
                throw new IllegalArgumentException("duplicate character content ID");
        }
        return new CharacterContentManifest(bindings);
    }

    boolean supports(String actor, String capability) {
        var row = characters.get(actor);
        if (row == null) return false;
        var values = row.optJSONObject("capabilities");
        return values != null && Boolean.TRUE.equals(values.opt(capability));
    }

    boolean permitsEncounter(String actor, String scene, boolean group) {
        if (!supports(actor, group ? "dualEncounter" : "singleEncounter")) return false;
        if (group && characters.get(actor).has("dualSceneBindings"))
            return contains(actor, "dualSceneBindings", scene);
        return contains(actor, "sceneBindings", scene);
    }

    boolean permitsNarrative(String actor, String template) {
        return supports(actor, "dynamicNarrative") && contains(actor, "narrativeTemplateIds", template);
    }

    private boolean contains(String actor, String field, String value) {
        var values = characters.get(actor).optJSONArray(field);
        if (values == null) return false;
        for (int index = 0; index < values.length(); index++)
            if (value.equals(values.optString(index))) return true;
        return false;
    }
}
