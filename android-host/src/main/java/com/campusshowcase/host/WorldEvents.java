package com.campusshowcase.host;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

final class WorldEvents {
    static final Duration TRANSITION_WINDOW = Duration.ofMinutes(30);
    private static final Duration NO_CONTACT_RECHECK = Duration.ofDays(14);
    enum Type { ACTIVITY_STARTED, ACTIVITY_FINISHED, LOCATION_CHANGED, FREE_TIME_STARTED,
        ENCOUNTER_FINISHED, APPOINTMENT_APPROACHING, APPOINTMENT_STARTED, APPOINTMENT_MISSED,
        BIRTHDAY, HOLIDAY, LONG_TIME_NO_CONTACT }

    record Event(String key, Type type, String subject, String scene, String appointmentId,
                 Instant begins, Instant expires, String sourceId) {
        boolean active(Instant now) { return !now.isBefore(begins) && now.isBefore(expires); }
    }

    static List<Event> transition(String world, String branch, LivingWorld.Presence before,
                                  LivingWorld.Presence current, ZoneId zone, Instant now) {
        if (current == null || current.reserved() || !current.endsAt().isAfter(current.startedAt())) return List.of();
        var events = new ArrayList<Event>();
        boolean changed = before == null || !before.startedAt().equals(current.startedAt())
                || !before.activity().equals(current.activity());
        if (changed) {
            if (before != null && !before.endsAt().isAfter(now)) events.add(transitionEvent(world, branch, before,
                    Type.ACTIVITY_FINISHED, before.endsAt(), zone));
        }
        if (changed || Duration.between(current.startedAt(), now).compareTo(TRANSITION_WINDOW) < 0) {
            events.add(transitionEvent(world, branch, current, Type.ACTIVITY_STARTED, current.startedAt(), zone));
            if (List.of("resting", "free_time").contains(current.activity()))
                events.add(transitionEvent(world, branch, current, Type.FREE_TIME_STARTED, current.startedAt(), zone));
        }
        if (before != null && !before.sceneId().equals(current.sceneId()))
            events.add(transitionEvent(world, branch, current, Type.LOCATION_CHANGED, current.startedAt(), zone));
        return events.stream().filter(event -> event.active(now)).collect(Collectors.toList());
    }

    private static Event transitionEvent(String world, String branch, LivingWorld.Presence row, Type type,
                                         Instant at, ZoneId zone) {
        return event(world, branch, row.characterId(), type, row.activity(), row.sceneId(), "",
                row.activity() + "/v" + row.scheduleVersion() + "/" + at, at, at.plus(TRANSITION_WINDOW), zone);
    }

    static Event appointment(WorldAppointments.Appointment value, Instant now) {
        if (value.reminderSuppressed() || value.playerArrivedAt() != null) return null;
        String source = value.revision() == 1 ? value.id() : value.id() + "/v" + value.revision();
        if (value.status() == WorldAppointments.Status.missed && value.charactersArrivedAt() != null) {
            var missed = event(value.worldId(), value.branchId(), value.character(), Type.APPOINTMENT_MISSED,
                    value.title(), value.scene(), value.id(), source, value.end(), value.end().plus(Duration.ofHours(6)),
                    value.timezone());
            return missed.active(now) ? missed : null;
        }
        if (value.status() != WorldAppointments.Status.confirmed || !now.isBefore(value.end()))
            return null;
        boolean started = !now.isBefore(value.start());
        Instant begins = started ? value.start() : value.start().minus(Duration.ofMinutes(45));
        if (now.isBefore(begins)) return null;
        return event(value.worldId(), value.branchId(), value.character(),
                started ? Type.APPOINTMENT_STARTED : Type.APPOINTMENT_APPROACHING, value.title(), value.scene(), value.id(),
                source, begins, started ? value.end() : value.start(), value.timezone());
    }

    static Event occasion(LifeSchedule.Occurrence window) {
        if (window == null || window.rule().repeat() != LifeSchedule.Repeat.YEARLY || !window.rule().available()) return null;
        Type type = window.rule().id().contains("birthday") ? Type.BIRTHDAY : Type.HOLIDAY;
        return new Event(window.key(), type, window.rule().activity(), "", "",
                window.starts().toInstant(), window.ends().toInstant(), window.rule().id());
    }

    static Event event(String world, String branch, String character, Type type, String subject, String scene,
                       String appointment, String source, Instant start, Instant end, ZoneId zone) {
        String id = String.join("/", world, character, branch, type.name(), start.atZone(zone).toLocalDate().toString(), source);
        return new Event(id, type, subject, scene, appointment, start, end, source);
    }

    record Interaction(String id, Instant time) {}

    static Interaction lastInteraction(org.json.JSONArray history, String world) {
        Interaction latest = null;
        for (int i = 0; i < history.length(); i++) {
            var row = history.optJSONObject(i);
            if (row == null || row.optBoolean("deleted") || row.optBoolean("removed")) continue;
            boolean player = "user".equals(row.optString("role"))
                    && (!row.optString("content").isBlank() || row.has("presentation"));
            if (!player && !(EncounterMemory.isEvent(row) && EncounterMemory.isInWorld(row, world))) continue;
            String id = row.optString("id"), created = row.optString("created_at");
            if (id.isEmpty() || created.isEmpty()) continue;
            Instant time = Instant.parse(created);
            if (latest == null || time.isAfter(latest.time())) latest = new Interaction(id, time);
        }
        return latest;
    }

    static Event noContact(String world, String branch, String character, Interaction latest, int hours,
                           ZoneId zone, Instant now) {
        if (latest == null) return null;
        Instant threshold = latest.time().plus(Duration.ofHours(hours));
        if (now.isBefore(threshold)) return null;
        long elapsedWindows = Duration.between(threshold, now).toHours() / NO_CONTACT_RECHECK.toHours();
        Instant start = threshold.plus(NO_CONTACT_RECHECK.multipliedBy(elapsedWindows));
        return event(world, branch, character, Type.LONG_TIME_NO_CONTACT, "距离上次互动已过数日", "", "",
                latest.id(), start, start.plus(NO_CONTACT_RECHECK), zone);
    }

    private WorldEvents() {}
}
