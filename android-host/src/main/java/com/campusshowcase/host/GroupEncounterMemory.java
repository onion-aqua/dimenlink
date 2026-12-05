package com.campusshowcase.host;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class GroupEncounterMemory {
    static final String RECORD = "world_encounter_group";

    record Window(Instant joinedAt, Instant leftAt) {
        boolean contains(Instant at) {
            return !at.isBefore(joinedAt) && (leftAt == null || at.isBefore(leftAt));
        }
    }

    record Participant(String characterId, String branchId, String characterName, List<Window> windows) {
        Participant {
            windows = List.copyOf(windows);
        }

        JSONObject json() throws JSONException {
            var presence = new JSONArray();
            for (Window window : windows) {
                presence.put(new JSONObject().put("joinedAt", window.joinedAt().toString()).put("leftAt",
                        window.leftAt() == null ? JSONObject.NULL : window.leftAt().toString()));
            }
            return new JSONObject().put("characterId", characterId).put("branchId", branchId)
                    .put("characterName", characterName).put("windows", presence);
        }

        static Participant read(JSONObject row) throws Exception {
            var windows = new ArrayList<Window>();
            JSONArray presence = row.getJSONArray("windows");
            for (int i = 0; i < presence.length(); i++) {
                JSONObject item = presence.getJSONObject(i);
                windows.add(new Window(Instant.parse(item.getString("joinedAt")),
                        item.isNull("leftAt") ? null : Instant.parse(item.getString("leftAt"))));
            }
            return new Participant(row.getString("characterId"), row.getString("branchId"), row.getString("characterName"), windows);
        }

        boolean presentAt(Instant at) {
            return windows.stream().anyMatch(window -> window.contains(at));
        }
    }

    record Prepared(JSONObject event, Map<String, JSONArray> visibility) {}

    static String key(String world, String encounter) {
        return "world-encounter-group." + world + "." + encounter;
    }

    static Prepared prepare(String world, String encounter, String scene, String sceneName, String startedAt,
                            String endedAt, List<Participant> participants, JSONArray acceptedRows) throws Exception {
        var roster = new LinkedHashMap<String, Participant>();
        var visibility = new LinkedHashMap<String, JSONArray>();
        var presence = new JSONArray();
        for (Participant participant : participants) {
            if (participant.windows().isEmpty() || roster.putIfAbsent(participant.characterId(), participant) != null)
                throw new IllegalArgumentException("Invalid group encounter participant.");
            visibility.put(participant.characterId(), new JSONArray());
            presence.put(participant.json());
        }

        Instant started = Instant.parse(startedAt);
        Instant ended = Instant.parse(endedAt);
        boolean presented = false;
        var seen = new HashSet<String>();
        var committed = new JSONArray();
        for (int i = 0; i < acceptedRows.length(); i++) {
            JSONObject row = acceptedRows.optJSONObject(i);
            if (row == null) continue;
            String type = row.optString("type"), turn = row.optString("turnId"), node = row.optString("nodeId");
            String content = row.optString("text").strip();
            boolean player = "player_input".equals(type);
            if (!player && !"dialogue".equals(type) && !"action".equals(type)) continue;
            if (turn.isEmpty() || node.isEmpty() || content.isEmpty()) continue;
            Instant at;
            try { at = Instant.parse(row.optString("at")); }
            catch (DateTimeParseException invalid) { continue; }
            if (at.isBefore(started) || at.isAfter(ended)) continue;
            String speaker = player ? "player" : row.optString("speakerId");
            Participant actor = roster.get(speaker);
            if (!player && (actor == null || !actor.presentAt(at))) continue;
            String beat = row.optString("beatId");
            if (!seen.add(turn + "/" + type + "/" + speaker + "/" + beat + "/" + node)) continue;
            JSONArray audience = new JSONArray();
            JSONArray requested = row.optJSONArray("audienceCharacterIds");
            for (Participant participant : roster.values()) {
                String character = participant.characterId();
                if (!participant.presentAt(at)
                        || requested != null && !character.equals(speaker) && !contains(requested, character)) continue;
                audience.put(character);
                visibility.get(character).put(committed.length());
            }
            if (audience.length() == 0) continue;
            JSONObject receipt = PhoneClient.object("type", type, "speakerId", speaker, "turnId", turn,
                    "nodeId", node, "text", content, "at", at.toString(), "audienceCharacterIds", audience);
            if (!beat.isEmpty()) receipt.put("beatId", beat);
            if (row.has("eventType")) receipt.put("eventType", row.getString("eventType"));
            committed.put(receipt);
            presented |= !player;
        }
        if (!presented) return new Prepared(new JSONObject(), Map.of());
        String id = key(world, encounter);
        var event = PhoneClient.object("id", id, "worldSaveId", world, "encounterId", encounter, "sceneId", scene,
                "sceneName", sceneName, "startedAt", startedAt, "endedAt", endedAt, "participants", presence, "rows", committed);
        return new Prepared(event, visibility);
    }

    static JSONArray visibleRows(JSONObject event, String character, JSONArray index) throws Exception {
        var rows = new JSONArray();
        JSONArray transcript = event.getJSONArray("rows");
        for (int i = 0; i < index.length(); i++) {
            JSONObject row = transcript.getJSONObject(index.getInt(i));
            if (contains(row.getJSONArray("audienceCharacterIds"), character)) rows.put(row);
        }
        return rows;
    }

    static JSONArray sharedRows(JSONObject event, Map<String, JSONArray> indices, int limit) throws Exception {
        var candidates = new java.util.TreeSet<Integer>();
        boolean first = true;
        for (JSONArray list : indices.values()) {
            var rows = new HashSet<Integer>();
            for (int i = 0; i < list.length(); i++) rows.add(list.getInt(i));
            if (first) candidates.addAll(rows);
            else candidates.retainAll(rows);
            first = false;
        }
        var visible = new ArrayList<JSONObject>();
        JSONArray transcript = event.getJSONArray("rows");
        for (int index : candidates) {
            JSONObject row = transcript.getJSONObject(index);
            JSONArray audience = row.getJSONArray("audienceCharacterIds");
            if (indices.keySet().stream().allMatch(character -> contains(audience, character))) visible.add(row);
        }
        var result = new JSONArray();
        for (int i = Math.max(0, visible.size() - limit); i < visible.size(); i++) {
            JSONObject row = visible.get(i);
            result.put(PhoneClient.object("type", row.getString("type"), "speakerId", row.getString("speakerId"),
                    "text", PhoneMemory.bound(row.getString("text"), 160)));
        }
        return result;
    }

    private static boolean contains(JSONArray items, String character) {
        for (int i = 0; i < items.length(); i++) if (character.equals(items.optString(i))) return true;
        return false;
    }
}
