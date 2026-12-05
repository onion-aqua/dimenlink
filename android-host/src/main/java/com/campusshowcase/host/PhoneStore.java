package com.campusshowcase.host;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

final class PhoneStore extends SQLiteOpenHelper {
    static final String LEGACY_WORLD = "world_storage_legacy_id";
    private static final Set<String> WORLD_KINDS = Set.of("branch", "turn", "inherited", "rewind",
            "speech", "speech_replay", "call", "group_chat", "group_message", "agent_task", "exploration",
            "life_execution", "world_event_position", "world_appointment", "world_encounter_transcript",
            "world_encounter_group", "world_knowledge_transfer", "npc_relationship_change", "world_simulation_state",
            "world_simulation_event", "world_life_projection", "narrative_opportunity", "narrative_arc",
            "narrative_transition", "autonomous_narrative_candidate", WorldRelationshipMap.KIND);
    private final SharedPreferences host;
    private final ThreadLocal<String> scope = new ThreadLocal<>();

    PhoneStore(Context context) {
        super(context, "dimension_phone.db", null, 2);
        host = context.getSharedPreferences("host", Context.MODE_PRIVATE);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE local_records (kind TEXT NOT NULL, id TEXT NOT NULL, owner TEXT NOT NULL, "
                + "data TEXT NOT NULL, PRIMARY KEY(kind,id))");
        db.execSQL("CREATE INDEX local_owner ON local_records(kind,owner)");
        worldSchema(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion != 1 || newVersion != 2) throw new IllegalStateException("Unsupported phone database version");
        worldSchema(db);
        PhoneStoreMigration.move(db, legacyWorld(host));
    }

    private static void worldSchema(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE world_records (world_id TEXT NOT NULL, kind TEXT NOT NULL, id TEXT NOT NULL, "
                + "owner TEXT NOT NULL, data TEXT NOT NULL, PRIMARY KEY(world_id,kind,id))");
        db.execSQL("CREATE INDEX world_owner ON world_records(world_id,kind,owner)");
    }

    @Override public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        if (!host.contains(LEGACY_WORLD)) host.edit().putString(LEGACY_WORLD, legacyWorld(host)).commit();
    }

    static boolean isWorldKind(String kind) { return WORLD_KINDS.contains(kind); }

    static String legacyWorld(SharedPreferences host) {
        return host.getString(LEGACY_WORLD, host.getString("living_world_save", LivingWorld.DEFAULT_WORLD));
    }

    static String roomKey(String world, String actor) { return "phone:world:" + world + ":room:" + actor; }

    String world() {
        String explicit = scope.get();
        return explicit == null ? LivingWorld.worldSaveId(host) : explicit;
    }

    <T> T inWorld(String worldId, Operation<T> work) throws Exception {
        if (worldId.isBlank()) throw new IllegalArgumentException("World ID required");
        String previous = scope.get();
        scope.set(worldId);
        try { return work.run(); }
        finally {
            if (previous == null) scope.remove();
            else scope.set(previous);
        }
    }

    interface Operation<T> { T run() throws Exception; }

    <T> T transaction(Operation<T> work) throws Exception {
        return inWorld(world(), () -> {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            T result;
            try {
                result = work.run();
                db.setTransactionSuccessful();
            } catch (Exception | Error original) {
                try { db.endTransaction(); }
                catch (RuntimeException cleanup) { original.addSuppressed(cleanup); }
                throw original;
            }
            db.endTransaction();
            return result;
        });
    }

    JSONObject get(String kind, String id) throws Exception {
        try (var rows = getReadableDatabase().rawQuery("SELECT data FROM " + table(kind) + " WHERE "
                + where(kind, "id=?"), arguments(kind, id))) {
            return rows.moveToFirst() ? new JSONObject(rows.getString(0)) : null;
        }
    }

    JSONArray list(String kind, String owner) throws Exception {
        return query("data", kind, owner);
    }

    JSONArray listAcrossWorlds(String kind, String owner) throws Exception {
        if (!isWorldKind(kind)) throw new IllegalArgumentException("World kind required");
        var result = new JSONArray();
        String filter = owner == null ? "" : " AND owner=?";
        String[] args = owner == null ? new String[]{kind} : new String[]{kind, owner};
        try (var rows = getReadableDatabase().rawQuery("SELECT data FROM world_records WHERE kind=?" + filter, args)) {
            while (rows.moveToNext()) result.put(new JSONObject(rows.getString(0)));
        }
        return result;
    }

    JSONObject flowLogPage(String before, int limit) throws Exception {
        long boundary;
        try { boundary = before == null ? Long.MAX_VALUE : Long.parseLong(before); }
        catch (NumberFormatException invalid) { throw new B6Client.Failure(422, "invalid_cursor"); }
        if (boundary < 1) throw new B6Client.Failure(422, "invalid_cursor");
        var records = new JSONArray();
        String next = null;
        try (var rows = getReadableDatabase().rawQuery(
                "SELECT rowid,data FROM world_records WHERE world_id=? AND kind='turn' AND rowid<? ORDER BY rowid DESC LIMIT ?",
                new String[]{world(), Long.toString(boundary), Integer.toString(limit + 1)})) {
            long last = 0;
            while (rows.moveToNext()) {
                if (records.length() == limit) {
                    next = Long.toString(last);
                    break;
                }
                last = rows.getLong(0);
                records.put(FlowLog.localSummary(new JSONObject(rows.getString(1))));
            }
        }
        return new JSONObject().put("items", records).put("next_cursor", next == null ? JSONObject.NULL : next);
    }

    JSONArray recent(String kind, String owner, int limit) throws Exception {
        return recent(kind, owner, limit, 0);
    }

    JSONArray recent(String kind, String owner, int limit, int offset) throws Exception {
        var result = new JSONArray();
        String bound = Integer.toString(limit);
        String skip = Integer.toString(offset);
        String[] args = owner == null ? arguments(kind, bound, skip) : arguments(kind, owner, bound, skip);
        try (var rows = getReadableDatabase().rawQuery("SELECT data FROM (SELECT rowid, data FROM " + table(kind)
                + " WHERE " + where(kind, owner == null ? "" : "owner=?")
                + " ORDER BY rowid DESC LIMIT ? OFFSET ?) ORDER BY rowid", args)) {
            while (rows.moveToNext()) result.put(new JSONObject(rows.getString(0)));
        }
        return result;
    }

    JSONArray ids(String kind, String owner) throws Exception {
        return query("id", kind, owner);
    }

    private JSONArray query(String column, String kind, String owner) throws Exception {
        var result = new JSONArray();
        String[] args = owner == null ? arguments(kind) : arguments(kind, owner);
        try (var rows = getReadableDatabase().rawQuery("SELECT " + column + " FROM " + table(kind)
                + " WHERE " + where(kind, owner == null ? "" : "owner=?") + " ORDER BY rowid", args)) {
            while (rows.moveToNext()) result.put(column.equals("id") ? rows.getString(0) : new JSONObject(rows.getString(0)));
        }
        return result;
    }

    void put(String kind, String id, String owner, JSONObject data) {
        String pinned = isWorldKind(kind) ? world() : "";
        var values = new ContentValues();
        values.put("owner", owner);
        values.put("data", data.toString());
        SQLiteDatabase db = getWritableDatabase();
        String[] args = isWorldKind(kind) ? new String[]{pinned, kind, id} : new String[]{kind, id};
        if (db.update(table(kind), values, where(kind, "id=?"), args) != 0) return;
        if (isWorldKind(kind)) values.put("world_id", pinned);
        values.put("kind", kind);
        values.put("id", id);
        db.insertOrThrow(table(kind), null, values);
    }

    void remove(String kind, String id) {
        getWritableDatabase().delete(table(kind), where(kind, "id=?"), arguments(kind, id));
    }

    record WorldRow(String kind, String id, String owner, JSONObject data) {}

    List<WorldRow> snapshotRows(String worldId) throws Exception {
        var result = new ArrayList<WorldRow>();
        try (var rows = getReadableDatabase().rawQuery("SELECT kind,id,owner,data FROM world_records WHERE world_id=? "
                + "ORDER BY rowid", new String[]{worldId})) {
            while (rows.moveToNext())
                result.add(new WorldRow(rows.getString(0), rows.getString(1), rows.getString(2), new JSONObject(rows.getString(3))));
        }
        return result;
    }

    void writeWorldRows(String worldId, List<WorldRow> rows) throws Exception {
        inWorld(worldId, () -> transaction(() -> {
            for (WorldRow row : rows) {
                if (!isWorldKind(row.kind())) throw new IllegalArgumentException("World import contains global kind " + row.kind());
                insertWorldRow(getWritableDatabase(), worldId, row.kind(), row.id(), row.owner(), row.data().toString());
            }
            return null;
        }));
    }

    void removeWorldRows(String worldId) {
        getWritableDatabase().delete("world_records", "world_id=?", new String[]{worldId});
    }

    static void insertWorldRow(SQLiteDatabase db, String world, String kind, String id, String owner, String data) {
        var values = new ContentValues();
        values.put("world_id", world);
        values.put("kind", kind);
        values.put("id", id);
        values.put("owner", owner);
        values.put("data", data);
        db.insertOrThrow("world_records", null, values);
    }

    private static String table(String kind) { return isWorldKind(kind) ? "world_records" : "local_records"; }

    private static String where(String kind, String filter) {
        return (isWorldKind(kind) ? "world_id=? AND kind=?" : "kind=?") + (filter.isEmpty() ? "" : " AND " + filter);
    }

    private String[] arguments(String kind, String... keys) {
        var args = new ArrayList<String>();
        if (isWorldKind(kind)) args.add(world());
        args.add(kind);
        args.addAll(List.of(keys));
        return args.toArray(new String[0]);
    }
}

