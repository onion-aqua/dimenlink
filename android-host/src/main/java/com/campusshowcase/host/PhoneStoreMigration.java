package com.campusshowcase.host;

import android.content.ContentValues;
import android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

final class PhoneStoreMigration {
    private static final Set<String> LEGACY_WORLD_KINDS = Set.of("group_chat", "group_message", "call",
            "exploration", "life_execution", "speech", "speech_replay", "agent_task", "autonomous_narrative_candidate");
    private static final Set<String> OWNER_IS_WORLD = Set.of("world_event_position", "world_appointment",
            "world_encounter_group", "world_simulation_state", "world_simulation_event", "narrative_opportunity");

    static void move(SQLiteDatabase db, String legacy) {
        var branches = new HashMap<String, LinkedHashSet<String>>();
        var turns = new HashMap<String, String>();
        var messages = new HashMap<String, String>();
        try (var rows = db.rawQuery("SELECT id,data FROM local_records WHERE kind='branch'", null)) {
            while (rows.moveToNext()) {
                JSONObject data = payload(rows.getString(1));
                if (data == null) continue;
                String world = explicit(data);
                branches.computeIfAbsent(rows.getString(0), ignored -> new LinkedHashSet<>())
                        .add(world.isEmpty() ? legacy : world);
            }
        }
        try (var rows = db.rawQuery("SELECT id,owner,data FROM local_records WHERE kind='turn'", null)) {
            while (rows.moveToNext()) {
                JSONObject data = payload(rows.getString(2));
                if (data == null) continue;
                String world = explicit(data);
                var owners = branches.get(rows.getString(1));
                if (!world.isEmpty() && owners != null) owners.add(world);
                if (world.isEmpty() && owners != null) world = branchWorld(branches, rows.getString(1), legacy);
                if (world == null || world.isEmpty()) continue;
                turns.put(rows.getString(0), world);
                var history = data.optJSONArray("messages");
                if (history != null) for (int index = 0; index < history.length(); index++) {
                    JSONObject message = history.optJSONObject(index);
                    if (message != null && !message.optString("id").isEmpty())
                        messages.put(message.optString("id"), world);
                }
            }
        }
        var unresolved = new ArrayList<Unresolved>();
        try (var rows = db.rawQuery("SELECT kind,id,owner,data FROM local_records ORDER BY rowid", null)) {
            while (rows.moveToNext()) {
                String kind = rows.getString(0), id = rows.getString(1), owner = rows.getString(2), raw = rows.getString(3);
                if (!PhoneStore.isWorldKind(kind)) continue;
                JSONObject data = payload(raw);
                Set<String> worlds = data == null ? Set.of() : worlds(kind, id, owner, data, legacy, branches, turns, messages);
                if (worlds.isEmpty())
                    unresolved.add(new Unresolved(kind, id, data == null ? "invalid_payload" : "world_unresolved"));
                else for (String world : worlds) PhoneStore.insertWorldRow(db, world, kind, id, owner, raw);
            }
        }
        db.execSQL("DELETE FROM local_records WHERE EXISTS (SELECT 1 FROM world_records w "
                + "WHERE w.kind=local_records.kind AND w.id=local_records.id)");
        for (Unresolved row : unresolved) {
            var marker = new ContentValues();
            marker.put("kind", "world_migration_pending");
            marker.put("id", new org.json.JSONArray(List.of(row.kind(), row.id())).toString());
            marker.put("owner", row.kind());
            try {
                marker.put("data", new JSONObject().put("kind", row.kind()).put("id", row.id())
                        .put("reason", row.reason()).toString());
            } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
            db.insertOrThrow("local_records", null, marker);
        }
    }

    private static Set<String> worlds(String kind, String id, String owner, JSONObject row, String legacy,
                                      Map<String, LinkedHashSet<String>> branches, Map<String, String> turns,
                                      Map<String, String> messages) {
        if ("branch".equals(kind)) return branches.getOrDefault(id, new LinkedHashSet<>());
        String direct = explicit(row);
        if (!direct.isEmpty()) return Set.of(direct);
        String world = switch (kind) {
            case "turn" -> turns.get(id);
            case "inherited" -> turns.getOrDefault(row.optString("turn_id"), branchWorld(branches, owner, legacy));
            case "rewind", "world_encounter_transcript" -> branchWorld(branches, owner, legacy);
            case "speech", "agent_task" -> turns.getOrDefault(row.optString("turn_id"), legacy);
            case "speech_replay" -> messages.getOrDefault(owner, legacy);
            default -> OWNER_IS_WORLD.contains(kind) ? owner : LEGACY_WORLD_KINDS.contains(kind) ? legacy : null;
        };
        return world == null || world.isBlank() ? Set.of() : Set.of(world);
    }

    private static String branchWorld(Map<String, LinkedHashSet<String>> branches, String branch, String legacy) {
        var worlds = branches.get(branch);
        if (worlds == null || worlds.isEmpty()) return null;
        return worlds.contains(legacy) ? legacy : worlds.size() == 1 ? worlds.iterator().next() : null;
    }

    private static String explicit(JSONObject row) {
        for (String key : List.of("worldSaveId", "worldId", "world_save_id", "world")) {
            String world = row.optString(key);
            if (!world.isBlank() && !row.isNull(key)) return world;
        }
        var messages = row.optJSONArray("messages");
        JSONObject first = messages == null ? null : messages.optJSONObject(0);
        return first == null || first.isNull("world_save_id") ? "" : first.optString("world_save_id");
    }

    private static JSONObject payload(String data) {
        try { return new JSONObject(data); }
        catch (JSONException invalid) { return null; }
    }

    private record Unresolved(String kind, String id, String reason) {}

    private PhoneStoreMigration() {}
}
