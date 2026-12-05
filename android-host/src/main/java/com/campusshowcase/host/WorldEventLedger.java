package com.campusshowcase.host;

import java.time.Instant;
import java.time.ZoneId;
import org.json.JSONObject;

final class WorldEventLedger {
    static JSONObject record(String key, String owner, String branch, String world, String origin, String subject,
                             Instant observed) throws Exception {
        return PhoneClient.object("key", key, "id", PhoneClient.uuid(), "character", owner, "branch", branch,
                "world", world, "rule", origin, "activity", subject, "created_at", observed.toString(),
                "observed_at", observed.toString());
    }

    static void describe(JSONObject row, WorldEvents.Event event, ZoneId timezone) throws Exception {
        row.put("occurred_at", event.begins().toString()).put("expires_at", event.expires().toString())
                .put("world_timezone", timezone.getId()).put("source_id", event.sourceId());
        row.put("trigger", PhoneClient.object("type", event.type().name(), "subject", event.subject(),
                "scene", event.scene(), "appointment", event.appointmentId(), "begins", event.begins().toString(),
                "expires", event.expires().toString()));
    }

    static WorldEvents.Event event(JSONObject row) throws Exception {
        JSONObject metadata = row.getJSONObject("trigger");
        return new WorldEvents.Event(row.getString("key"), WorldEvents.Type.valueOf(metadata.getString("type")),
                metadata.getString("subject"), metadata.getString("scene"), metadata.getString("appointment"),
                Instant.parse(metadata.getString("begins")), Instant.parse(metadata.getString("expires")),
                row.optString("source_id"));
    }

    static boolean pending(JSONObject row) {
        return switch (row.optString("status")) {
            case "PENDING", "GENERATING" -> true;
            default -> false;
        };
    }

    static boolean committed(JSONObject row) {
        return switch (row.optString("status")) {
            case "SENT", "COMMITTED", "DELIVERED" -> true;
            default -> false;
        };
    }

    private WorldEventLedger() {}
}
