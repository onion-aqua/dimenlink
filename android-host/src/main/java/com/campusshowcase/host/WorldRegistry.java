package com.campusshowcase.host;

import android.content.Context;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONObject;

final class WorldRegistry {
    static final String ENABLED = "multiWorldEnabled";
    static final String KIND = "world_registry";
    private static final String CATALOG = "world_registry_catalog";
    private static final ConcurrentHashMap<String, Entry> clocks = new ConcurrentHashMap<>();

    record Entry(String id, String name, String parent, String checkpoint, String seed, Instant created,
                 Instant opened, WorldClock.Mapping clock, boolean archived, boolean proactive, int revision) {
        JSONObject json() throws Exception {
            return PhoneClient.object("schemaVersion", 1, "worldId", id, "displayName", name,
                    "parentWorldId", nullable(parent), "forkCheckpointId", nullable(checkpoint), "worldSeed", seed,
                    "createdAtUtc", created.toString(), "lastOpenedAtUtc", opened.toString(), "clockMode", clock.mode().name(),
                    "worldTimezone", clock.zone().getId(), "realAnchorUtc", clock.realAnchor().toString(),
                    "worldAnchorUtc", clock.worldAnchor().toString(), "archived", archived, "proactive", proactive,
                    "revision", revision);
        }

        static Entry read(JSONObject row) throws Exception {
            if (row.getInt("schemaVersion") != 1) throw new IllegalArgumentException("world_registry_version");
            var clock = new WorldClock.Mapping(WorldClock.Mode.valueOf(row.getString("clockMode")),
                    ZoneId.of(row.getString("worldTimezone")), Instant.parse(row.getString("realAnchorUtc")),
                    Instant.parse(row.getString("worldAnchorUtc")));
            return new Entry(row.getString("worldId"), row.getString("displayName"), optional(row, "parentWorldId"),
                    optional(row, "forkCheckpointId"), row.getString("worldSeed"), Instant.parse(row.getString("createdAtUtc")),
                    Instant.parse(row.getString("lastOpenedAtUtc")), clock, row.getBoolean("archived"),
                    row.getBoolean("proactive"), row.getInt("revision"));
        }
    }

    private final Context context;
    private final PhoneStore store;

    WorldRegistry(Context context, PhoneStore store) {
        this.context = context.getApplicationContext();
        this.store = store;
    }

    static boolean enabled(Context context) { return WorldScope.settings(context).getBoolean(ENABLED, false); }

    static WorldClock.Mapping mapping(String id, ZoneId defaultZone) {
        var registered = clocks.get(id);
        if (registered != null) return registered.clock;
        return new WorldClock.Mapping(WorldClock.Mode.REAL_TIME, defaultZone, Instant.EPOCH, Instant.EPOCH);
    }

    static boolean permitsProactive(Context context, String world) {
        if (world.endsWith(".debug")) return false;
        var record = clocks.get(world);
        return record == null ? world.equals(LivingWorld.DEFAULT_WORLD) || !enabled(context) : record.proactive;
    }

    void initialize(String id, ZoneId zone) throws Exception {
        Entry entry = find(id);
        if (entry == null && !id.endsWith(".debug") && id.equals(LivingWorld.DEFAULT_WORLD)) {
            Instant time = Instant.now();
            entry = new Entry(id, "初星学园", "", "", "campus-default", time, time,
                    new WorldClock.Mapping(WorldClock.Mode.REAL_TIME, zone, time, time), false, true, 1);
            write(entry);
        }
        if (entry == null) return;
        clocks.put(id, entry);
        store.inWorld(id, () -> {
            var simulation = store.get(WorldSimulationEngine.STATE_KIND, id);
            if (simulation != null)
                WorldClock.restoreWatermark(id, Instant.parse(simulation.getString("lastSimulatedAtUtc")));
            return null;
        });
    }

    Entry find(String id) throws Exception {
        var row = store.get(KIND, id);
        return row == null ? null : Entry.read(row);
    }

    List<Entry> entries() throws Exception {
        var result = new ArrayList<Entry>();
        var rows = store.list(KIND, CATALOG);
        for (int index = 0; index < rows.length(); index++) result.add(Entry.read(rows.getJSONObject(index)));
        result.sort(Comparator.comparing(Entry::created).thenComparing(Entry::id));
        return result;
    }

    Entry createBlank(String name, ZoneId zone) throws Exception {
        String id = "world-" + UUID.randomUUID();
        Instant now = Instant.now();
        var entry = new Entry(id, name(name), "", "", id, now, now,
                new WorldClock.Mapping(WorldClock.Mode.REAL_TIME, zone, now, now), false, false, 1);
        write(entry);
        return entry;
    }

    Entry edit(String id, String displayName, boolean archived, boolean proactive) throws Exception {
        var entry = require(id);
        if (archived && WorldScope.capture(context).worldId().equals(id)) throw new IllegalArgumentException("world_active");
        var updated = new Entry(id, name(displayName), entry.parent, entry.checkpoint, entry.seed, entry.created, entry.opened,
                entry.clock, archived, proactive, entry.revision + 1);
        write(updated);
        return updated;
    }

    void setZone(String id, ZoneId zone) throws Exception {
        var entry = require(id);
        var previous = entry.clock;
        write(new Entry(id, entry.name, entry.parent, entry.checkpoint, entry.seed, entry.created, entry.opened,
                new WorldClock.Mapping(previous.mode(), zone, previous.realAnchor(), previous.worldAnchor()),
                entry.archived, entry.proactive, entry.revision + 1));
    }

    Entry require(String id) throws Exception {
        Entry result = find(id);
        if (result == null) throw new IllegalArgumentException("world_missing");
        return result;
    }

    void deleteEmpty(String id) throws Exception {
        store.transaction(() -> {
            var entry = require(id);
            if (!entry.archived || id.equals(LivingWorld.DEFAULT_WORLD) || id.equals(WorldScope.capture(context).worldId())
                    || entries().stream().anyMatch(child -> child.parent.equals(id))
                    || store.list(WorldCheckpoint.KIND, id).length() != 0 || !store.snapshotRows(id).isEmpty())
                throw new IllegalArgumentException("world_has_history");
            store.removeWorldRows(id);
            store.remove(KIND, id);
            return null;
        });
        clocks.remove(id);
    }

    void write(Entry entry) throws Exception {
        store.put(KIND, entry.id, CATALOG, entry.json());
        clocks.put(entry.id, entry);
    }

    void switchTo(WorldScope expected, String target) throws Exception {
        Boolean changed = WorldScope.whenCurrent(context, expected, () -> {
            var entry = require(target);
            if (entry.archived) throw new IllegalArgumentException("world_archived");
            WorldClock.flush(context, expected.worldId());
            initialize(target, entry.clock.zone());
            write(new Entry(entry.id, entry.name, entry.parent, entry.checkpoint, entry.seed, entry.created, Instant.now(),
                    entry.clock, false, entry.proactive, entry.revision));
            WorldScope.activate(context, expected, target);
            return true;
        });
        if (changed == null) throw new IllegalStateException("world_changed");
    }

    private static String name(String value) {
        String name = value.strip();
        if (name.isEmpty() || name.length() > 64) throw new IllegalArgumentException("world_name");
        return name;
    }

    private static Object nullable(String value) { return value.isEmpty() ? JSONObject.NULL : value; }
    private static String optional(JSONObject row, String key) { return row.isNull(key) ? "" : row.optString(key); }
}
