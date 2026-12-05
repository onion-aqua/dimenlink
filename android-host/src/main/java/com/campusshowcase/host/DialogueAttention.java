package com.campusshowcase.host;

import org.json.JSONArray;
import org.json.JSONObject;

record DialogueAttention(String mode, String text, String position, int depth, int frequency) {
    static final String INHERIT = "inherit", OVERRIDE = "override", OFF = "off";
    static final String NEAR = "near_dialogue", AFTER = "after_persona";

    static DialogueAttention read(JSONObject value) {
        if (value == null) value = new JSONObject();
        String mode = switch (value.optString("mode")) {
            case OVERRIDE -> OVERRIDE;
            case OFF -> OFF;
            default -> INHERIT;
        };
        return new DialogueAttention(mode, value.optString("text").trim(),
                AFTER.equals(value.optString("position")) ? AFTER : NEAR,
                Math.max(0, value.optInt("depth", 0)), Math.max(0, value.optInt("frequency", 1)));
    }

    static DialogueAttention card(JSONObject persona) {
        return read(extension(persona).optJSONObject("attention"));
    }

    static JSONObject extension(JSONObject data) {
        JSONObject extensions = data.optJSONObject("extensions");
        JSONObject own = extensions == null ? null : extensions.optJSONObject(CharacterCardFile.NAMESPACE);
        return own == null ? new JSONObject() : own;
    }

    static void writeExtension(JSONObject data, JSONObject own) throws Exception {
        JSONObject extensions = data.optJSONObject("extensions");
        if (extensions == null) {
            extensions = new JSONObject();
            data.put("extensions", extensions);
        }
        extensions.put(CharacterCardFile.NAMESPACE, own);
    }

    JSONObject json(boolean branch) throws Exception {
        JSONObject value = PhoneClient.object("text", text, "position", position, "depth", depth, "frequency", frequency);
        if (branch) value.put("mode", mode);
        return value;
    }

    boolean due(long round) {
        return !OFF.equals(mode) && frequency > 0 && (round - 1) % frequency == 0;
    }

    record Preview(String text, String position, int depth, long round, JSONArray sources) {
        JSONObject json() throws Exception {
            return PhoneClient.object("text", text, "position", position, "depth", depth, "round", round,
                    "sources", sources);
        }
    }
}
