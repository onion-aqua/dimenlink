package com.campusshowcase.host;

import java.time.Instant;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONObject;

final class NpcRelationshipGraph {
    static final String ENABLED = "npcRelationshipGraphEnabled";
    static final String V2_ENABLED = "npcRelationshipGraphV2Enabled";
    static final String RECORD = "npc_relationship_change";
    static final String NARRATIVE_EVENTS_ENABLED = "relationshipEventV2Enabled";
    private static final int RULE_VERSION = 3;
    private static final int DAILY_DIMENSION_LIMIT = 4;
    private static final Duration COOLDOWN = Duration.ofMinutes(30);
    private static final Delta GREETING = new Delta(1, 0, 0, 0, 0, 0);
    private static final Map<String, Delta> ACTIVITY_RULES = Map.of(
            "joint_training", new Delta(1, 0, 0, 1, 1, 0),
            "conversation", new Delta(1, 0, 1, 0, 0, 0),
            "shared_meal", new Delta(1, 0, 1, 0, 0, 0),
            "help_peer", GREETING);

    record Witness(String source, String target, JSONObject sourceReceipt, JSONObject targetReceipt) {}

    record Delta(int familiarity, int trust, int affinity, int respect, int cooperation, int tension) {
        static final Delta ZERO = new Delta(0, 0, 0, 0, 0, 0);

        Delta plus(Delta other) {
            return new Delta(familiarity + other.familiarity, trust + other.trust, affinity + other.affinity,
                    respect + other.respect, cooperation + other.cooperation, tension + other.tension);
        }

        Delta minus(Delta other) {
            return new Delta(familiarity - other.familiarity, trust - other.trust, affinity - other.affinity,
                    respect - other.respect, cooperation - other.cooperation, tension - other.tension);
        }

        Delta magnitude() {
            return new Delta(Math.abs(familiarity), Math.abs(trust), Math.abs(affinity), Math.abs(respect),
                    Math.abs(cooperation), Math.abs(tension));
        }

        Delta withinDailyLimit(Delta today) {
            return new Delta(limited(familiarity, today.familiarity), limited(trust, today.trust),
                    limited(affinity, today.affinity), limited(respect, today.respect),
                    limited(cooperation, today.cooperation), limited(tension, today.tension));
        }

        Delta asState() {
            return new Delta(clamp(familiarity), clamp(trust), clamp(affinity), clamp(respect), clamp(cooperation), clamp(tension));
        }

        private static int clamp(int value) { return Math.max(0, Math.min(100, value)); }

        private static int limited(int proposed, int consumed) {
            int remaining = Math.max(0, DAILY_DIMENSION_LIMIT - Math.abs(consumed));
            return Math.min(remaining, Math.abs(proposed)) * Integer.signum(proposed);
        }

        JSONObject json() throws Exception {
            return PhoneClient.object("familiarity", familiarity, "trust", trust, "affinity", affinity,
                    "respect", respect, "cooperation", cooperation, "tension", tension);
        }

        static Delta read(JSONObject row) {
            JSONObject delta = row.optJSONObject("delta");
            if (delta == null) return new Delta(row.optInt("familiarityChange"), 0, 0, 0, 0, 0);
            return new Delta(delta.optInt("familiarity"), delta.optInt("trust"), delta.optInt("affinity"),
                    delta.optInt("respect"), delta.optInt("cooperation"), delta.optInt("tension"));
        }
    }

    record State(String target, int version, Delta points, Instant lastInteraction, String lastEvent) {
        static State initial(String target) { return new State(target, 0, Delta.ZERO, null, ""); }

        int familiarity() { return points.familiarity(); }

        State after(String eventId, Instant at, int familiarityChange) {
            return after(eventId, at, new Delta(familiarityChange, 0, 0, 0, 0, 0));
        }

        State after(String eventId, Instant at, Delta change) {
            boolean recent = lastInteraction == null || !at.isBefore(lastInteraction);
            return new State(target, version + 1, points.plus(change).asState(), recent ? at : lastInteraction,
                    recent ? eventId : lastEvent);
        }

        JSONObject json() throws Exception {
            return points.json().put("targetCharacterId", target).put("relationshipVersion", version)
                    .put("initialScoreSource", "game_default")
                    .put("lastInteractionAt", lastInteraction == null ? JSONObject.NULL : lastInteraction.toString())
                    .put("lastEventId", lastEvent.isEmpty() ? JSONObject.NULL : lastEvent);
        }
    }

    private static String owner(String world, String source) { return world + "/" + source; }

    static boolean enabled(android.content.SharedPreferences preferences) {
        return preferences.getBoolean(V2_ENABLED, preferences.getBoolean(ENABLED, true));
    }

    static List<Witness> witnesses(JSONObject event, List<GroupEncounterMemory.Participant> participants)
            throws Exception {
        var witnesses = new ArrayList<Witness>();
        JSONArray rows = event.getJSONArray("rows");
        for (int i = 0; i < participants.size(); i++) {
            String left = participants.get(i).characterId();
            for (int j = i + 1; j < participants.size(); j++) {
                String right = participants.get(j).characterId();
                JSONObject leftReceipt = receiptVisibleTo(rows, left, right);
                JSONObject rightReceipt = receiptVisibleTo(rows, right, left);
                if (leftReceipt == null || rightReceipt == null) continue;
                witnesses.add(new Witness(left, right, leftReceipt, rightReceipt));
                witnesses.add(new Witness(right, left, rightReceipt, leftReceipt));
            }
        }
        return witnesses;
    }

    private static JSONObject receiptVisibleTo(JSONArray rows, String speaker, String listener) throws Exception {
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (!speaker.equals(row.optString("speakerId"))) continue;
            JSONArray audience = row.getJSONArray("audienceCharacterIds");
            for (int j = 0; j < audience.length(); j++) {
                if (!listener.equals(audience.optString(j))) continue;
                return PhoneClient.object("turnId", row.getString("turnId"), "nodeId", row.getString("nodeId"),
                        "speakerId", speaker, "type", row.getString("type"));
            }
        }
        return null;
    }

    static void commit(PhoneStore store, String world, JSONObject event,
                       List<GroupEncounterMemory.Participant> participants, Map<String, JSONArray> histories,
                       List<WorldAppointments.Appointment> completedAppointments, List<JSONObject> resolvedArcs)
            throws Exception {
        String eventId = event.getString("id");
        Instant at = Instant.parse(event.getString("endedAt"));
        for (Witness witness : witnesses(event, participants)) {
            String branch = "";
            for (var participant : participants) {
                if (participant.characterId().equals(witness.source())) branch = participant.branchId();
            }
            var evidence = PhoneClient.object("sourceReceipt", witness.sourceReceipt(), "targetReceipt", witness.targetReceipt());
            var appointment = completedAppointments.stream().filter(item -> item.participants().contains(witness.source())
                    && item.participants().contains(witness.target())).findFirst().orElse(null);
            String rule = "mutual_group_encounter";
            Delta change = GREETING;
            if (appointment != null) {
                rule = "fulfilled_group_appointment";
                change = new Delta(1, 2, 0, 0, 0, 0);
                evidence.put("appointmentId", appointment.id());
            }
            JSONObject resolution = narrativeResolution(resolvedArcs, witness.source(), witness.target());
            if (resolution != null) {
                rule = resolution.getString("templateId");
                Delta arcChange = "joint_training_challenge".equals(rule)
                        ? new Delta(0, 0, 0, 1, 2, 0) : new Delta(0, 0, 1, 0, 0, 0);
                change = change.plus(arcChange);
                evidence.put("arcId", resolution.getString("arcId")).put("narrativeEventId", resolution.getString("eventId"))
                        .put("sourceFacts", resolution.getJSONArray("sourceFactIds"));
            }
            write(store, world, eventId, at, witness.source(), witness.target(), branch, rule, change,
                    histories.get(witness.source()), evidence);
        }
    }

    private static JSONObject narrativeResolution(List<JSONObject> resolved, String source, String target) {
        for (JSONObject arc : resolved) {
            String template = arc.optString("templateId");
            if (!"joint_training_challenge".equals(template) && !"companion_help_thanks".equals(template)) continue;
            var participants = CanonKnowledgeRetriever.strings(arc.optJSONArray("participants"));
            if (participants.contains(source) && participants.contains(target)) return arc;
        }
        return null;
    }

    static void commitSimulated(PhoneStore store, JSONObject completedActivity) throws Exception {
        String rule = completedActivity.optString("activityType");
        Delta change = ACTIVITY_RULES.get(rule);
        JSONArray actors = completedActivity.optJSONArray("participantCharacterIds");
        if (change == null || actors == null || actors.length() != 2
                || !"COMPLETED".equals(completedActivity.optString("status"))
                || !"SIMULATED_EVENT".equals(completedActivity.optString("source"))
                || !Boolean.FALSE.equals(completedActivity.opt("playerParticipated"))) return;
        String eventId = completedActivity.getString("eventId"), world = completedActivity.getString("worldId");
        Instant at = Instant.parse(completedActivity.getString("endAtUtc"));
        String helper = completedActivity.optString("helperCharacterId");
        var evidence = PhoneClient.object("activityType", rule, "scheduleSourceId", completedActivity.optString("scheduleSourceId"),
                "sceneId", completedActivity.optString("sceneId"), "helperCharacterId", helper);
        for (int i = 0; i < 2; i++) {
            String source = actors.getString(i), target = actors.getString(1 - i);
            if (source.equals(target)) continue;
            Delta directed = "help_peer".equals(rule) && target.equals(helper) ? new Delta(1, 2, 0, 0, 0, 0) : change;
            write(store, world, eventId, at, source, target, "", rule, directed, new JSONArray(), evidence);
        }
    }

    private static void write(PhoneStore store, String world, String eventId, Instant at, String source, String target,
                              String branch, String rule, Delta proposed, JSONArray history, JSONObject evidence) throws Exception {
        String id = (branch.isEmpty() ? world + "/" : "") + eventId + "/" + source + "/" + target;
        if (store.get(RECORD, id) != null) return;
        String owner = owner(world, source);
        JSONArray records = store.list(RECORD, owner);
        List<JSONObject> visible = visibleChanges(records, history, source, world);
        State before = fold(visible).getOrDefault(target, State.initial(target));
        Delta bounded = boundedChange(visible, target, rule, at, proposed);
        State after = before.after(eventId, at, bounded);
        Delta actual = after.points().minus(before.points());
        if (actual.equals(Delta.ZERO)) return;
        var row = PhoneClient.object("worldSaveId", world, "sourceCharacterId", source, "targetCharacterId", target,
                "eventId", eventId, "branchId", branch, "occurredAt", at.toString(), "rule", rule,
                "ruleVersion", RULE_VERSION, "familiarityChange", actual.familiarity(), "delta", actual.json(),
                "before", before.json(), "after", after.json(), "evidence", evidence);
        if (branch.isEmpty()) row.put("visibility", "world");
        else row.put("groupEventId", eventId);
        store.put(RECORD, id, owner, row);
    }

    static Delta boundedChange(List<JSONObject> visible, String target, String rule, Instant at, Delta proposed) {
        Delta today = Delta.ZERO;
        for (JSONObject record : visible) {
            if (!target.equals(record.optString("targetCharacterId"))) continue;
            Instant previous = Instant.parse(record.optString("occurredAt"));
            if (rule.equals(record.optString("rule")) && Duration.between(previous, at).abs().compareTo(COOLDOWN) < 0)
                return Delta.ZERO;
            if (previous.atOffset(ZoneOffset.UTC).toLocalDate().equals(at.atOffset(ZoneOffset.UTC).toLocalDate()))
                today = today.plus(Delta.read(record).magnitude());
        }
        return proposed.withinDailyLimit(today);
    }

    static JSONArray snapshot(PhoneStore store, JSONArray history, String source, String world) throws Exception {
        var result = new JSONArray();
        for (State state : states(store.list(RECORD, owner(world, source)), history, source, world).values())
            result.put(state.json());
        return result;
    }

    static JSONObject semantic(JSONObject state) throws org.json.JSONException {
        return PhoneClient.object("targetCharacterId", state.getString("targetCharacterId"),
                "familiarity", label(state.optInt("familiarity"), "new_contacts", "acquaintances", "well_acquainted"),
                "trust", label(state.optInt("trust"), "tentative_trust", "established_trust", "strong_trust"),
                "affinity", label(state.optInt("affinity"), "some_warmth", "friendly", "close"),
                "respect", label(state.optInt("respect"), "emerging_respect", "established_respect", "high_respect"),
                "cooperation", label(state.optInt("cooperation"), "learning_to_work_together", "works_well_together", "strong_coordination"),
                "tension", label(state.optInt("tension"), "some_tension", "strained", "high_tension"));
    }

    private static String label(int points, String emerging, String established, String strong) {
        if (points == 0) return "none_recorded";
        if (points < 25) return emerging;
        return points < 60 ? established : strong;
    }

    static Map<String, State> states(JSONArray changes, JSONArray history, String source, String world)
            throws Exception {
        return fold(visibleChanges(changes, history, source, world));
    }

    private static List<JSONObject> visibleChanges(JSONArray changes, JSONArray history, String source, String world)
            throws Exception {
        var visible = new HashSet<String>();
        for (int i = 0; i < history.length(); i++) {
            JSONObject row = history.getJSONObject(i);
            String event = row.optString("group_event_id");
            if (!event.isEmpty() && EncounterMemory.isVisibleEncounter(row, source, world)) visible.add(event);
        }
        var result = new ArrayList<JSONObject>();
        for (int i = 0; i < changes.length(); i++) {
            var row = changes.getJSONObject(i);
            if (!source.equals(row.getString("sourceCharacterId")) || !world.equals(row.getString("worldSaveId"))) continue;
            if ("world".equals(row.optString("visibility")) || visible.contains(row.optString("groupEventId"))) result.add(row);
        }
        result.sort(Comparator.comparing(row -> Instant.parse(row.optString("occurredAt"))));
        return result;
    }

    private static Map<String, State> fold(List<JSONObject> changes) throws Exception {
        var result = new TreeMap<String, State>();
        for (var row : changes) {
            String id = row.optString("eventId", row.optString("groupEventId"));
            String target = row.getString("targetCharacterId");
            State before = result.getOrDefault(target, State.initial(target));
            result.put(target, before.after(id, Instant.parse(row.getString("occurredAt")), Delta.read(row)));
        }
        return result;
    }
}
