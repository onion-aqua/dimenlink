package com.campusshowcase.host;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

final class EmotionDirectorV2 {
    static final String METADATA = "emotionPresentation";
    private static final Set<String> ACCENTS = Set.of("surprised", "angry", "embarrassed", "excited");

    private record Style(double expressionGain, double gestureThreshold, int transitionMs, int holdMs, int decayMs,
                         int motionCooldownMs, int faceCooldownMs, int cameraCooldownMs, boolean shyLookAway) {
        static Style character(String id) {
            return switch (id) {
                case "ssmk" -> new Style(1.0, .28, 330, 1300, 900, 1050, 1300, 1800, true);
                case "fktn" -> new Style(1.12, .29, 290, 1200, 780, 1100, 1250, 1850, true);
                case "trda" -> new Style(.82, .46, 450, 1500, 1200, 1700, 1650, 2300, false);
                default -> new Style(.92, .36, 390, 1300, 1000, 1400, 1500, 2100, true);
            };
        }
    }

    record Plan(String emotion, double fromIntensity, double targetIntensity, int transitionMs, int holdMs, int decayMs,
                String body, String face, String expression, String gaze, String camera) {
        JSONObject json() throws JSONException {
            return new JSONObject().put("emotion", emotion).put("fromIntensity", fromIntensity)
                    .put("targetIntensity", targetIntensity).put("transitionMs", transitionMs)
                    .put("holdMs", holdMs).put("decayMs", decayMs).put("body", body).put("face", face)
                    .put("expression", expression).put("gaze", gaze).put("camera", camera);
        }

        static Plan read(JSONObject value) {
            return new Plan(value.optString("emotion"), value.optDouble("fromIntensity"), value.optDouble("targetIntensity"),
                    value.optInt("transitionMs"), value.optInt("holdMs"), value.optInt("decayMs"),
                    value.optString("body"), value.optString("face"), value.optString("expression"),
                    value.optString("gaze"), value.optString("camera"));
        }
    }

    record Snapshot(String currentEmotion, String targetEmotion, double currentIntensity,
                    String lastActionId, String lastExpressionId, String gaze, String camera) {}

    static final class State {
        private Plan active;
        private long presentedAt;
        private String previousEmotion = "neutral";
        private double startingStrength;
        private String body = "", face = "", expression = "", gaze = "", camera = "";
        private long bodyAt = -1, faceAt = -1, cameraAt = -1;

        synchronized Snapshot snapshot(long now) {
            double intensity = strength(now);
            String emotion = active == null || intensity < .02 ? "neutral" : active.emotion();
            if (active != null && intensity >= .02 && active.transitionMs() > 170
                    && now - presentedAt < active.transitionMs() / 2) emotion = previousEmotion;
            return new Snapshot(emotion, active == null ? "neutral" : active.emotion(), intensity,
                    body, expression.isEmpty() ? face : expression, gaze, camera);
        }

        synchronized void presented(Plan plan, long now) {
            if (plan == null) return;
            previousEmotion = snapshot(now).currentEmotion();
            startingStrength = strength(now);
            presentedAt = now;
            active = plan;
        }

        synchronized void performed(Plan plan, String type, String asset, long now) {
            if (plan == null || asset.isEmpty()) return;
            switch (type) {
                case "body_motion" -> {
                    if (asset.equals(plan.body())) { body = asset; bodyAt = now; }
                }
                case "face_motion" -> {
                    if (asset.equals(plan.face())) { face = asset; expression = ""; faceAt = now; }
                }
                case "expression" -> {
                    if (asset.equals(plan.expression())) { expression = asset; face = ""; }
                }
                case "actor_behavior" -> { if (asset.equals("story_gaze") && !plan.gaze().isEmpty()) gaze = plan.gaze(); }
                case "camera" -> {
                    if (asset.equals("camera.inline") && !plan.camera().isEmpty()) { camera = plan.camera(); cameraAt = now; }
                }
            }
        }

        private double strength(long now) {
            if (active == null) return 0;
            long elapsed = Math.max(0, now - presentedAt);
            if (elapsed < active.transitionMs())
                return lerp(startingStrength, active.targetIntensity(), smooth((double)elapsed / active.transitionMs()));
            if (elapsed <= active.holdMs()) return active.targetIntensity();
            return active.targetIntensity() * (1 - smooth((double)(elapsed - active.holdMs()) / active.decayMs()));
        }

        private synchronized State copy() {
            var draft = new State();
            draft.active = active;
            draft.presentedAt = presentedAt;
            draft.previousEmotion = previousEmotion;
            draft.startingStrength = startingStrength;
            draft.body = body;
            draft.face = face;
            draft.expression = expression;
            draft.gaze = gaze;
            draft.camera = camera;
            draft.bodyAt = bodyAt;
            draft.faceAt = faceAt;
            draft.cameraAt = cameraAt;
            return draft;
        }
    }

    private final Style style;
    private final State draft;
    private long plannedAt;

    EmotionDirectorV2(String character, State actual, long now) {
        style = Style.character(character);
        draft = actual.copy();
        plannedAt = now;
    }

    void plan(String emotion, String intensity, boolean explicitGaze, JSONObject line) throws JSONException {
        double requested = switch (intensity) {
            case "high" -> .88;
            case "medium" -> .58;
            default -> .28;
        };
        double target = Math.min(1, requested * style.expressionGain());
        double current = draft.strength(plannedAt);
        String lastEmotion = draft.active == null ? "" : draft.active.emotion();
        boolean accent = ACCENTS.contains(emotion) && !emotion.equals(lastEmotion) && requested >= .58;
        int transition = accent ? Math.min(style.transitionMs(), 170) : style.transitionMs();
        String body = line.optString("bodyMotionId"), face = line.optString("faceAnimationId"),
                expression = line.optString("expressionPresetId");
        if (body.equals(draft.body) || !accent && (target < style.gestureThreshold()
                || cooling(draft.bodyAt, style.motionCooldownMs()))) body = "";
        if (face.equals(draft.face) && cooling(draft.faceAt, style.faceCooldownMs())) face = "";

        String gaze = line.optString("gazeIntent"), camera = line.optString("cameraIntent");
        if (!explicitGaze && "embarrassed".equals(emotion)) gaze = style.shyLookAway() ? "release" : "player";
        if (gaze.equals(draft.gaze)) gaze = "";
        if (camera.equals(draft.camera) || !accent && cooling(draft.cameraAt, style.cameraCooldownMs())) camera = "";
        String speech = line.optString("ttsText", line.optString("text"));
        int estimatedSpeech = Math.min(4200, Math.max(900, speech.codePointCount(0, speech.length()) * 110));
        var plan = new Plan(emotion, current, target, transition, Math.max(style.holdMs(), estimatedSpeech),
                style.decayMs(), body, face, expression, gaze, camera);

        writeCue(line, "bodyMotionId", body);
        writeCue(line, "faceAnimationId", face);
        writeCue(line, "expressionPresetId", expression);
        writeCue(line, "gazeIntent", gaze);
        writeCue(line, "cameraIntent", camera);
        line.put("emotionIntent", emotion).put("emotionIntensity", intensity).put(METADATA, plan.json());
        draft.presented(plan, plannedAt);
        draft.performed(plan, "body_motion", body, plannedAt);
        draft.performed(plan, "face_motion", face, plannedAt);
        draft.performed(plan, "expression", expression, plannedAt);
        draft.performed(plan, "actor_behavior", "story_gaze", plannedAt);
        draft.performed(plan, "camera", "camera.inline", plannedAt);
        plannedAt += estimatedSpeech + 240;
    }

    static Map<String, Plan> plans(JSONObject script) {
        var result = new LinkedHashMap<String, Plan>();
        var nodes = script.optJSONArray("nodes");
        for (int i = 0; nodes != null && i < nodes.length(); i++) {
            var node = nodes.optJSONObject(i);
            var data = node == null ? null : node.optJSONObject("data");
            var metadata = data == null ? null : data.optJSONObject(METADATA);
            if (metadata != null) result.put(node.optString("nodeId"), Plan.read(metadata));
        }
        return Map.copyOf(result);
    }

    static Plan planForEvent(Map<String, Plan> plans, String eventId) {
        int colon = eventId.lastIndexOf(':');
        return colon >= 0 ? plans.get(eventId.substring(colon + 1)) : null;
    }

    private boolean cooling(long last, int cooldown) { return last >= 0 && plannedAt - last < cooldown; }
    private static double lerp(double from, double to, double amount) { return from + (to - from) * amount; }
    private static double smooth(double progress) {
        double t = Math.max(0, Math.min(1, progress));
        return t * t * (3 - 2 * t);
    }

    private static void writeCue(JSONObject line, String field, String value) throws JSONException {
        if (value.isEmpty()) line.remove(field);
        else line.put(field, value);
    }
}
