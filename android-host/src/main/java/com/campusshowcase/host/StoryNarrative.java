package com.campusshowcase.host;

import java.util.List;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

final class StoryNarrative {
    static final int TEXT_LIMIT = 200;

    private static final List<String> DIMENSIONS = List.of(
            "conflict", "emotion", "suspense", "pace", "twists", "relationship");
    private static final List<String> ACTOR_FIELDS = List.of("publicGoal", "motivation", "secret", "relationship");
    private static final Map<String, Map<String, String>> OPTIONS = Map.of(
            "tone", Map.of("warm", "warm everyday life", "comedy", "light comedy", "romance", "gentle romance",
                    "mystery", "mystery and discovery", "bittersweet", "bittersweet and reflective"),
            "structure", Map.of("daily", "daily routine → a small incident → character responses → a warm resolution",
                    "five_act", "opening → development → complication → climax → resolution",
                    "mystery", "question → clues → misdirection → reveal → payoff",
                    "serial", "setup → incident → complication → turn → a question for the next episode"),
            "curve", Map.of("warm", "calm → a small surprise → shared warmth → a quiet finish",
                    "recovery", "ease → tension → setback → recovery → warmth",
                    "rise_fall", "anticipation → conflict → relief → renewed tension → climax",
                    "romance", "connection → hesitation → affection → growing intimacy",
                    "reveal", "uncertainty → accumulating clues → recognition → clarity",
                    "bittersweet", "hope → emotional high point → loss or missed opportunity → quiet reflection"),
            "ending", Map.of("resolved", "resolve the central dramatic question",
                    "open", "leave the outcome open while completing this story's emotional beat",
                    "bittersweet", "close with an outcome that carries both gain and loss",
                    "cliffhanger", "complete the current beat and end on a concrete unresolved consequence"));
    private static final List<String> INTENSITY_LABELS = List.of("very low", "low", "moderate", "high", "very high");

    static JSONObject read(JSONObject form) throws JSONException {
        var narrative = new JSONObject();
        if (form.isNull("narrative")) return narrative;
        var source = form.getJSONObject("narrative");
        for (String key : List.of("tone", "structure", "curve", "ending")) {
            if (source.isNull(key)) continue;
            Object value = source.get(key);
            if (!(value instanceof String id) || !OPTIONS.get(key).containsKey(id))
                throw new JSONException("Unknown story " + key + ".");
            narrative.put(key, id);
        }
        for (String key : List.of("conflict", "stakes")) copyText(source, narrative, key);
        if (!source.isNull("intensity")) {
            var values = source.getJSONObject("intensity");
            var intensity = new JSONObject();
            for (String key : DIMENSIONS) {
                if (values.isNull(key)) continue;
                Object value = values.get(key);
                if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue()) ||
                        number.doubleValue() < 0 || number.doubleValue() > 100)
                    throw new JSONException("Invalid story intensity for " + key + ".");
                intensity.put(key, value);
            }
            if (intensity.length() > 0) narrative.put("intensity", intensity);
        }
        return narrative;
    }

    static JSONObject prompt(JSONObject narrative) throws JSONException {
        var prompt = new JSONObject();
        for (String key : List.of("tone", "structure", "curve", "ending")) {
            if (narrative.has(key)) prompt.put(key, OPTIONS.get(key).get(narrative.getString(key)));
        }
        for (String key : List.of("conflict", "stakes")) copyText(narrative, prompt, key);
        if (narrative.has("intensity")) {
            var values = narrative.getJSONObject("intensity");
            var intensity = new JSONObject();
            for (String key : DIMENSIONS)
                if (values.has(key))
                    intensity.put(key, INTENSITY_LABELS.get(Math.min(4, (int) (values.getDouble(key) / 20))));
            prompt.put("intensity", intensity);
        }
        return prompt;
    }

    static void copyActorFields(JSONObject source, JSONObject target) throws JSONException {
        for (String key : ACTOR_FIELDS) copyText(source, target, key);
    }

    private static void copyText(JSONObject source, JSONObject target, String key) throws JSONException {
        if (source.isNull(key)) return;
        Object value = source.get(key);
        if (!(value instanceof String text) || text.length() > TEXT_LIMIT)
            throw new JSONException("Story " + key + " must be no longer than " + TEXT_LIMIT + " characters.");
        if (!text.isBlank()) target.put(key, text.strip());
    }

    private StoryNarrative() {}
}
