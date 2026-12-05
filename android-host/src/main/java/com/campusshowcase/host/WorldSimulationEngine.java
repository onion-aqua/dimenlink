package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONObject;

final class WorldSimulationEngine {
    static final String ENABLED = "worldSimulationEnabled";
    static final String OFFLINE = "offlineSimulationEnabled";
    static final String ACTIVITIES = "npcAutonomousActivityEnabled";
    static final String SOCIAL = "npcAutonomousSocialEnabled";
    static final String PERSONAL_MEMORY = "npcPersonalLifeMemoryEnabled";
    static final String RELATIONSHIPS = "npcRelationshipGraphV2Enabled";
    static final String TRANSFER = "knowledgeTransferEnabled";
    static final String TIMELINE = "worldLifeTimelineEnabled";
    static final String SOCIAL_DAILY_LIMIT = "npcSocialDailyLimit";
    static final String STATE_KIND = "world_simulation_state";
    static final String EVENT_KIND = "world_simulation_event";
    static final String PROJECTION_KIND = "world_life_projection";
    private static final Duration FOREGROUND_INTERVAL = Duration.ofMinutes(20);
    private static final int LIMIT_PER_ROLE = 40;
    private static WorldSimulationRules.Config bundledRules;
    private final Context context;
    private final PhoneStore store;
    private final SharedPreferences preferences;
    private final WorldSimulationRules.Config rules;

    WorldSimulationEngine(Context context, PhoneStore store) throws Exception {
        this.context = context;
        this.store = store;
        preferences = context.getSharedPreferences("host", Context.MODE_PRIVATE);
        rules = rules(context);
    }

    private static synchronized WorldSimulationRules.Config rules(Context context) throws Exception {
        if (bundledRules == null) bundledRules = WorldSimulationRules.Config.read(
                LivingWorld.readAsset(context, "world-simulation-rules-v1.json"));
        return bundledRules;
    }

    static boolean enabled(SharedPreferences preferences) { return preferences.getBoolean(ENABLED, true); }

    record Advance(String worldId, List<JSONObject> completed, int active, int conflicts, Instant watermark,
                   int socialCandidates) {}
    record TimeRange(Instant from, Instant minimumStart, Instant watermark, boolean advances) {}

    static TimeRange timeRange(Instant prior, Instant restriction, Instant now, Duration detail,
                               boolean offline, boolean policyChanged) {
        if (prior == null) return new TimeRange(now, now, now, true);
        if (!now.isAfter(prior)) return new TimeRange(prior, restriction, prior, false);
        if (policyChanged) return new TimeRange(now, now, now, true);
        Duration elapsed = Duration.between(prior, now);
        if (!offline && elapsed.compareTo(FOREGROUND_INTERVAL) > 0) return new TimeRange(now, now, now, true);
        Instant floor = now.minus(detail);
        boolean clipped = prior.isBefore(floor);
        Instant from = clipped ? floor : prior;
        Instant minimumStart = clipped ? floor : restriction;
        return new TimeRange(from, minimumStart, now, true);
    }

    Advance advance(LivingWorld world, Instant now) throws Exception {
        String worldId = world.worldSaveId();
        if (!enabled(preferences)) return new Advance(worldId, List.of(), 0, 0, now, 0);
        ZoneId zone = world.timezone();
        var schedules = world.simulationSchedules();
        String version = String.join(",", schedules.characters().stream()
                .map(slot -> slot.id() + ":" + slot.version()).sorted().collect(Collectors.toList()));
        boolean routine = preferences.getBoolean(ACTIVITIES, true);
        boolean social = preferences.getBoolean(SOCIAL, true);
        boolean offline = preferences.getBoolean(OFFLINE, true);
        int socialLimit = Math.max(0, Math.min(4, preferences.getInt(SOCIAL_DAILY_LIMIT, rules.dailyLimit())));
        var policy = rules.withDailyLimit(socialLimit);
        return store.transaction(() -> {
            JSONObject prior = store.get(STATE_KIND, worldId);
            Instant last = prior == null ? null : Instant.parse(prior.getString("lastSimulatedAtUtc"));
            Instant restricted = prior == null ? now : Instant.parse(prior.getString("minimumEventStartAtUtc"));
            boolean reconfigured = prior != null && (!zone.getId().equals(prior.optString("worldTimezone"))
                    || !schedules.seed().equals(prior.optString("worldSeed"))
                    || !version.equals(prior.optString("scheduleVersion"))
                    || rules.version() != prior.optInt("simulationRuleVersion")
                    || routine != prior.optBoolean("routineEnabled") || social != prior.optBoolean("socialEnabled")
                    || offline != prior.optBoolean("offlineEnabled")
                    || socialLimit != prior.optInt("socialDailyLimit", rules.dailyLimit()));
            var range = timeRange(last, restricted, now, rules.offlineDetail(), offline, reconfigured);
            if (!range.advances()) return new Advance(worldId, List.of(), 0, 0, range.watermark(), 0);

            var recent = recentSocial(worldId, range.from().minus(Duration.ofDays(1)));
            var blocks = world.simulationBlocks(range.from().minus(Duration.ofDays(1)), now);
            blocks.addAll(presentedBlocks(worldId, range.from().minus(Duration.ofDays(1))));
            var plan = WorldSimulationRules.plan(policy, schedules, world.simulationScenes(), worldId, zone,
                    range.from(), now, routine, social, blocks, recent);
            Map<String, Instant> interrupted = interruptions(prior, plan, now);
            var visible = new JSONArray();
            for (var event : plan.active()) {
                if (!event.start().isBefore(range.minimumStart()) && !interrupted.containsKey(event.id()))
                    visible.put(event.json(worldId, rules.version(), "ACTIVE"));
            }
            var committed = new ArrayList<JSONObject>();
            String latest = prior == null ? "" : prior.optString("recentCommittedEventId");
            for (var event : plan.completed()) {
                if (event.start().isBefore(range.minimumStart()) || interrupted.containsKey(event.id())
                        || store.get(EVENT_KIND, event.id()) != null) continue;
                JSONObject row = commit(worldId, event);
                latest = event.id();
                committed.add(row);
            }
            var skipped = new JSONObject();
            for (var item : interrupted.entrySet()) if (item.getValue().isAfter(now)) skipped.put(item.getKey(), item.getValue().toString());
            store.put(STATE_KIND, worldId, worldId, PhoneClient.object("worldId", worldId, "worldTimezone", zone.getId(),
                    "worldSeed", schedules.seed(), "lastSimulatedAtUtc", range.watermark().toString(),
                    "minimumEventStartAtUtc", range.minimumStart().toString(), "scheduleVersion", version,
                    "simulationRuleVersion", rules.version(), "branchScope", "WORLD", "recentCommittedEventId", latest,
                    "routineEnabled", routine, "socialEnabled", social, "offlineEnabled", offline, "socialDailyLimit", socialLimit,
                    "active", visible, "interrupted", skipped));
            NarrativeDirector.observe(context, store, world, now);
            return new Advance(worldId, List.copyOf(committed), visible.length(), plan.conflicts(), range.watermark(),
                    plan.socialCandidates());
        });
    }

    private JSONObject commit(String world, WorldSimulationRules.Event event) throws Exception {
        JSONObject row = event.json(world, rules.version(), "COMPLETED");
        store.put(EVENT_KIND, event.id(), world, row);
        for (String actor : event.actors()) {
            store.put(PROJECTION_KIND, event.id() + "/" + actor, projectionOwner(world, actor),
                    PhoneClient.object("eventId", event.id(), "worldId", world, "characterId", actor, "visibility", "PARTICIPANTS"));
        }
        if (event.social() && NpcRelationshipGraph.enabled(preferences))
            NpcRelationshipGraph.commitSimulated(store, row);
        if (event.social() && preferences.getBoolean(TRANSFER, false))
            KnowledgeTransferEvent.recordActivityConversation(store, row);
        return row;
    }

    private List<WorldSimulationRules.Event> recentSocial(String world, Instant after) throws Exception {
        var rows = store.recent(EVENT_KIND, world, 96);
        var result = new ArrayList<WorldSimulationRules.Event>();
        for (int index = 0; index < rows.length(); index++) {
            var row = rows.getJSONObject(index);
            if (row.getJSONArray("participantCharacterIds").length() < 2) continue;
            var event = WorldSimulationRules.Event.read(row);
            if (event.end().isAfter(after)) result.add(event);
        }
        return result;
    }

    private List<WorldSimulationRules.Block> presentedBlocks(String world, Instant earliest) throws Exception {
        var result = new ArrayList<WorldSimulationRules.Block>();
        var group = store.recent(GroupEncounterMemory.RECORD, world, 96);
        for (int index = 0; index < group.length(); index++) {
            var record = group.getJSONObject(index);
            Instant ends = Instant.parse(record.getString("endedAt"));
            if (!ends.isAfter(earliest)) continue;
            var participants = record.getJSONArray("participants");
            for (int i = 0; i < participants.length(); i++) {
                var member = GroupEncounterMemory.Participant.read(participants.getJSONObject(i));
                for (var interval : member.windows()) {
                    Instant left = interval.leftAt() == null ? ends : interval.leftAt();
                    result.add(new WorldSimulationRules.Block(List.of(member.characterId()),
                            record.getString("sceneId"), interval.joinedAt(), left));
                }
            }
        }
        var single = store.recent(EncounterMemory.RECORD, null, 96);
        for (int index = 0; index < single.length(); index++) {
            var record = single.getJSONObject(index);
            if (!world.equals(record.optString("worldSaveId")) || record.has("sharedEventId")) continue;
            var turn = store.get("turn", EncounterMemory.key(world, record.getString("memoryBranchId"),
                    record.getString("encounterId")));
            if (turn == null) continue;
            var card = turn.getJSONArray("messages").getJSONObject(0);
            Instant end = Instant.parse(card.getString("ended_at"));
            if (end.isAfter(earliest)) result.add(new WorldSimulationRules.Block(List.of(record.getString("characterId")),
                    card.getString("scene_id"), Instant.parse(card.getString("started_at")), end));
        }
        return result;
    }

    private static Map<String, Instant> interruptions(JSONObject prior, WorldSimulationRules.Plan plan, Instant now)
            throws Exception {
        var interrupted = new HashMap<String, Instant>();
        if (prior == null) return interrupted;
        var from = prior.optJSONObject("interrupted");
        if (from != null) for (var keys = from.keys(); keys.hasNext();) {
            String id = keys.next();
            interrupted.put(id, Instant.parse(from.getString(id)));
        }
        var active = prior.getJSONArray("active");
        for (int index = 0; index < active.length(); index++) {
            var event = WorldSimulationRules.Event.read(active.getJSONObject(index));
            if (event.end().isAfter(now) && plan.active().stream().noneMatch(item -> item.id().equals(event.id())))
                interrupted.put(event.id(), event.end());
        }
        return interrupted;
    }

    static JSONArray readTimeline(PhoneStore store, String world, String actor, int limit) throws Exception {
        var result = new JSONArray();
        if (limit <= 0) return result;
        var projections = store.recent(PROJECTION_KIND, projectionOwner(world, actor), Math.min(limit, LIMIT_PER_ROLE));
        for (int i = projections.length() - 1; i >= 0; i--) {
            var projection = projections.getJSONObject(i);
            var event = store.get(EVENT_KIND, projection.getString("eventId"));
            if (event == null || !world.equals(event.optString("worldId")) || !"COMPLETED".equals(event.optString("status"))
                    || !"SIMULATED_EVENT".equals(event.optString("source")) || event.optBoolean("playerParticipated")
                    || !WorldSimulationRules.strings(event.getJSONArray("participantCharacterIds")).contains(actor)) continue;
            result.put(event);
        }
        return result;
    }

    static JSONArray readActive(PhoneStore store, String world, String scene, Instant now) throws Exception {
        var result = new JSONArray();
        JSONObject state = store.get(STATE_KIND, world);
        if (state == null || now.isBefore(Instant.parse(state.getString("lastSimulatedAtUtc")))) return result;
        var rows = state.getJSONArray("active");
        for (int i = 0; i < rows.length(); i++) {
            var row = rows.getJSONObject(i);
            var event = WorldSimulationRules.Event.read(row);
            if (scene.equals(event.scene()) && event.social() && !now.isBefore(event.start()) && now.isBefore(event.end()))
                result.put(row);
        }
        return result;
    }

    private static String projectionOwner(String world, String actor) { return world + "/" + actor; }
}
