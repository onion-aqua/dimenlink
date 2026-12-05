package com.campusshowcase.host;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class StreamingEncounterParser {
    static final String INSTRUCTIONS = """
            Stream one independent dialogue per Beat. Use these exact markers on their own lines:
            @BEAT 1
            SAY: <one spoken line>
            TTS: <localized reading or @SAME when languages match>
            TRANSLATION: <translation if requested>
            EMOTION: neutral
            INTENSITY: low
            CUES: {"gazeIntent":"player","cameraIntent":"chest_up"}
            Choose chest_up, waist_up, knee_up or full_body to frame the current speaker.
            @END
            Increment Beat IDs from 1 through 3. Close every block with @END followed by a newline.
            Follow the speaker-specific requirements for TTS and TRANSLATION. EMOTION, INTENSITY and CUES are optional.
            Preserve one physical line per field and JSON escaping in CUES.
            To offer up to three quick replies, put them after an @CHOICES line, one per line, then @END.
            After the final @END, output one STATE_UPDATES line with a JSON array. Use [] when this round caused no
            state change. Each item uses dimension, direction, magnitude and reason. Group encounters also include
            characterId. Emit at most one item per dimension and character for this round.
            Control markers are reserved at the start of a physical line. In SAY values, @ is ordinary punctuation.
            """;
    private static final int MAX_BEATS = 3, MAX_LINE = 4096, MAX_LEGACY_BUFFER = 16_384;
    private static final int NONE = 0, CHOICES = -1;
    private static final Pattern REASONING_TAG = Pattern.compile("(?i)<(/?)(think|analysis)>");
    private static final Set<String> EMOTIONS = Set.of("neutral", "happy", "excited", "embarrassed", "surprised",
            "sad", "angry", "annoyed", "worried", "confused", "tired", "affectionate", "expectant", "serious",
            "relieved", "playful");
    private static final Set<String> INTENSITIES = Set.of("low", "medium", "high");
    private static final List<String> CUE_FIELDS = List.of("bodyMotionId", "faceAnimationId", "expressionPresetId",
            "gazeIntent", "cameraIntent", "actionIntent", "expressionIntent", "effectId");

    interface BeatSink { void ready(int beatId, JSONObject scene) throws Exception; }

    record Completion(int beatCount, int rawBeatCount, JSONArray choices, JSONArray stateUpdates, String format) {}

    private final BeatSink sink;
    private final StringBuilder pending = new StringBuilder();
    private final StringBuilder legacy = new StringBuilder();
    private final Set<Integer> delivered = new HashSet<>();
    private boolean streaming, overflowedLine, overflowedLegacy, finished;
    private String reasoning = "";
    private int block;
    private int rawBeats, parsedBeats;
    private JSONObject fields;
    private JSONArray currentChoices, choices = new JSONArray();
    private JSONArray stateUpdates = new JSONArray();

    StreamingEncounterParser(BeatSink sink) { this.sink = sink; }

    void accept(String delta) throws Exception {
        if (finished) throw new IllegalStateException("Encounter parser is finished.");
        if (!streaming && !overflowedLegacy) {
            if (delta.length() <= MAX_LEGACY_BUFFER - legacy.length()) legacy.append(delta);
            else {
                overflowedLegacy = true;
                legacy.setLength(0);
            }
        }
        for (int i = 0; i < delta.length(); i++) {
            char value = delta.charAt(i);
            if (value == '\n') flushLine();
            else if (pending.length() == MAX_LINE) overflowedLine = true;
            else pending.append(value);
        }
    }

    Completion finish() throws Exception {
        if (finished) throw new IllegalStateException("Encounter parser is finished.");
        finished = true;
        flushLine();
        if (streaming) return new Completion(parsedBeats, rawBeats, choices, stateUpdates, "beat_v1");
        if (overflowedLegacy) return new Completion(0, 0, choices, stateUpdates, "invalid");

        JSONObject scene;
        try {
            scene = EncounterModelResponse.parse(legacy.toString());
        } catch (JSONException invalid) {
            return new Completion(0, 0, choices, stateUpdates, "invalid");
        }
        rawBeats = parsedBeats = scene.getJSONArray("lines").length();
        sink.ready(0, scene);
        JSONArray replies = scene.optJSONArray("quickReplies");
        return new Completion(parsedBeats, rawBeats, replies == null ? choices : replies,
                stateUpdates(scene), scene.optString("responseFormat", "legacy_json"));
    }

    int rawBeatCount() { return rawBeats; }
    int parsedBeatCount() { return parsedBeats; }

    private void flushLine() throws Exception {
        String line = pending.toString();
        pending.setLength(0);
        if (overflowedLine) {
            overflowedLine = false;
            return;
        }
        line = withoutReasoning(line).strip();
        if (line.startsWith("@BEAT ")) {
            rawBeats++;
            String id = line.substring("@BEAT ".length());
            start(id.length() == 1 && id.charAt(0) >= '1' && id.charAt(0) <= '3' ? id.charAt(0) - '0' : NONE);
        } else if (line.equals("@CHOICES")) {
            start(CHOICES);
        } else if (line.equals("@END")) {
            end();
        } else if (line.startsWith("STATE_UPDATES:")) {
            try {
                stateUpdates = new JSONArray(line.substring("STATE_UPDATES:".length()).strip());
            } catch (JSONException ignored) {
                stateUpdates = new JSONArray();
            }
        } else if (block == CHOICES) {
            if (!line.isEmpty() && !line.startsWith("@") && line.length() <= 40 && currentChoices.length() < 3) {
                for (int i = 0; i < currentChoices.length(); i++) if (line.equals(currentChoices.optString(i))) return;
                currentChoices.put(line);
            }
        } else if (block > NONE) {
            field(line);
        }
    }

    private String withoutReasoning(String line) {
        var visible = new StringBuilder();
        var tags = REASONING_TAG.matcher(line);
        int after = 0;
        while (tags.find()) {
            if (reasoning.isEmpty()) visible.append(line, after, tags.start());
            String tag = tags.group(2);
            if (tags.group(1).isEmpty()) reasoning = tag;
            else if (reasoning.equalsIgnoreCase(tag)) reasoning = "";
            after = tags.end();
        }
        if (reasoning.isEmpty()) visible.append(line, after, line.length());
        return visible.toString();
    }

    private void start(int id) {
        streaming = true;
        legacy.setLength(0);
        block = id > NONE && delivered.contains(id) ? NONE : id;
        fields = new JSONObject();
        currentChoices = new JSONArray();
    }

    private void field(String line) throws JSONException {
        int colon = line.indexOf(':');
        if (colon < 0) return;
        String field = line.substring(0, colon);
        String value = line.substring(colon + 1).strip();
        switch (field) {
            case "SAY" -> { if (!fields.has("text") && value.length() <= 240) fields.put("text", value); }
            case "SPEAKER" -> { if (value.length() <= 32) fields.put("speakerId", value); }
            case "TARGETS" -> { if (value.length() <= 80) fields.put("targetIds", value); }
            case "AUDIENCE" -> { if (value.length() <= 80) fields.put("audienceIds", value); }
            case "TTS" -> fields.put("ttsText", value);
            case "TRANSLATION" -> fields.put("translation", value);
            case "EMOTION" -> { if (EMOTIONS.contains(value)) fields.put("emotionIntent", value); }
            case "INTENSITY" -> { if (INTENSITIES.contains(value)) fields.put("emotionIntensity", value); }
            case "CUES" -> fields.put("cues", value);
            case AppointmentProposal.BEAT -> {
                var proposal = AppointmentProposal.parse(value);
                if (proposal != null) fields.put("appointmentProposal", proposal);
            }
            default -> { }
        }
    }

    private void end() throws Exception {
        int id = block;
        block = NONE;
        if (id == CHOICES) {
            choices = currentChoices;
            return;
        }
        if (id <= NONE || delivered.size() == MAX_BEATS) return;
        String text = fields.optString("text", "");
        try {
            EncounterModelResponse.parse("SAY: " + text);
        } catch (JSONException invalid) {
            return;
        }
        boolean cuesIgnored = fields.has("cues") && !appendCues();
        fields.remove("cues");
        fields.put("emotionIntent", fields.optString("emotionIntent", "neutral"));
        fields.put("emotionIntensity", fields.optString("emotionIntensity", "low"));
        delivered.add(id);
        parsedBeats++;
        sink.ready(id, new JSONObject().put("lines", new JSONArray().put(fields))
                .put("responseFormat", "beat_v1").put("cuesIgnored", cuesIgnored));
    }

    private boolean appendCues() throws JSONException {
        JSONObject cues;
        try {
            cues = PhoneStoryGeneration.modelObject(fields.getString("cues"));
        } catch (JSONException invalid) {
            return false;
        }
        for (String name : CUE_FIELDS) {
            if (cues.opt(name) instanceof String value && value.length() <= 256) fields.put(name, value);
        }
        if (!fields.has("gazeIntent") && cues.opt("gaze") instanceof String gaze && gaze.length() <= 32)
            fields.put("gazeIntent", gaze);
        return true;
    }

    private static JSONArray stateUpdates(JSONObject scene) {
        JSONArray updates = scene.optJSONArray("stateUpdates");
        if (updates != null) return updates;
        updates = scene.optJSONArray("state_updates");
        return updates == null ? new JSONArray() : updates;
    }
}
