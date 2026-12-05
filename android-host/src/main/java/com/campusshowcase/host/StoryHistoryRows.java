package com.campusshowcase.host;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

final class StoryHistoryRows {
    record Reply(String speaker, String text) {}
    record Conversation(String id, String turn, String question, List<Reply> replies) {}
    private record TurnKey(String encounter, String turn, int standaloneIndex) {}

    private static final class Draft {
        final String turn;
        String question = "";
        final List<Reply> replies = new ArrayList<>();

        Draft(String turn) { this.turn = turn; }
    }

    static List<Conversation> group(JSONArray source) {
        var byTurn = new LinkedHashMap<TurnKey, Draft>();
        for (int index = 0; source != null && index < source.length(); index++) {
            JSONObject item = source.optJSONObject(index);
            if (item == null) continue;
            boolean player = "player_input".equals(item.optString("type"));
            if (!player && !"dialogue".equals(item.optString("type"))) continue;
            String text = item.optString("text").strip();
            if (text.isEmpty()) continue;
            String encounter = item.optString("historyEncounterId");
            String turn = item.optString("turnId", item.optString("turn"));
            var key = new TurnKey(encounter, turn, turn.isBlank() ? index : -1);
            Draft row = byTurn.computeIfAbsent(key, ignored -> new Draft(turn));
            if (player) row.question = text;
            else row.replies.add(new Reply(item.optString("speakerName",
                    item.optString("speakerId", item.optString("speaker"))), text));
        }
        var result = new ArrayList<Conversation>();
        byTurn.forEach((key, row) -> {
            String id = key.encounter();
            if (key.standaloneIndex() >= 0) id += ".line." + key.standaloneIndex();
            result.add(new Conversation(id, row.turn, row.question, List.copyOf(row.replies)));
        });
        return List.copyOf(result);
    }

    private StoryHistoryRows() {}
}
