package com.campusshowcase.host;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.json.JSONArray;
import org.json.JSONObject;

final class ChatTimeline {
    enum Kind { DATE, USER, REPLY, NARRATION, ERROR, WORLD_ENCOUNTER, APPOINTMENT }

    record Encounter(String id, String title, String scene, String status) {}

    record Quote(String author, String text, String messageId, String turnId, String requestId, int ordinal) {
        static Quote read(JSONObject value) {
            if (value == null || value.optString("text").isEmpty()) return null;
            return new Quote(value.optString("author"), value.optString("text"), value.optString("messageId"),
                    value.optString("turnId"), value.optString("requestId"), value.optInt("ordinal", -1));
        }
    }

    record Row(String key, Kind kind, String text, String time, String messageId, String turnId,
               String requestId, int ordinal, String mediaKind, long durationMs, String name,
               String localKey, String localPath, Quote quote, String translation, String translationLanguage,
               ChatForward forward, Encounter encounter) {
        Row(String key, Kind kind, String text, String time, String messageId, String turnId,
            String requestId, int ordinal, String mediaKind, long durationMs, String name,
            String localKey, String localPath, Quote quote, String translation, String translationLanguage,
            ChatForward forward) {
            this(key, kind, text, time, messageId, turnId, requestId, ordinal, mediaKind, durationMs,
                    name, localKey, localPath, quote, translation, translationLanguage, forward, null);
        }

        Row(String key, Kind kind, String text, String time, String messageId, String turnId,
            String requestId, int ordinal, String mediaKind, long durationMs, String name,
            String localKey, String localPath, Quote quote) {
            this(key, kind, text, time, messageId, turnId, requestId, ordinal, mediaKind, durationMs,
                    name, localKey, localPath, quote, "", "", null);
        }

        Row(String key, Kind kind, String text, String time) {
            this(key, kind, text, time, "", "", "", -1, "text", 0, "", "", "", null);
        }

        String translationFor(String language) {
            return kind == Kind.REPLY && !"none".equals(language) && language.equals(translationLanguage)
                    ? ReplyLanguages.languageText(translation, language) : "";
        }

        boolean imageOnly() {
            return kind == Kind.REPLY && "image".equals(mediaKind) && ChatSelfie.PHOTO_TEXT.equals(text);
        }

        Row translationOnly(String language) {
            String visible = translationFor(language);
            if (visible.isEmpty()) return this;
            return new Row(key, kind, visible, time, messageId, turnId, requestId, ordinal, mediaKind,
                    durationMs, name, localKey, localPath, quote, visible, translationLanguage, forward);
        }

        Row {
            if ("voice".equals(mediaKind)) {
                text = durationMs > 0 ? "[语音] " + (1 + (durationMs - 1) / 1000) + "秒" : "[语音]";
                name = "";
            }
        }

        // A receipt enriches the action target while the existing bubble retains its visual identity.
        @Override public boolean equals(Object value) {
            if (!(value instanceof Row other)) return false;
            return key.equals(other.key) && kind == other.kind && text.equals(other.text) && time.equals(other.time)
                    && mediaKind.equals(other.mediaKind) && durationMs == other.durationMs && name.equals(other.name)
                    && localKey.equals(other.localKey) && localPath.equals(other.localPath) && Objects.equals(quote, other.quote)
                    && translation.equals(other.translation) && translationLanguage.equals(other.translationLanguage)
                    && Objects.equals(forward, other.forward) && Objects.equals(encounter, other.encounter);
        }

        @Override public int hashCode() {
            return Objects.hash(key, kind, text, time, mediaKind, durationMs, name, localKey, localPath, quote,
                    translation, translationLanguage, forward, encounter);
        }
    }

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
    private final HashMap<String, String> requests = new HashMap<>();
    private final HashMap<String, String> turnKeys = new HashMap<>();

    void accepted(String turn, String request) {
        if (turn != null && !turn.isEmpty() && request != null && !request.isEmpty()) requests.put(turn, request);
    }

    List<Row> rows(JSONObject snapshot) {
        return rows(snapshot, Locale.SIMPLIFIED_CHINESE, "今天");
    }

    List<Row> rows(JSONObject snapshot, Locale locale, String today) {
        return rows(snapshot, locale, today, null, false);
    }

    List<Row> rows(JSONObject snapshot, Locale locale, String today, String language, boolean translationOnly) {
        return rows(snapshot, locale, today, language, translationOnly, false);
    }

    List<Row> rows(JSONObject snapshot, Locale locale, String today, String language, boolean translationOnly,
                   boolean showNarration) {
        boolean only = translationOnly && !"none".equals(language);
        DateTimeFormatter day = DateTimeFormatter.ofPattern("en".equals(locale.getLanguage()) ? "MMM d" : "M月d日", locale);
        JSONArray outbox = snapshot.optJSONArray("outbox");
        for (int i = 0; outbox != null && i < outbox.length(); i++) {
            JSONObject item = outbox.optJSONObject(i);
            if (item != null) accepted(item.optString("turnId"), item.optString("requestId"));
        }
        var rows = new ArrayList<Row>();
        var historyKeys = new HashSet<String>();
        LocalDate previous = null;
        for (JSONObject item : ordered(snapshot.optJSONArray("history"))) {
            LocalDateTime sent = localTime(item.optString("created_at"));
            if (EncounterMemory.isEvent(item)) {
                String id = item.optString("encounter_id"), summary = item.optString("summary");
                if (id.isEmpty() || summary.isEmpty() || item.optBoolean("deleted")) continue;
                String key = "world-encounter/" + item.optString("id", id);
                if (!historyKeys.add(key)) continue;
                if (sent != null && !sent.toLocalDate().equals(previous)) {
                    previous = sent.toLocalDate();
                    rows.add(new Row("date/" + key, Kind.DATE,
                            previous.equals(LocalDate.now()) ? today : previous.format(day), ""));
                }
                LocalDateTime started = localTime(item.optString("started_at"));
                var encounter = new Encounter(id, item.optString("title"), item.optString("scene_name"), item.optString("memory_status"));
                rows.add(new Row(key, Kind.WORLD_ENCOUNTER, summary, started == null ? "" : started.format(CLOCK),
                        item.optString("id"), "", "", -1, EncounterMemory.MESSAGE_TYPE, 0, "", "", "", null,
                        "", "", null, encounter));
                appendAppointments(rows, item.optJSONArray("appointmentCards"));
                continue;
            }
            String turn = item.optString("turn_id", item.optString("turnId"));
            String request = item.optString("requestId", item.optString("client_request_id"));
            accepted(turn, request);
            request = requests.getOrDefault(turn, request);
            int ordinal = item.optInt("ordinal");
            Kind kind = "user".equals(item.optString("role")) ? Kind.USER : Kind.REPLY;
            Row row = message(item.optString("id"), turn, request, ordinal, kind, item.optString("content"),
                    sent == null ? "" : sent.format(CLOCK), item.optJSONObject("presentation"));
            historyKeys.add(row.key());
            if (only) row = row.translationOnly(language);
            if (item.optBoolean("deleted")) continue;
            String aside = "";
            if (showNarration && kind == Kind.REPLY) {
                JSONObject face = item.optJSONObject("presentation");
                aside = (ReplyLanguages.text(face, "narration") + "\n" + ReplyLanguages.text(face, "inner_thought")).strip();
            }
            JSONArray appointments = item.optJSONArray("appointmentCards");
            if (row.text().isEmpty() && aside.isEmpty() && (appointments == null || appointments.length() == 0))
                continue;
            if (sent != null && !sent.toLocalDate().equals(previous)) {
                previous = sent.toLocalDate();
                rows.add(new Row("date/" + row.key(), Kind.DATE,
                        previous.equals(LocalDate.now()) ? today : previous.format(day), ""));
            }
            if (!aside.isEmpty()) rows.add(new Row(row.key() + "/narration", Kind.NARRATION, aside, ""));
            if (!row.text().isEmpty()) rows.add(row);
            appendAppointments(rows, appointments);
        }
        for (int i = 0; outbox != null && i < outbox.length(); i++) {
            JSONObject item = outbox.optJSONObject(i);
            if (item == null) continue;
            String request = item.optString("requestId"), turn = item.optString("turnId");
            Row user = message("", turn, request, 0, Kind.USER, item.optString("text"),
                    "", item.optJSONObject("presentation"));
            if (!historyKeys.contains(user.key())) rows.add(user);
            if (!only && !item.optString("partial").isEmpty()) {
                Row partial = message("", turn, request, 1, Kind.REPLY, item.optString("partial"), "", null);
                if (!historyKeys.contains(partial.key())) rows.add(partial);
            }
            String error = item.optString("error");
            if (!error.isEmpty()) rows.add(new Row(request + "/error", Kind.ERROR, error, ""));
        }
        return rows;
    }

    private static void appendAppointments(List<Row> rows, JSONArray cards) {
        for (int i = 0; cards != null && i < cards.length(); i++) {
            var card = cards.optJSONObject(i);
            if (card == null || card.optString("appointmentId").isEmpty()) continue;
            String id = card.optString("appointmentId");
            var start = Instant.parse(card.optString("startAtUtc")).atZone(ZoneId.of(card.optString("worldTimezone")));
            String date = start.toLocalDate() + " " + start.format(CLOCK) + " · " + start.getZone().getId();
            String endAt = card.optString("endAtUtc");
            if (!endAt.isEmpty()) {
                var end = Instant.parse(endAt).atZone(start.getZone());
                String endDate = end.toLocalDate().equals(start.toLocalDate()) ? "" : end.toLocalDate() + " ";
                date = start.toLocalDate() + " " + start.format(CLOCK) + "–" + endDate + end.format(CLOCK)
                        + " · " + start.getZone().getId();
            }
            var details = new Encounter(id, card.optString("title"), card.optString("sceneName"),
                    card.optString("displayStatus", card.optString("status")));
            rows.add(new Row("appointment/" + id, Kind.APPOINTMENT, details.title(), date, id, "", "", -1,
                    "appointment", 0, "", "", "", null, "", "", null, details));
        }
    }

    private Row message(String id, String turn, String request, int ordinal, Kind kind,
                        String content, String time, JSONObject presentation) {
        String turnKey = turn + "/" + ordinal;
        String key = !request.isEmpty() ? request + "/" + ordinal
                : !turn.isEmpty() ? turnKey : "message/" + id;
        if (!turn.isEmpty()) {
            String existing = turnKeys.putIfAbsent(turnKey, key);
            if (existing != null) key = existing;
        }
        String media = presentation == null ? "text" : presentation.optString("kind", "text");
        String name = presentation == null ? "" :
                presentation.optString("stickerId", presentation.optString("name"));
        String visible = presentation == null ? content : presentation.optString("displayText",
                switch (media) {
                    case "image" -> "[图片]";
                    case "file" -> name.isEmpty() ? "[文件]" : name;
                    case "voice" -> "[语音]";
                    case "continue" -> "继续对话";
                    default -> content;
                });
        return new Row(key, kind, visible, time, id, turn, request, ordinal, media,
                presentation == null ? 0 : presentation.optLong("durationMs"), name,
                presentation == null ? "" : presentation.optString("localKey"),
                presentation == null ? "" : presentation.optString("localPath"),
                presentation == null ? null : Quote.read(presentation.optJSONObject("quote")),
                presentation == null ? "" : presentation.optString("translation_text"),
                presentation == null ? "" : presentation.optString("translation_language"),
                ChatForward.read(presentation));
    }

    static List<JSONObject> ordered(JSONArray messages) {
        var sorted = new ArrayList<JSONObject>();
        for (int index = 0; messages != null && index < messages.length(); index++) {
            JSONObject item = messages.optJSONObject(index);
            if (item != null) sorted.add(item);
        }
        sorted.sort(Comparator.comparingLong((JSONObject item) -> item.optLong("turn_seq"))
                .thenComparingInt(item -> item.optInt("ordinal")));
        return sorted;
    }

    private static LocalDateTime localTime(String timestamp) {
        try { return Instant.parse(timestamp).atZone(ZoneId.systemDefault()).toLocalDateTime(); }
        catch (DateTimeParseException ignored) {
            try { return LocalDateTime.parse(timestamp); }
            catch (DateTimeParseException invalid) { return null; }
        }
    }
}
