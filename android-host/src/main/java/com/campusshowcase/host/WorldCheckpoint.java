package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

final class WorldCheckpoint {
    static final String KIND = "world_checkpoint";
    static final String AUTOMATIC_ENABLED = "automaticWorldCheckpointEnabled";
    static final String MEMORY_ANCHORS_ENABLED = "worldMemoryAnchorEnabled";
    static final String MAX_COUNT = "automaticWorldCheckpointMaxCount";
    static final String MAX_MIB = "automaticWorldCheckpointMaxMiB";
    static final int DEFAULT_COUNT = 12, DEFAULT_MIB = 32;
    static final String BEFORE_CHOICE = "BEFORE_IMPORTANT_CHOICE";
    static final String BEFORE_APPOINTMENT = "BEFORE_IMPORTANT_APPOINTMENT";
    static final String AFTER_COMPLETION = "AFTER_MAJOR_STORY_COMPLETION";
    private static final long MIB = 1024L * 1024;
    private static final String SNAPSHOT = "world_checkpoint_snapshot";
    private static final String SNAPSHOT_ROW = "world_checkpoint_row";
    private static final String FORK = "world_fork_source";
    private static final Set<String> TRANSIENT = Set.of("speech", "speech_replay", "call", "rewind", "agent_task",
            "autonomous_narrative_candidate");
    private static final Set<String> BRANCH_ROWS = Set.of("turn", "inherited", "world_encounter_transcript");

    static final class AutomaticUnavailable extends IllegalStateException {
        AutomaticUnavailable(String message) { super(message); }
    }

    record Anchor(String branch, String arc, String transition, String appointment, long sequence, JSONObject point) {
        JSONObject json(String world, String reason) throws Exception {
            return PhoneClient.object("worldId", world, "characterId", point.getString("characterId"),
                    "memoryBranchId", branch, "memoryNodeId", point.getString("memoryNodeId"),
                    "messageId", point.opt("messageId"), "branchRevision", point.getLong("branchRevision"),
                    "arcId", arc, "transitionId", transition, "appointmentId", appointment,
                    "logicalSequence", sequence, "checkpointReason", reason);
        }
    }

    private record Snapshot(JSONObject heads, List<JSONObject> rows, long bytes) {}

    record Entry(String id, String world, Instant worldTime, Instant created, int revision, String reason,
                 JSONObject heads, int records) {
        JSONObject json() throws Exception {
            return PhoneClient.object("snapshotVersion", 1, "checkpointId", id, "worldId", world,
                    "worldTimeUtc", worldTime.toString(), "createdAtUtc", created.toString(),
                    "worldRevision", revision, "reason", reason, "characterBranchHeads", heads, "records", records);
        }

        static Entry read(JSONObject row) throws Exception {
            if (row.getInt("snapshotVersion") != 1) throw new IllegalArgumentException("checkpoint_version");
            return new Entry(row.getString("checkpointId"), row.getString("worldId"),
                    Instant.parse(row.getString("worldTimeUtc")), Instant.parse(row.getString("createdAtUtc")),
                    row.getInt("worldRevision"), row.getString("reason"), row.getJSONObject("characterBranchHeads"),
                    row.getInt("records"));
        }
    }

    private final Context context;
    private final PhoneStore store;
    private final WorldRegistry registry;

    WorldCheckpoint(Context context, PhoneStore store) {
        this.context = context.getApplicationContext();
        this.store = store;
        registry = new WorldRegistry(context, store);
    }

    List<Entry> list(String world) throws Exception {
        var entries = new ArrayList<Entry>();
        var rows = store.recent(KIND, world, 50);
        for (int i = rows.length() - 1; i >= 0; i--) entries.add(Entry.read(rows.getJSONObject(i)));
        return entries;
    }

    void removeUnused(String id) throws Exception {
        store.transaction(() -> {
            var point = store.get(KIND, id);
            if (point == null) return null;
            for (var world : registry.entries())
                if (id.equals(world.checkpoint())) throw new IllegalStateException("checkpoint_in_use");
            store.getWritableDatabase().delete("local_records", "kind=? AND owner=?", new String[]{SNAPSHOT_ROW, id});
            store.remove(SNAPSHOT, id);
            store.remove(KIND, id);
            return null;
        });
    }

    Entry create(WorldScope expected, Instant worldTime, String reason) throws Exception {
        if (expected.worldId().endsWith(".debug")) throw new IllegalArgumentException("world_debug");
        var entry = WorldScope.whenCurrent(context, expected, () -> store.transaction(() -> {
            var source = registry.require(expected.worldId());
            return publish(source, worldTime, reason, snapshot(source.id(), worldTime, List.of()), new JSONArray(), false);
        }));
        if (entry == null) throw new IllegalStateException("world_changed");
        return entry;
    }

    private Snapshot snapshot(String world, Instant worldTime, List<Anchor> anchors) throws Exception {
        var rows = store.snapshotRows(world);
        var heads = new JSONObject();
        var preferences = WorldScope.settings(context);
        var copy = new ArrayList<JSONObject>();
        long bytes = 0;
        for (var row : rows) {
            if (row.kind().equals("branch") && row.data().optString("status").equals("active")) {
                String preferred = CharacterLife.preferredRoom(preferences, row.owner(), world);
                if (!heads.has(row.owner()) || preferred.equals(row.id())) heads.put(row.owner(), row.id());
            }
            if (row.kind().equals(WorldSimulationEngine.STATE_KIND)) {
                var watermark = Instant.parse(row.data().getString("lastSimulatedAtUtc"));
                if (watermark.isAfter(worldTime)) throw new IllegalStateException("world_clock_behind");
            }
            if (settled(row)) {
                var rowData = row.data();
                if (row.kind().equals("turn")) rowData.remove("agent_task_id");
                var logicalRow = PhoneClient.object("kind", row.kind(), "id", row.id(), "owner", row.owner(), "data", rowData);
                copy.add(logicalRow);
                bytes += logicalRow.toString().getBytes(StandardCharsets.UTF_8).length;
            }
        }
        for (Anchor anchor : anchors) heads.put(anchor.point.getString("characterId"), anchor.branch);
        return new Snapshot(heads, copy, bytes);
    }

    private Entry publish(WorldRegistry.Entry source, Instant worldTime, String reason, Snapshot copy,
                          JSONArray anchors, boolean automatic) throws Exception {
        String world = source.id(), id = UUID.randomUUID().toString();
        for (int index = 0; index < copy.rows.size(); index++)
            store.put(SNAPSHOT_ROW, id + "/" + index, id, copy.rows.get(index));
        var entry = new Entry(id, world, worldTime, Instant.now(), source.revision(), reason, copy.heads, copy.rows.size());
        store.put(SNAPSHOT, id, world, PhoneClient.object("worldTimezone", source.clock().zone().getId()));
        store.put(KIND, id, world, entry.json().put("automatic", automatic).put("snapshotBytes", copy.bytes)
                .put("memoryAnchors", anchors));
        return entry;
    }

    static boolean automaticEnabled(SharedPreferences settings) {
        return settings.getBoolean(AUTOMATIC_ENABLED, false);
    }

    static String pauseReason(SharedPreferences settings, String world) {
        return automaticEnabled(settings) ? settings.getString("automaticWorldCheckpointPause:" + world, "") : "";
    }

    private static String pauseKey(String world) { return "automaticWorldCheckpointPause:" + world; }

    // Called inside the choice, booking, or encounter-settlement transaction.
    Entry milestone(String world, Instant at, String reason, List<Anchor> anchors) throws Exception {
        var settings = WorldScope.settings(context);
        if (!automaticEnabled(settings) || world.endsWith(".debug")) return null;
        if (!world.equals(store.world())) throw new IllegalStateException("world_changed");
        var source = registry.require(world);
        if (AFTER_COMPLETION.equals(reason)) {
            JSONObject simulation = store.get(WorldSimulationEngine.STATE_KIND, world);
            if (simulation != null) {
                Instant watermark = Instant.parse(simulation.getString("lastSimulatedAtUtc"));
                if (watermark.isAfter(at)) at = watermark;
            }
        }
        var copy = snapshot(world, at, anchors);
        var links = new JSONArray();
        for (Anchor anchor : anchors) links.put(anchor.json(world, reason));
        var entries = store.list(KIND, world);
        int count = 0;
        long bytes = 0;
        for (int index = entries.length() - 1; index >= 0; index--) {
            var row = entries.getJSONObject(index);
            if (!row.optBoolean("automatic")) continue;
            count++;
            bytes += row.getLong("snapshotBytes");
            if (sameState(row, source, at, copy)) {
                var previous = row.optJSONArray("memoryAnchors");
                for (int i = 0; i < links.length(); i++) {
                    JSONObject link = links.getJSONObject(i);
                    boolean present = false;
                    for (int j = 0; j < previous.length(); j++)
                        if (link.toString().equals(previous.getJSONObject(j).toString())) present = true;
                    if (!present) previous.put(link);
                }
                store.put(KIND, row.getString("checkpointId"), world, row);
                settings.edit().remove(pauseKey(world)).apply();
                return Entry.read(row);
            }
        }
        int limit = Math.max(1, Math.min(50, settings.getInt(MAX_COUNT, DEFAULT_COUNT)));
        long budget = Math.max(1, Math.min(512, settings.getInt(MAX_MIB, DEFAULT_MIB))) * MIB;
        long available = context.getDatabasePath("dimension_phone.db").getParentFile().getUsableSpace();
        if (count >= limit || bytes + copy.bytes > budget || available < copy.bytes + 8 * MIB) {
            settings.edit().putString(pauseKey(world), "automatic_checkpoint_budget").apply();
            throw new AutomaticUnavailable("automatic_checkpoint_budget");
        }
        Entry entry = publish(source, at, reason, copy, links, true);
        settings.edit().remove(pauseKey(world)).apply();
        return entry;
    }

    private boolean sameState(JSONObject row, WorldRegistry.Entry source, Instant at, Snapshot copy) throws Exception {
        if (!row.getString("worldTimeUtc").equals(at.toString()) || row.getInt("worldRevision") != source.revision()
                || row.getInt("records") != copy.rows.size() || row.getLong("snapshotBytes") != copy.bytes
                || !row.getJSONObject("characterBranchHeads").toString().equals(copy.heads.toString())) return false;
        var prior = store.list(SNAPSHOT_ROW, row.getString("checkpointId"));
        if (prior.length() != copy.rows.size()) return false;
        for (int i = 0; i < prior.length(); i++)
            if (!prior.getJSONObject(i).toString().equals(copy.rows.get(i).toString())) return false;
        return true;
    }

    static JSONArray memoryOptions(PhoneStore store, String world, String actor, String branch, String node,
                                   JSONArray visible) throws Exception {
        var options = new JSONArray();
        var rows = store.list(KIND, world);
        for (int i = rows.length() - 1; i >= 0; i--) {
            var row = rows.getJSONObject(i);
            var anchors = row.optJSONArray("memoryAnchors");
            if (anchors == null || !world.equals(row.optString("worldId"))
                    || !branch.equals(row.getJSONObject("characterBranchHeads").optString(actor))) continue;
            for (int j = 0; j < anchors.length(); j++) {
                var anchor = anchors.getJSONObject(j);
                if (!world.equals(anchor.optString("worldId")) || !actor.equals(anchor.optString("characterId"))
                        || !branch.equals(anchor.optString("memoryBranchId")) || !node.equals(anchor.optString("memoryNodeId")))
                    continue;
                if (!anchor.isNull("messageId") && !hasMessage(visible, anchor.getString("messageId"))) continue;
                options.put(new JSONObject(anchor.toString()).put("checkpointId", row.getString("checkpointId"))
                        .put("worldTimeUtc", row.getString("worldTimeUtc")));
            }
        }
        return options;
    }

    private static boolean hasMessage(JSONArray visible, String id) {
        for (int i = 0; i < visible.length(); i++)
            if (id.equals(visible.optJSONObject(i).optString("id"))) return true;
        return false;
    }

    private static boolean settled(PhoneStore.WorldRow row) {
        if (TRANSIENT.contains(row.kind())) return false;
        if (row.kind().equals("life_execution")) return WorldEventLedger.committed(row.data());
        if (!row.kind().equals("turn")) return true;
        return row.data().optString("status").equals("completed") && !row.data().optBoolean("removed");
    }

    WorldRegistry.Entry fork(String checkpoint, String displayName, UUID operation, LivingWorld world) throws Exception {
        String id = "world-" + operation;
        String name = displayName.strip();
        if (name.isEmpty() || name.length() > 64) throw new IllegalArgumentException("world_name");
        var result = store.transaction(() -> {
            var existing = registry.find(id);
            if (existing != null) {
                if (!existing.checkpoint().equals(checkpoint)) throw new IllegalArgumentException("fork_operation");
                return existing;
            }
            var metadata = store.get(KIND, checkpoint);
            var data = store.get(SNAPSHOT, checkpoint);
            if (metadata == null || data == null) throw new IllegalArgumentException("checkpoint_missing");
            var source = Entry.read(metadata);
            var rows = store.list(SNAPSHOT_ROW, checkpoint);
            if (rows.length() != source.records) throw new IllegalArgumentException("checkpoint_incomplete");
            var rebase = new References(source.world, id);
            var zone = ZoneId.of(data.getString("worldTimezone"));
            var copied = rowsForFork(source, rows, rebase, world, zone);
            var now = Instant.now();
            var clock = new WorldClock.Mapping(WorldClock.Mode.OFFSET_TIME, zone, now, source.worldTime);
            var entry = new WorldRegistry.Entry(id, name, source.world, checkpoint, id, now, now, clock, false, false, 1);
            store.writeWorldRows(id, copied);
            store.put(FORK, id, source.world, PhoneClient.object("sourceWorldId", source.world, "checkpointId", checkpoint,
                    "forkWorldTimeUtc", source.worldTime.toString(), "worldRevision", source.revision,
                    "characterBranchHeads", source.heads, "referenceMapping", "world_token_v1"));
            registry.write(entry);
            return entry;
        });
        var fork = store.get(FORK, result.id());
        var update = WorldScope.settings(context).edit();
        var heads = fork.getJSONObject("characterBranchHeads");
        for (Iterator<String> keys = heads.keys(); keys.hasNext();) {
            String actor = keys.next();
            String key = PhoneStore.roomKey(result.id(), actor);
            if (!WorldScope.settings(context).contains(key)) update.putString(key, heads.getString(actor));
        }
        update.apply();
        return result;
    }

    private static List<PhoneStore.WorldRow> rowsForFork(Entry entry, JSONArray rows, References references,
                                                         LivingWorld world, ZoneId checkpointZone) throws Exception {
        var result = new ArrayList<PhoneStore.WorldRow>();
        var selected = new HashSet<String>();
        for (Iterator<String> keys = entry.heads.keys(); keys.hasNext();) selected.add(entry.heads.getString(keys.next()));
        var branches = new HashMap<String, JSONObject>();
        var turnOwners = new HashMap<String, String>();
        var parsed = new ArrayList<PhoneStore.WorldRow>();
        for (int i = 0; i < rows.length(); i++) {
            var row = rows.getJSONObject(i);
            var value = new PhoneStore.WorldRow(row.getString("kind"), row.getString("id"), row.getString("owner"),
                    row.getJSONObject("data"));
            if (value.kind().equals("branch")) branches.put(value.id(), value.data());
            if (value.kind().equals("turn")) turnOwners.put(value.id(), value.owner());
            parsed.add(value);
        }
        var ancestors = new HashSet<>(selected);
        var routePoints = new HashSet<String>();
        var queue = new ArrayList<>(selected);
        for (int i = 0; i < queue.size(); i++) {
            var branch = branches.get(queue.get(i));
            if (branch == null) throw new IllegalArgumentException("checkpoint_branch_missing");
            String parent = branch.optString("parent_node");
            String owner = branches.containsKey(parent) ? parent : turnOwners.get(parent);
            if (owner != null) {
                routePoints.add(parent);
                if (ancestors.add(owner)) queue.add(owner);
            }
        }
        var inheritedAppointments = new ArrayList<WorldAppointments.Appointment>();
        for (var row : parsed) {
            if (row.kind().equals("branch") && !ancestors.contains(row.id())) continue;
            if (BRANCH_ROWS.contains(row.kind()) && !selected.contains(row.owner()) && !routePoints.contains(row.id())) continue;
            if (!row.data().optString("branchId").isEmpty() && !selected.contains(row.data().optString("branchId"))) continue;
            var data = references.object(row.data());
            if (row.kind().equals("branch"))
                data.put("inheritedThroughTurnSeq", data.optLong("seq"));
            if (row.kind().equals(WorldSimulationEngine.STATE_KIND)) {
                data.put("lastSimulatedAtUtc", entry.worldTime.toString());
                data.put("minimumEventStartAtUtc", entry.worldTime.toString());
                data.put("active", new JSONArray());
                data.put("interrupted", new JSONObject());
            }
            if (row.kind().equals(WorldAppointments.KIND)) {
                var booking = WorldAppointments.Appointment.read(data);
                if (!selected.contains(booking.branchId())) continue;
                var state = WorldAppointments.statusAt(booking, entry.worldTime);
                booking = booking.withStatus(state).withoutReminders(booking.revision());
                if (state == WorldAppointments.Status.confirmed && booking.start().isAfter(entry.worldTime)) {
                    var scene = world.simulationScenes().get(booking.scene());
                    try {
                        if (!world.canInheritAppointment(booking, checkpointZone))
                            throw new IllegalArgumentException("appointment_schedule");
                        WorldAppointments.validate(booking, inheritedAppointments, scene == null ? 0 : scene.maxVerifiedActors(),
                                entry.worldTime);
                    } catch (IllegalArgumentException conflict) {
                        booking = booking.withStatus(WorldAppointments.Status.cancelled);
                    }
                }
                inheritedAppointments.add(booking);
                data = booking.json();
            }
            result.add(new PhoneStore.WorldRow(row.kind(), references.key(row.id()), references.key(row.owner()), data));
        }
        return result;
    }

    private static final class References {
        private final Pattern identity;
        private final String target;

        References(String source, String target) {
            identity = Pattern.compile("(?<![a-zA-Z0-9_-])" + Pattern.quote(source) + "(?![a-zA-Z0-9_-])");
            this.target = target;
        }

        String key(String value) { return identity.matcher(value).replaceAll(target); }

        JSONObject object(JSONObject source) throws Exception {
            var result = new JSONObject();
            for (Iterator<String> keys = source.keys(); keys.hasNext();) {
                String key = keys.next();
                String field = key.toLowerCase(Locale.ROOT);
                boolean reference = field.endsWith("id") || field.endsWith("ids") || field.endsWith("key")
                        || field.equals("world") || field.equals("source") || field.equals("appointment");
                result.put(key, value(source.get(key), reference));
            }
            return result;
        }

        private Object value(Object value, boolean reference) throws Exception {
            if (value instanceof JSONObject object) return object(object);
            if (value instanceof JSONArray array) {
                var copy = new JSONArray();
                for (int i = 0; i < array.length(); i++) copy.put(value(array.get(i), reference));
                return copy;
            }
            return reference && value instanceof String text ? key(text) : value;
        }
    }
}
