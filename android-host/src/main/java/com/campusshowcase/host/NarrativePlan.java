package com.campusshowcase.host;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class NarrativePlan {
    static final String ENABLED = "paidNarrativePlanningEnabled";
    private static final String TRAINING = "joint_training_challenge";

    static JSONArray request(JSONObject opportunity) throws Exception {
        var facts = PhoneClient.object("opportunityId", opportunity.getString("opportunityId"),
                "templateId", opportunity.getString("templateId"), "participants", opportunity.getJSONArray("participants"),
                "sourceFactIds", opportunity.getJSONArray("sourceFactIds"));
        return new JSONArray().put(PhoneProviders.message("system",
                "Return compact JSON copying all input keys. Add schemaVersion:1, title (Chinese, max 40), premise "
                + "(future only, max 140), proposedNodes:[{type:INVITATION,actorId:one participant},{type:WAIT_FOR_PLAYER}]."))
                .put(PhoneProviders.message("user", facts.toString()));
    }

    static JSONObject validate(JSONObject plan, JSONObject opportunity) throws JSONException {
        if (plan.length() != 8 || !(plan.opt("schemaVersion") instanceof Number version)
                || version.doubleValue() != 1 || !TRAINING.equals(opportunity.optString("templateId"))
                || !TRAINING.equals(plan.opt("templateId"))
                || !opportunity.getString("opportunityId").equals(plan.opt("opportunityId"))) return null;
        if (!(plan.opt("title") instanceof String title) || title.isBlank() || title.length() > 40
                || !(plan.opt("premise") instanceof String premise) || premise.isBlank() || premise.length() > 140)
            return null;
        var participants = opportunity.getJSONArray("participants");
        if (!sameItems(plan.optJSONArray("participants"), participants)
                || !sameItems(plan.optJSONArray("sourceFactIds"), opportunity.getJSONArray("sourceFactIds"))) return null;
        var nodes = plan.optJSONArray("proposedNodes");
        if (nodes == null || nodes.length() != 2) return null;
        JSONObject invitation = nodes.optJSONObject(0), waiting = nodes.optJSONObject(1);
        if (invitation == null || invitation.length() != 2 || !"INVITATION".equals(invitation.opt("type"))
                || !items(participants).contains(invitation.opt("actorId")) || waiting == null
                || waiting.length() != 1 || !"WAIT_FOR_PLAYER".equals(waiting.opt("type"))) return null;
        return plan.put("title", title.strip()).put("premise", premise.strip());
    }

    private static boolean sameItems(JSONArray received, JSONArray expected) {
        if (received == null || received.length() != expected.length()) return false;
        return items(received).equals(items(expected));
    }

    private static List<String> items(JSONArray values) {
        var result = new java.util.ArrayList<String>(values.length());
        for (int i = 0; i < values.length(); i++) {
            if (!(values.opt(i) instanceof String text)) return List.of();
            result.add(text);
        }
        return result;
    }

    private NarrativePlan() {}
}
