package com.campusshowcase.host;

import android.content.Context;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

final class WorldBackup {
    static final int MAGIC = 0x444c5742;
    private static final int VERSION = 2;
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    static final Set<String> GLOBAL = Set.of("world_registry", "world_checkpoint", "world_checkpoint_snapshot",
            "world_checkpoint_row", "world_fork_source", "world_clock_floor", "card", "voice", "reply_languages");
    private static final Set<String> SECRETS = Set.of("apikey", "providerapikey", "providertoken", "accesstoken",
            "provideraccesstoken", "authorization", "credentials", "refreshtoken", "clientsecret", "password");
    static final Set<String> TASKS = Set.of("agent_task", "speech", "speech_replay", "call",
            "autonomous_narrative_candidate");

    record Restore(List<String> worlds, int records) {}
    static record Row(String world, String kind, String id, String owner, JSONObject data) {
        JSONObject json() throws Exception {
            return PhoneClient.object("world", world, "kind", kind, "id", id, "owner", owner, "data", sanitize(data));
        }

        static Row read(JSONObject value) throws Exception {
            return new Row(value.getString("world"), value.getString("kind"), value.getString("id"),
                    value.getString("owner"), value.getJSONObject("data"));
        }

        PhoneStore.WorldRow worldRow() { return new PhoneStore.WorldRow(kind, id, owner, data); }
    }

    static int exportArchive(Context context, PhoneStore store, OutputStream destination) throws Exception {
        return WorldBackupStream.export(context, store, destination);
    }

    interface RowSink { void add(Row row) throws Exception; }

    static void visit(Context context, PhoneStore store, RowSink sink) throws Exception {
        store.transaction(() -> {
            var registry = new WorldRegistry(context, store);
            if (registry.find(LivingWorld.DEFAULT_WORLD) == null) new LivingWorld(context, store);
            try (var unregistered = store.getReadableDatabase().rawQuery(
                    "SELECT DISTINCT world_id FROM world_records WHERE (world_id='campus' OR world_id LIKE 'world-%') "
                    + "AND world_id NOT LIKE '%.debug' AND world_id NOT IN (SELECT id FROM local_records WHERE kind='world_registry') LIMIT 1", null)) {
                if (unregistered.moveToFirst()) throw new IOException("backup_world_reference");
            }
            try (var pending = store.getReadableDatabase().rawQuery(
                    "SELECT data FROM local_records WHERE kind='world_migration_pending' ORDER BY rowid", null)) {
                while (pending.moveToNext()) {
                    var marker = new JSONObject(pending.getString(0));
                    String kind = marker.getString("kind"), id = marker.getString("id");
                    try (var raw = store.getReadableDatabase().rawQuery("SELECT owner,data FROM local_records WHERE kind=? AND id=?",
                            new String[]{kind, id})) {
                        if (!raw.moveToFirst()) throw new IOException("backup_unresolved_reference");
                        var key = new JSONArray(List.of(kind, id)).toString();
                        var saved = PhoneClient.object("kind", kind, "id", id, "owner", raw.getString(0),
                                "data", new JSONObject(raw.getString(1)), "marker", marker);
                        sink.add(new Row("", "backup_unresolved", key, "", saved));
                    }
                }
            }
            try (var global = store.getReadableDatabase().rawQuery("SELECT kind,id,owner,data FROM local_records ORDER BY rowid", null)) {
                while (global.moveToNext()) if (GLOBAL.contains(global.getString(0))) {
                    var row = new Row("", global.getString(0), global.getString(1), global.getString(2), new JSONObject(global.getString(3)));
                    sink.add(row);
                    if (row.kind.equals("card")) {
                        String id = cardFile(row.data);
                        var folder = cardFolder(context);
                        var document = folder.resolve(id + ".json");
                        if (Files.size(document) > CharacterCardFile.JSON_LIMIT) throw new IOException("backup_card_size");
                        var card = new JSONObject(new String(Files.readAllBytes(document), StandardCharsets.UTF_8));
                        var asset = PhoneClient.object("document", sanitize(card));
                        if (row.data.optBoolean("has_cover")) {
                            var cover = folder.resolve(id + ".png");
                            if (Files.size(cover) > 10 * 1024 * 1024) throw new IOException("backup_card_size");
                            asset.put("cover", android.util.Base64.encodeToString(Files.readAllBytes(cover), android.util.Base64.NO_WRAP));
                        }
                        sink.add(new Row("", "backup_card_asset", id, row.id, asset));
                    }
                }
            }
            for (var world : registry.entries()) {
                String worldId = world.id();
                try (var rows = store.getReadableDatabase().rawQuery(
                        "SELECT kind,id,owner,data FROM world_records WHERE world_id=? ORDER BY rowid", new String[]{worldId})) {
                    while (rows.moveToNext()) {
                        String kind = rows.getString(0);
                        if (TASKS.contains(kind)) continue;
                        var data = new JSONObject(rows.getString(3));
                        if (kind.equals("turn") && Set.of("queued", "running").contains(data.optString("status"))) continue;
                        String id = rows.getString(1), owner = rows.getString(2);
                        sink.add(new Row(worldId, kind, id, owner, data));
                        if (kind.equals("branch") && id.equals(CharacterLife.preferredRoom(WorldScope.settings(context), owner, worldId)))
                            sink.add(new Row(worldId, "backup_room", owner, "", PhoneClient.object("branchId", id)));
                    }
                }
            }
            return null;
        });
    }

    static Restore importArchive(Context context, PhoneStore store, InputStream source) throws Exception {
        var stream = new DataInputStream(source);
        if (stream.readInt() != MAGIC) throw new IOException("backup_format");
        int length = stream.readInt();
        if (length == WorldBackupStream.FORMAT) return WorldBackupStream.restore(context, store, stream);
        if (length < 1 || length > MAX_BYTES) throw new IOException("backup_size");
        var payload = new byte[length];
        stream.readFully(payload);
        byte[] digest = new byte[32];
        stream.readFully(digest);
        if (!MessageDigest.isEqual(digest, MessageDigest.getInstance("SHA-256").digest(payload)) || stream.read() != -1)
            throw new IOException("backup_checksum");
        var backup = new JSONObject(new String(payload, StandardCharsets.UTF_8));
        int version = backup.getInt("version");
        if (version < 1 || version > VERSION || !resourceVersions(context).equals(backup.getString("resources")))
            throw new IOException("backup_version");
        var rows = backup.getJSONArray("records");
        var globals = new ArrayList<Row>();
        var byWorld = new LinkedHashMap<String, List<PhoneStore.WorldRow>>();
        var worlds = new LinkedHashMap<String, WorldRegistry.Entry>();
        var routes = new ArrayList<Row>();
        var unresolved = new ArrayList<Row>();
        var cards = new HashMap<String, Row>();
        var keys = new HashSet<List<String>>();
        for (int index = 0; index < rows.length(); index++) {
            var row = Row.read(rows.getJSONObject(index));
            if (row.id.isBlank() || !keys.add(List.of(row.world, row.kind, row.id))) throw new IOException("backup_duplicate");
            if (row.world.isEmpty()) {
                if (row.kind.equals("backup_unresolved") && version >= 2) {
                    String kind = row.data.getString("kind"), id = row.data.getString("id");
                    JSONObject marker = row.data.getJSONObject("marker");
                    if (!PhoneStore.isWorldKind(kind) || !row.id.equals(new JSONArray(List.of(kind,id)).toString())
                            || !kind.equals(marker.optString("kind")) || !id.equals(marker.optString("id")))
                        throw new IOException("backup_unresolved_reference");
                    unresolved.add(row);
                    continue;
                }
                if (row.kind.equals("backup_card_asset")) { cards.put(row.id, row); continue; }
                if (!GLOBAL.contains(row.kind)) throw new IOException("backup_kind");
                if (row.kind.equals("world_registry")) {
                    var world = WorldRegistry.Entry.read(row.data);
                    if (!row.id.equals(world.id()) || !validWorld(world.id())) throw new IOException("backup_world");
                    worlds.put(world.id(), world);
                }
                globals.add(row);
            } else if (row.kind.equals("backup_room")) routes.add(row);
            else {
                if (!PhoneStore.isWorldKind(row.kind) || TASKS.contains(row.kind)) throw new IOException("backup_kind");
                byWorld.computeIfAbsent(row.world, ignored -> new ArrayList<>()).add(row.worldRow());
            }
        }
        var checkpoints = new HashMap<String, WorldCheckpoint.Entry>();
        var checkpointCounts = new HashMap<String, Integer>();
        var snapshotOwners = new HashMap<String, String>();
        for (var row : globals) switch (row.kind) {
            case "world_checkpoint" -> checkpoints.put(row.id, WorldCheckpoint.Entry.read(row.data));
            case "world_checkpoint_row" -> checkpointCounts.merge(row.owner, 1, Integer::sum);
            case "world_checkpoint_snapshot" -> snapshotOwners.put(row.id, row.owner);
        }
        for (var point : checkpoints.values()) {
            if (!worlds.containsKey(point.world()) || !point.world().equals(snapshotOwners.get(point.id()))
                    || checkpointCounts.getOrDefault(point.id(), 0) != point.records())
                throw new IOException("backup_checkpoint_reference");
        }
        for (var world : worlds.values()) {
            if (!world.parent().isEmpty() && !worlds.containsKey(world.parent())) throw new IOException("backup_world_reference");
            if (!world.checkpoint().isEmpty()) {
                var point = checkpoints.get(world.checkpoint());
                if (point == null || !point.world().equals(world.parent())) throw new IOException("backup_checkpoint_reference");
            }
        }
        if (!worlds.keySet().containsAll(byWorld.keySet())) throw new IOException("backup_world_reference");
        for (var entry : byWorld.entrySet()) validateWorld(entry.getValue(), entry.getKey());
        var preferences = WorldScope.settings(context);
        var update = preferences.edit();
        for (var route : routes) {
            boolean exists = byWorld.getOrDefault(route.world, List.of()).stream().anyMatch(row ->
                    row.kind().equals("branch") && row.owner().equals(route.id) && row.id().equals(route.data.optString("branchId")));
            if (!exists) throw new IOException("backup_branch_reference");
            update.putString(PhoneStore.roomKey(route.world, route.id), route.data.getString("branchId"));
        }
        var installedFiles = new ArrayList<Path>();
        try { store.transaction(() -> {
            var registry = new WorldRegistry(context, store);
            for (var world : worlds.values()) {
                if (registry.find(world.id()) == null) continue;
                if (!world.id().equals(LivingWorld.DEFAULT_WORLD) || !store.snapshotRows(world.id()).isEmpty()
                        || store.list(WorldCheckpoint.KIND, world.id()).length() != 0)
                    throw new IOException("backup_world_conflict");
            }
            for (var row : globals) {
                var existing = store.get(row.kind, row.id);
                if (row.kind.equals("card")) {
                    var file = cardFile(row.data);
                    var asset = cards.get(file);
                    if (asset == null || !row.id.equals(asset.owner)) throw new IOException("backup_card_resource_missing");
                    var document = asset.data.getJSONObject("document");
                    byte[] encoded = sanitize(document).toString().getBytes(StandardCharsets.UTF_8);
                    if (encoded.length > CharacterCardFile.JSON_LIMIT) throw new IOException("backup_card_size");
                    if (existing == null) {
                        Files.createDirectories(cardFolder(context));
                        installCard(cardFolder(context).resolve(file + ".json"), encoded, installedFiles);
                        if (row.data.optBoolean("has_cover")) {
                            byte[] cover = android.util.Base64.decode(asset.data.getString("cover"), android.util.Base64.DEFAULT);
                            if (cover.length < 8 || cover.length > 10 * 1024 * 1024
                                    || cover[0] != (byte) 0x89 || cover[1] != 'P' || cover[2] != 'N' || cover[3] != 'G')
                                throw new IOException("backup_card_cover");
                            installCard(cardFolder(context).resolve(file + ".png"), cover, installedFiles);
                        }
                    }
                }
                if (existing != null && !row.kind.equals("world_registry")) {
                    if (!existing.toString().equals(row.data.toString())) throw new IOException("backup_record_conflict");
                    continue;
                }
                store.put(row.kind, row.id, row.owner, row.data);
            }
            for (var world : byWorld.entrySet()) store.writeWorldRows(world.getKey(), world.getValue());
            for (var row : unresolved) {
                var raw = row.data;
                restoreLocal(store, raw.getString("kind"), raw.getString("id"), raw.getString("owner"), raw.getJSONObject("data"));
                restoreLocal(store, "world_migration_pending", row.id, raw.getString("kind"), raw.getJSONObject("marker"));
            }
            return null;
        }); } catch (Exception error) {
            for (var path : installedFiles) Files.deleteIfExists(path);
            throw error;
        }
        update.apply();
        return new Restore(List.copyOf(worlds.keySet()), rows.length());
    }

    static boolean validWorld(String id) {
        return id.equals(LivingWorld.DEFAULT_WORLD) || id.matches("world-[0-9a-f-]{36}");
    }

    static void restoreLocal(PhoneStore store, String kind, String id, String owner, JSONObject data) throws Exception {
        var db = store.getWritableDatabase();
        try (var old = db.rawQuery("SELECT owner,data FROM local_records WHERE kind=? AND id=?", new String[]{kind,id})) {
            if (old.moveToFirst()) {
                if (!owner.equals(old.getString(0)) || !data.toString().equals(new JSONObject(old.getString(1)).toString()))
                    throw new IOException("backup_record_conflict");
                return;
            }
        }
        db.execSQL("INSERT INTO local_records(kind,id,owner,data) VALUES(?,?,?,?)",
                new Object[]{kind,id,owner,data.toString()});
    }

    static Path cardFolder(Context context) { return context.getFilesDir().toPath().resolve("phone_data"); }

    static String cardFile(JSONObject row) throws Exception {
        String file = row.getString("file");
        if (!file.matches("[0-9a-f-]{36}")) throw new IOException("backup_card_file");
        return file;
    }

    static void installCard(Path target, byte[] bytes, List<Path> installed) throws IOException {
        if (Files.exists(target)) {
            if (Files.size(target) != bytes.length || !java.util.Arrays.equals(Files.readAllBytes(target), bytes))
                throw new IOException("backup_card_conflict");
            return;
        }
        var temporary = Files.createTempFile(target.getParent(), "restore-", ".tmp");
        try {
            Files.write(temporary, bytes, StandardOpenOption.TRUNCATE_EXISTING);
            Files.move(temporary, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            installed.add(target);
        } finally { Files.deleteIfExists(temporary); }
    }

    private static void validateWorld(List<PhoneStore.WorldRow> rows, String world) throws IOException {
        var branches = new HashSet<String>();
        var shared = new HashSet<String>();
        for (var row : rows) {
            if (row.kind().equals("branch")) branches.add(row.id());
            if (row.kind().equals(GroupEncounterMemory.RECORD)) shared.add(row.id());
        }
        for (var row : rows) {
            if (Set.of("turn", "inherited", "world_encounter_transcript").contains(row.kind()) && !branches.contains(row.owner()))
                throw new IOException("backup_branch_reference");
            String event = row.data().optString("sharedEventId");
            if (row.kind().equals("world_encounter_transcript") && !event.isEmpty() && !shared.contains(event))
                throw new IOException("backup_shared_reference");
            if (row.kind().equals(WorldAppointments.KIND) && !world.equals(row.data().optString("worldId")))
                throw new IOException("backup_appointment_world");
        }
    }

    static String resourceVersions(Context context) throws Exception {
        return LivingWorld.readAsset(context, "character-content-v1.json").getInt("schemaVersion") + "/"
                + LivingWorld.readAsset(context, "world-scene-capabilities-v1.json").getInt("schemaVersion");
    }

    static Object sanitize(Object value) throws Exception {
        if (value instanceof JSONObject object) {
            var result = new JSONObject();
            for (var keys = object.keys(); keys.hasNext();) {
                String key = keys.next();
                String normalized = key.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
                if (!SECRETS.contains(normalized)) result.put(key, sanitize(object.get(key)));
            }
            return result;
        }
        if (value instanceof JSONArray array) {
            var result = new JSONArray();
            for (int index = 0; index < array.length(); index++) result.put(sanitize(array.get(index)));
            return result;
        }
        return value;
    }

    private WorldBackup() {}
}
