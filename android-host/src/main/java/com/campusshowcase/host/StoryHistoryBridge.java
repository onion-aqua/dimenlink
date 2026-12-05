package com.campusshowcase.host;

import java.util.function.Consumer;
import org.json.JSONObject;

final class StoryHistoryBridge {
    private StoryHistoryBridge() {}

    static void append(String encounter, String key, JSONObject row, Consumer<JSONObject> send) {
        if (visible(row)) emit(encounter, key, row, send);
    }

    static void resume(String encounter, JSONObject rows, int received, Consumer<JSONObject> send) {
        int count = 0;
        for (var keys = rows.keys(); keys.hasNext();) {
            String key = keys.next();
            JSONObject row = rows.optJSONObject(key);
            if (visible(row) && ++count > received) emit(encounter, key, row, send);
        }
    }

    private static boolean visible(JSONObject row) {
        String type = row.optString("type");
        return "dialogue".equals(type) || "player_input".equals(type);
    }

    private static void emit(String encounter, String key, JSONObject row, Consumer<JSONObject> send) {
        send.accept(WorldEncounter.object("version", 1, "type", "encounterHistoryRow",
                "encounterId", encounter, "key", key, "row", row));
    }
}
