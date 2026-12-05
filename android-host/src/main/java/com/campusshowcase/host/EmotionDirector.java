package com.campusshowcase.host;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONException;
import org.json.JSONObject;

final class EmotionDirector {
    private enum Emotion {
        NEUTRAL, AFFECTIONATE, HAPPY, EXCITED, PLAYFUL, SURPRISED, EMBARRASSED, WORRIED, SAD, ANGRY,
        ANNOYED, SERIOUS, CONFUSED, TIRED, EXPECTANT, RELIEVED
    }

    private final String character, outfit;
    private final PerformanceCatalog catalog;
    private final EmotionDirectorV2 continuous;
    private final List<String> recentBodies = new ArrayList<>(), recentFaces = new ArrayList<>();
    private String activeBody, lastBodyFamily = "";
    private boolean cameraEstablished;

    EmotionDirector(String character, String outfit, PerformanceCatalog catalog,
                    EmotionDirectorV2.State runtime, long now) {
        this.character = character;
        this.outfit = outfit;
        this.catalog = catalog;
        activeBody = runtime == null ? "" : runtime.snapshot(now).lastActionId();
        cameraEstablished = runtime != null && !runtime.snapshot(now).camera().isEmpty();
        PerformanceCatalog.remember(recentBodies, activeBody);
        continuous = runtime == null ? null : new EmotionDirectorV2(character, runtime, now);
    }

    private String explicit(JSONObject line, String field, String type) {
        String id = line.optString(field);
        return catalog.available(character, outfit, type, id) ? id : "";
    }

    void apply(JSONObject candidate, JSONObject line) throws JSONException {
        Emotion emotion = readEmotion(label(candidate, "emotionIntent"));
        if (emotion == null) emotion = readEmotion(label(candidate, "emotion"));
        if (emotion == null) emotion = infer(line.optString("text"));
        String intensity = label(candidate, "emotionIntensity", "intensity");
        boolean subtle = "low".equals(intensity) ||
                candidate.optDouble("emotionIntensity", candidate.optDouble("intensity", 1)) < .35;
        String intent = label(candidate, "expressionIntent", "faceIntent");
        Emotion faceEmotion = readEmotion(intent);
        String family = faceEmotion == null && !intent.isEmpty() ? intent : family(faceEmotion == null ? emotion : faceEmotion);
        if (faceEmotion == null) faceEmotion = emotion;

        String body = explicit(line, "bodyMotionId", PerformanceCatalog.BODY);
        String actionIntent = label(candidate, "actionIntent", "bodyIntent");
        String bodyFamily = bodyFamily(emotion);
        if (body.isEmpty()) {
            bodyFamily = switch (actionIntent) {
                case "hold", "none", "hold_pose" -> "";
                case "nod", "small_nod" -> "agree";
                case "ponder", "thinking" -> "think";
                case "talking" -> "talk";
                case "" -> subtle || bodyFamily.equals(lastBodyFamily) ? "" : bodyFamily;
                default -> actionIntent;
            };
            if (!bodyFamily.isEmpty()) body = catalog.pickForLine(character, outfit, PerformanceCatalog.BODY, bodyFamily,
                    recentBodies, subtle || intent.equals("hold") ? "" : family);
        }
        if (body.equals(activeBody)) body = "";
        write(line, "bodyMotionId", body);

        String face = explicit(line, "faceAnimationId", PerformanceCatalog.FACE);
        String expression = explicit(line, "expressionPresetId", PerformanceCatalog.EXPRESSION);
        if (face.isEmpty() && expression.isEmpty() && !intent.equals("hold")) {
            if (!subtle) face = catalog.pickForLine(character, outfit, PerformanceCatalog.FACE, family, recentFaces,
                    body.isEmpty() ? activeBody : body);
            if (face.isEmpty()) {
                expression = expressionCue(faceEmotion);
                if (expression.isEmpty()) expression = catalog.pick(character, outfit, PerformanceCatalog.EXPRESSION, family, List.of(), "");
            }
        }
        write(line, "faceAnimationId", face);
        write(line, "expressionPresetId", expression);

        if (!line.has("gazeIntent")) {
            String gaze = label(candidate, "gazeIntent");
            line.put("gazeIntent", gaze.equals("player") || gaze.equals("release") ? gaze
                    : emotion == Emotion.EMBARRASSED ? "release" : "player");
        }
        if (!line.has("cameraIntent")) {
            String camera = label(candidate, "cameraIntent");
            if (DialogueCamera.supports(camera, true)) line.put("cameraIntent", camera);
            else if (!cameraEstablished) line.put("cameraIntent", "speaker_upper_body");
        }
        if (continuous != null) {
            String level = switch (intensity) {
                case "low", "medium", "high" -> intensity;
                default -> subtle ? "low" : "medium";
            };
            String explicitGaze = label(candidate, "gazeIntent");
            continuous.plan(emotion.name().toLowerCase(Locale.ROOT), level,
                    explicitGaze.equals("player") || explicitGaze.equals("release"), line);
        }
        if (line.has("cameraIntent")) cameraEstablished = true;
        if (line.has("bodyMotionId")) {
            activeBody = line.getString("bodyMotionId");
            lastBodyFamily = bodyFamily;
            PerformanceCatalog.remember(recentBodies, activeBody);
        }
        if (line.has("faceAnimationId")) PerformanceCatalog.remember(recentFaces, line.getString("faceAnimationId"));
    }

    private String bodyFamily(Emotion emotion) {
        if (emotion == Emotion.NEUTRAL || emotion == Emotion.SERIOUS) return activeBody.isEmpty() ? "talk" : "";
        return family(emotion);
    }

    private static String family(Emotion emotion) {
        return switch (emotion) {
            case HAPPY, EXCITED, PLAYFUL -> "joy";
            case AFFECTIONATE, RELIEVED -> "affection";
            case SURPRISED, EXPECTANT -> "surprise";
            case EMBARRASSED -> "shy";
            case WORRIED, CONFUSED -> "tension";
            case SAD, TIRED -> "sadness";
            case ANGRY, ANNOYED -> "anger";
            case NEUTRAL, SERIOUS -> "calm";
        };
    }

    private String preset(String... sources) {
        for (String source : sources) {
            String id = catalog.assetForSource(character, outfit, PerformanceCatalog.EXPRESSION, source);
            if (!id.isEmpty()) return id;
        }
        return "";
    }

    private String expressionCue(Emotion emotion) {
        return switch (emotion) {
            case AFFECTIONATE, RELIEVED -> preset("smile", "neutral");
            case HAPPY, EXCITED -> preset("happy", "smile", "neutral");
            case PLAYFUL -> preset("amused", "smile", "neutral");
            case SURPRISED -> preset("surprised", "neutral");
            case EMBARRASSED -> preset("shy", "neutral");
            case WORRIED, CONFUSED -> preset("worried", "neutral");
            case EXPECTANT -> preset("smile", "surprised", "neutral");
            case SAD -> preset("sad", "neutral");
            case ANGRY, ANNOYED -> preset("angry", "neutral");
            case TIRED -> preset("neutral", "sad");
            case NEUTRAL, SERIOUS -> preset("neutral");
        };
    }

    private static Emotion readEmotion(String intent) {
        return switch (intent) {
            case "neutral", "calm" -> Emotion.NEUTRAL;
            case "affection", "affectionate", "warm", "friendly", "smile", "soft_smile", "gentle", "supportive" -> Emotion.AFFECTIONATE;
            case "happy", "joy", "joyful", "cheerful", "glad" -> Emotion.HAPPY;
            case "excited", "enthusiastic" -> Emotion.EXCITED;
            case "playful", "amused", "teasing" -> Emotion.PLAYFUL;
            case "surprised", "surprise", "startled", "shocked", "wide_eyes" -> Emotion.SURPRISED;
            case "embarrassed", "shy", "flustered" -> Emotion.EMBARRASSED;
            case "tension", "concerned", "worried", "uneasy", "nervous", "frown" -> Emotion.WORRIED;
            case "sadness", "sad", "sorrowful", "disappointed", "crying" -> Emotion.SAD;
            case "annoyed", "frustrated" -> Emotion.ANNOYED;
            case "anger", "angry", "mad" -> Emotion.ANGRY;
            case "serious", "focused", "firm" -> Emotion.SERIOUS;
            case "confused", "puzzled" -> Emotion.CONFUSED;
            case "tired", "sleepy", "bored" -> Emotion.TIRED;
            case "expectant", "hopeful", "curious" -> Emotion.EXPECTANT;
            case "relieved", "relief" -> Emotion.RELIEVED;
            default -> null;
        };
    }

    private static Emotion infer(String text) {
        String spoken = text.strip().toLowerCase(Locale.ROOT);
        if (startsWithAny(spoken, "真的吗", "诶？", "欸？", "えっ", "really?", "wait, what"))
            return Emotion.SURPRISED;
        if (startsWithAny(spoken, "哈哈", "嘿嘿", "ふふ", "あはは", "haha"))
            return Emotion.PLAYFUL;
        if (startsWithAny(spoken, "谢谢", "太好了", "ありがとう", "よかった", "thank you", "that's great"))
            return Emotion.AFFECTIONATE;
        if (startsWithAny(spoken, "你还好吗", "你没事吧", "大丈夫？", "are you okay", "are you all right"))
            return Emotion.WORRIED;
        return Emotion.NEUTRAL;
    }

    private static boolean startsWithAny(String text, String... prefixes) {
        for (String prefix : prefixes)
            if (text.startsWith(prefix)) return true;
        return false;
    }

    private static String label(JSONObject object, String key) {
        return object.optString(key).strip().toLowerCase(Locale.ROOT);
    }

    private static String label(JSONObject object, String key, String alias) {
        String value = label(object, key);
        return value.isEmpty() || value.equals("null") ? label(object, alias) : value;
    }

    private static void write(JSONObject line, String key, String value) throws JSONException {
        if (value.isEmpty()) line.remove(key);
        else line.put(key, value);
    }
}
