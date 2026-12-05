package com.campusshowcase.host;

import java.time.Instant;
import org.json.JSONArray;
import org.json.JSONObject;

final class KnowledgeTransferEvent {
    static final String ENABLED = "knowledgeTransferEnabled";
    static final String RECORD = "world_knowledge_transfer";
    private static final String PUBLIC_TRAINING = "own_public_training";

    static void recordActivityConversation(PhoneStore store, JSONObject conversation) throws Exception {
        JSONArray actors = conversation.optJSONArray("participantCharacterIds");
        if (!completedNpcActivity(conversation) || actors == null || actors.length() != 2
                || !"conversation".equals(conversation.optString("activityType"))) return;
        String world = conversation.getString("worldId");
        for (int i = 0; i < 2; i++) {
            String speaker = actors.getString(i), receiver = actors.getString(1 - i);
            if (speaker.equals(receiver)) continue;
            JSONArray heard = store.list(RECORD, owner(world, receiver));
            JSONArray life = WorldSimulationEngine.readTimeline(store, world, speaker, 8);
            JSONObject fact = selectPublicFact(conversation, life, heard, speaker, receiver);
            if (fact == null) continue;
            String eventId = conversation.getString("eventId");
            String id = world + "/" + eventId + "/" + speaker + "/" + receiver;
            if (store.get(RECORD, id) != null) continue;
            store.put(RECORD, id, owner(world, receiver), PhoneClient.object("id", id, "worldId", world,
                    "sourceEventId", fact.getString("eventId"), "conversationEventId", eventId,
                    "sourceCharacterId", speaker, "receiverCharacterId", receiver,
                    "transferredAtUtc", conversation.getString("endAtUtc"), "scope", PUBLIC_TRAINING,
                    "privacy", "public", "knowledgeSource", "heard_from_npc",
                    "content", PhoneClient.object("activity", "joint_training", "subjectCharacterId", speaker,
                            "sceneId", fact.getString("sceneId"), "endAtUtc", fact.getString("endAtUtc"),
                            "playerParticipated", false),
                    "evidence", PhoneClient.object("kind", "completed_simulated_conversation", "ruleVersion",
                            conversation.optInt("ruleVersion", 1), "scheduleSourceId", conversation.optString("scheduleSourceId"))));
        }
    }

    static JSONObject selectPublicFact(JSONObject conversation, JSONArray life, JSONArray heard, String speaker,
                                       String receiver) throws Exception {
        if (!completedNpcActivity(conversation) || !"conversation".equals(conversation.optString("activityType"))
                || !includes(conversation.optJSONArray("participantCharacterIds"), speaker)
                || !includes(conversation.optJSONArray("participantCharacterIds"), receiver)) return null;
        var alreadyHeard = new java.util.HashSet<String>();
        for (int i = 0; i < heard.length(); i++) alreadyHeard.add(heard.getJSONObject(i).optString("sourceEventId"));
        Instant conversationStart = Instant.parse(conversation.getString("startAtUtc"));
        String world = conversation.getString("worldId");
        JSONObject latest = null;
        Instant latestAt = null;
        for (int i = 0; i < life.length(); i++) {
            JSONObject fact = life.getJSONObject(i);
            JSONArray witnesses = fact.optJSONArray("participantCharacterIds");
            if (!completedNpcActivity(fact) || !world.equals(fact.optString("worldId"))
                    || !"joint_training".equals(fact.optString("activityType"))
                    || !"school_ground".equals(fact.optString("sceneId"))
                    || !includes(witnesses, speaker) || includes(witnesses, receiver)
                    || alreadyHeard.contains(fact.optString("eventId"))) continue;
            Instant ended = Instant.parse(fact.getString("endAtUtc"));
            if (ended.isAfter(conversationStart) || latestAt != null && !ended.isAfter(latestAt)) continue;
            latest = fact;
            latestAt = ended;
        }
        return latest;
    }

    static JSONArray read(PhoneStore store, String world, String character) throws Exception {
        var records = store.recent(RECORD, owner(world, character), 4);
        var result = new JSONArray();
        for (int i = records.length() - 1; i >= 0; i--) {
            JSONObject row = records.getJSONObject(i);
            if (!world.equals(row.optString("worldId")) || !character.equals(row.optString("receiverCharacterId"))) continue;
            var speaker = ModelContacts.find(row.getString("sourceCharacterId"));
            result.put(PhoneClient.object("sourceEventId", row.getString("sourceEventId"),
                    "sourceCharacterName", speaker == null ? JSONObject.NULL : speaker.name,
                    "sourceCharacterId", row.getString("sourceCharacterId"), "knowledgeSource", "heard_from_npc",
                    "transferredAtUtc", row.getString("transferredAtUtc"), "content", row.getJSONObject("content")));
        }
        return result;
    }

    private static String owner(String world, String character) { return world + "/" + character; }

    private static boolean completedNpcActivity(JSONObject event) {
        return "COMPLETED".equals(event.optString("status")) && "SIMULATED_EVENT".equals(event.optString("source"))
                && Boolean.FALSE.equals(event.opt("playerParticipated"));
    }

    private static boolean includes(JSONArray actors, String character) {
        for (int i = 0; actors != null && i < actors.length(); i++)
            if (character.equals(actors.optString(i))) return true;
        return false;
    }
}
