package com.campusshowcase.host;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.LinkedHashSet;

final class ChatFavorite {
    static LinkedHashSet<String> keys(String scope, String thread, ChatTimeline.Row row) {
        var ids = new LinkedHashSet<String>();
        if (!row.requestId().isEmpty()) ids.add(row.requestId() + "/" + row.ordinal());
        if (!row.turnId().isEmpty()) ids.add(row.turnId() + "/" + row.ordinal());
        ids.add(row.key());
        if (!row.messageId().isEmpty()) ids.add(row.messageId());
        var keys = new LinkedHashSet<String>();
        for (String id : ids) keys.add(new JSONArray().put(scope).put(thread).put(id).toString());
        return keys;
    }

    static JSONObject pack(ChatTimeline.Row row) throws JSONException {
        JSONObject json = new JSONObject().put("key", row.key()).put("kind", row.kind().name())
                .put("text", row.text()).put("time", row.time()).put("messageId", row.messageId())
                .put("turnId", row.turnId()).put("requestId", row.requestId()).put("ordinal", row.ordinal())
                .put("mediaKind", row.mediaKind()).put("name", row.name()).put("durationMs", row.durationMs())
                .put("localKey", row.localKey()).put("localPath", row.localPath());
        ChatTimeline.Quote quote = row.quote();
        if (quote != null) json.put("quote", new JSONObject().put("author", quote.author()).put("text", quote.text())
                .put("messageId", quote.messageId()).put("turnId", quote.turnId())
                .put("requestId", quote.requestId()).put("ordinal", quote.ordinal()));
        if (row.forward() != null) json.put(ChatForward.KEY, row.forward().json());
        return json;
    }

    static ChatTimeline.Row unpack(JSONObject json) throws JSONException {
        return new ChatTimeline.Row(json.getString("key"), ChatTimeline.Kind.valueOf(json.getString("kind")),
                json.getString("text"), json.optString("time"), json.optString("messageId"),
                json.optString("turnId"), json.optString("requestId"), json.optInt("ordinal", -1),
                json.optString("mediaKind", "text"), json.optLong("durationMs"), json.optString("name"),
                json.optString("localKey"), json.optString("localPath"), ChatTimeline.Quote.read(json.optJSONObject("quote")),
                "", "", ChatForward.read(json));
    }

    private ChatFavorite() {}
}
