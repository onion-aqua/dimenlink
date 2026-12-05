package com.campusshowcase.host;

import android.content.res.AssetManager;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class TtsTagPreferences {
    static final String PERSONA_FIELD = "tts_tag_preference";
    private final Map<String, String> prompts = new HashMap<>();

    static TtsTagPreferences load(AssetManager assets) {
        try (var input = assets.open("tts_tag_preferences.json")) {
            return new TtsTagPreferences(CharacterCardFile.object(CharacterCardFile.read(input, 128 * 1024)));
        } catch (Exception error) {
            throw new IllegalStateException("TTS tag preferences could not be loaded", error);
        }
    }

    TtsTagPreferences(JSONObject table) throws JSONException {
        JSONArray characters = table.getJSONArray("characters");
        for (int i = 0; i < characters.length(); i++) {
            JSONObject row = characters.getJSONObject(i);
            var prompt = new StringBuilder("角色朗读语气偏好（").append(row.getString("name")).append("）\n")
                    .append("标签密度 ").append(row.getString("density")).append('\n')
                    .append("默认声线 ").append(row.getString("baseline")).append('\n');
            appendPairs(prompt, "常用情绪", row.getJSONArray("preferred_emotions"));
            appendPairs(prompt, "常用说话方式", row.getJSONArray("preferred_deliveries"));
            prompt.append("情境搭配\n");
            JSONArray combos = row.getJSONArray("combos");
            for (int j = 0; j < combos.length(); j++) {
                JSONObject combo = combos.getJSONObject(j);
                prompt.append("- ").append(combo.getString("scene")).append(" → ")
                        .append(combo.getString("emotion")).append(" + ")
                        .append(combo.getString("delivery")).append('\n');
            }
            appendPairs(prompt, "慎用搭配", row.getJSONArray("avoid"));
            prompt.append("按本轮情境决定是否加提示。每条 quote 从同一句朗读稿内引用原文，沿用 speech_cues 的词表和格式。");
            prompts.put(row.getString("id"), prompt.toString());
        }
    }

    String forCharacter(String id) { return prompts.getOrDefault(id, ""); }

    private static void appendPairs(StringBuilder prompt, String heading, JSONArray items) throws JSONException {
        prompt.append(heading).append('\n');
        for (int i = 0; i < items.length(); i++) {
            JSONArray pair = items.getJSONArray(i);
            prompt.append("- ").append(pair.getString(0)).append(" · ").append(pair.getString(1)).append('\n');
        }
    }
}
