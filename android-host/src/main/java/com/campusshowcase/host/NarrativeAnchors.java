package com.campusshowcase.host;

import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

final class NarrativeAnchors {
    static final String ENABLED = "narrativeAnchorEnabled";
    static final String BEFORE_MESSAGE_ACTIONS = "before";

    record Replay(JSONObject first, JSONObject retained, boolean discarded) {}

    static JSONObject messageAnchor(JSONObject branch, String node, JSONObject message) throws Exception {
        return PhoneClient.object("characterId", branch.getString("character_id"), "memoryNodeId", node,
                "sourceTurnId", message == null ? JSONObject.NULL : node,
                "messageId", message == null ? JSONObject.NULL : message.getString("id"),
                "turnSequence", message == null ? 0 : message.getLong("turn_seq"),
                "messageOrdinal", message == null ? -1 : message.getInt("ordinal"),
                "branchRevision", branch.getLong("revision"));
    }

    static void save(PhoneStore store, JSONObject state, JSONObject transition, JSONObject initialState) throws Exception {
        String world = state.getString("worldId"), branch = state.getString("branchId");
        String owner = NarrativeDirector.branchOwner(world, branch);
        long sequence = nextSequence(store, world, branch);
        JSONObject anchor = new PhoneMemory(store).narrativeAnchor(branch, world);
        String booking = state.optString("appointmentId");
        JSONObject appointment = booking.isEmpty() ? null : store.get(WorldAppointments.KIND, booking);
        transition.put("anchorVersion", 1).put("anchor", anchor).put("logicalSequence", sequence)
                .put("sourceReceiptId", state.optString("receiptId", state.optString("discussionReceiptId")))
                .put("stateAfter", state).put("appointmentAfter", appointment).put("initialState", initialState);
        store.put(NarrativeDirector.TRANSITION_KIND, transition.getString("transitionId"), owner, transition);
    }

    static long nextSequence(PhoneStore store, String world, String branch) throws Exception {
        var owner = NarrativeDirector.branchOwner(world, branch);
        var newest = store.recent(NarrativeDirector.TRANSITION_KIND, owner, 1).optJSONObject(0);
        return newest == null ? 1 : newest.getLong("logicalSequence") + 1;
    }

    static long boundary(PhoneStore store, String world, String branch, JSONObject message, String id, boolean enabled)
            throws Exception {
        if (id.isEmpty()) return Long.MAX_VALUE;
        if (enabled && BEFORE_MESSAGE_ACTIONS.equals(id)) return 0;
        JSONObject transition = store.get(NarrativeDirector.TRANSITION_KIND, id);
        JSONObject anchor = transition == null ? null : transition.optJSONObject("anchor");
        if (!enabled || anchor == null || transition.has("invalidatedAtBranchRevision")
                || !world.equals(transition.optString("worldId")) || !branch.equals(transition.optString("branchId"))
                || !message.getString("id").equals(anchor.optString("messageId")))
            throw PhoneClient.missing();
        return transition.getLong("logicalSequence");
    }

    static JSONArray options(PhoneStore store, String world, String branch, String message) throws Exception {
        var result = new JSONArray();
        var rows = store.list(NarrativeDirector.TRANSITION_KIND, NarrativeDirector.branchOwner(world, branch));
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (row.has("invalidatedAtBranchRevision") || !message.equals(row.getJSONObject("anchor").optString("messageId")))
                continue;
            result.put(PhoneClient.object("id", row.getString("transitionId"), "action", row.getString("reason"),
                    "title", row.getJSONObject("stateAfter").getString("title")));
        }
        return result;
    }

    static Map<String, Replay> rewind(PhoneStore store, String world, JSONObject branch, JSONObject target,
                                       long boundary, boolean precise) throws Exception {
        String owner = NarrativeDirector.branchOwner(world, branch.getString("id"));
        var records = store.list(NarrativeDirector.TRANSITION_KIND, owner);
        var result = new LinkedHashMap<String, Replay>();
        for (int i = 0; i < records.length(); i++) {
            JSONObject row = records.getJSONObject(i);
            String arc = row.getString("arcId");
            Replay old = result.get(arc);
            JSONObject first = old == null ? row : old.first();
            JSONObject retained = old == null ? null : old.retained();
            boolean discarded = old != null && old.discarded();
            if (!row.has("invalidatedAtBranchRevision")) {
                JSONObject anchor = row.getJSONObject("anchor");
                long seq = anchor.getLong("turnSequence"), targetSeq = target.getLong("turn_seq");
                int ordinal = anchor.getInt("messageOrdinal"), targetOrdinal = target.getInt("ordinal");
                boolean before = seq < targetSeq || seq == targetSeq && ordinal < targetOrdinal;
                boolean at = seq == targetSeq && ordinal == targetOrdinal
                        && target.getString("id").equals(anchor.optString("messageId"));
                if (precise && (before || at && row.getLong("logicalSequence") <= boundary)) retained = row;
                else if (precise) {
                    row.put("invalidatedAtBranchRevision", branch.getLong("revision"));
                    store.put(NarrativeDirector.TRANSITION_KIND, row.getString("transitionId"), owner, row);
                    discarded = true;
                }
            }
            result.put(arc, new Replay(first, retained, discarded));
        }
        return result;
    }

    static void invalidateArc(PhoneStore store, String world, String branch, String arc, long revision) throws Exception {
        String owner = NarrativeDirector.branchOwner(world, branch);
        var rows = store.list(NarrativeDirector.TRANSITION_KIND, owner);
        for (int i = 0; i < rows.length(); i++) {
            var row = rows.getJSONObject(i);
            if (!arc.equals(row.optString("arcId")) || row.has("invalidatedAtBranchRevision")) continue;
            row.put("invalidatedAtBranchRevision", revision);
            store.put(NarrativeDirector.TRANSITION_KIND, row.getString("transitionId"), owner, row);
        }
    }

    private NarrativeAnchors() {}
}
