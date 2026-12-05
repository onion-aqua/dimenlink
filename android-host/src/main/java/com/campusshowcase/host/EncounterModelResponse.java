package com.campusshowcase.host;

import java.util.List;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

final class EncounterModelResponse {
    private static final Pattern REASONING = Pattern.compile(
            "(?is)<(think|analysis)>.*?(?:</\\1>|\\z)");
    private static final Pattern NON_ACTOR = Pattern.compile(
            "(?i)^(?:player|user|assistant|system|narrator|analysis|reasoning|玩家|用户|旁白|推理|心声|プレイヤー)\\s*[:：]");
    private static final List<String> CUE_FIELDS = List.of("bodyMotionId", "faceAnimationId",
            "expressionPresetId", "gazeIntent", "cameraIntent", "actionIntent", "expressionIntent", "effectId");

    static JSONObject parse(String value) throws JSONException {
        String text = REASONING.matcher(value).replaceAll("").strip();
        if (text.startsWith("{")) {
            try {
                return legacyObject(text);
            } catch (JSONException ignored) {
                // A marked dialogue may follow an invalid object.
            }
        }
        int fence = text.indexOf("```json");
        if (fence >= 0) {
            int start = fence + "```json".length();
            int end = text.indexOf("```", start);
            if (end > start) {
                try {
                    return legacyObject(text.substring(start, end).strip());
                } catch (JSONException ignored) {
                    // The labeled dialogue remains available independently of JSON data.
                }
            }
        }
        if (text.startsWith("```")) {
            try {
                return PhoneStoryGeneration.modelObject(text)
                        .put("responseFormat", "legacy_json").put("cuesIgnored", false);
            } catch (JSONException ignored) {}
        }

        var lines = new JSONArray();
        JSONObject current = null;
        String cues = null;
        JSONArray stateUpdates = null;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.strip();
            if (line.startsWith("CUES:")) {
                cues = line.substring("CUES:".length()).strip();
                continue;
            }
            if (line.startsWith("STATE_UPDATES:")) {
                try { stateUpdates = new JSONArray(line.substring("STATE_UPDATES:".length()).strip()); }
                catch (JSONException ignored) { stateUpdates = null; }
                continue;
            }
            if (line.startsWith("SAY:")) {
                String spoken = line.substring("SAY:".length()).strip();
                current = null;
                if (spoken.isEmpty() || NON_ACTOR.matcher(spoken).find()) continue;
                if (lines.length() == 3) break;
                current = new JSONObject().put("text", spoken);
                lines.put(current);
            } else if (current != null && line.startsWith("TTS:")) {
                current.put("ttsText", line.substring("TTS:".length()).strip());
            } else if (current != null && line.startsWith("TRANSLATION:")) {
                current.put("translation", line.substring("TRANSLATION:".length()).strip());
            }
        }
        if (lines.length() == 0) throw new JSONException("Missing encounter dialogue.");

        var result = new JSONObject().put("lines", lines).put("responseFormat", "labeled");
        boolean ignored = cues != null && !appendCues(result, lines, cues);
        if (stateUpdates != null) result.put("stateUpdates", stateUpdates);
        return result.put("cuesIgnored", ignored);
    }

    private static JSONObject legacyObject(String text) throws JSONException {
        Object decoded = new JSONTokener(text).nextValue();
        if (!(decoded instanceof JSONObject object) || !object.has("lines"))
            throw new JSONException("Expected encounter object.");
        if (!object.has("stateUpdates") && object.has("state_updates"))
            object.put("stateUpdates", object.get("state_updates"));
        return object.put("responseFormat", "legacy_json").put("cuesIgnored", false);
    }

    private static boolean appendCues(JSONObject result, JSONArray lines, String cues) throws JSONException {
        if (cues.isEmpty()) return false;
        JSONObject object;
        try {
            object = PhoneStoryGeneration.modelObject(cues);
        } catch (JSONException invalid) {
            return false;
        }
        var entries = object.optJSONArray("lines");
        if (entries != null && entries.length() == lines.length()) {
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.optJSONObject(i);
                if (entry == null) continue;
                JSONObject line = lines.getJSONObject(i);
                for (String field : CUE_FIELDS)
                    if (entry.opt(field) instanceof String value) line.put(field, value);
            }
        }
        var replies = object.optJSONArray("quickReplies");
        if (replies != null) result.put("quickReplies", replies);
        JSONArray stateUpdates = object.optJSONArray("stateUpdates");
        if (stateUpdates != null) result.put("stateUpdates", stateUpdates);
        return entries == null || entries.length() == lines.length();
    }

    private EncounterModelResponse() {}
}
