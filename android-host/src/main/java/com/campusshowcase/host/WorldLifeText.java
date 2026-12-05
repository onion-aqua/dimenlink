package com.campusshowcase.host;

import org.json.JSONArray;
import org.json.JSONObject;

final class WorldLifeText {
    static int activity(JSONObject event) {
        if (!"PUBLIC".equals(event.optString("playerVisibility"))) return 0;
        return switch (event.optString("activityType")) {
            case "joint_training" -> R.string.world_sim_joint_training;
            case "training" -> R.string.world_sim_training;
            case "study" -> R.string.world_sim_study;
            case "meal" -> R.string.world_sim_meal;
            case "shared_meal" -> R.string.world_sim_shared_meal;
            default -> 0;
        };
    }

    static int firstVisibleActivity(JSONArray events) {
        for (int i = 0; i < events.length(); i++) {
            var event = events.optJSONObject(i);
            if (event == null) continue;
            int label = activity(event);
            if (label != 0) return label;
        }
        return 0;
    }

    static int visibleActivityFor(JSONArray events, String character) {
        for (int index = 0; index < events.length(); index++) {
            JSONObject event = events.optJSONObject(index);
            if (event == null || activity(event) == 0) continue;
            if (CanonKnowledgeRetriever.strings(event.optJSONArray("participantCharacterIds")).contains(character))
                return activity(event);
        }
        return 0;
    }

    private WorldLifeText() {}
}
