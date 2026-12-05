package com.campusshowcase.host;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;
import org.json.JSONObject;

final class EncounterReasoningPolicy {
    enum Level { LOW, MEDIUM, HIGH }

    private static final Pattern GREETING = Pattern.compile(
            "(?:早[上安好]*|中午好|晚上好|你好|嗨|哈喽|再见|拜拜|晚安|おはよう(?:ございます)?|こんにちは|"
            + "こんばんは|またね|じゃあね|さようなら|おやすみ|hello|hi|hey|bye|good (?:morning|evening|night))"
            + "[ !！。.,，?？~～]*");
    private static final Pattern CONFLICT = Pattern.compile(
            "决裂|绝交|背叛|无法原谅|永远离开|退学|断絶|絶交|裏切|許せない|"
            + "\\b(?:betray(?:ed|al)?|never forgive|end our friendship|drop out)\\b");
    private static final Pattern REFLECTION = Pattern.compile(
            "之前|上次|那天|一起经历|还记得|关系|吵架|误会|约定|前回|この前|覚えて|関係|喧嘩|約束|"
            + "\\b(?:remember|last time|relationship|misunderstanding|promise|apolog(?:y|ize))\\b");

    static Level recommend(JSONObject state, String playerText) {
        String text = playerText.strip().toLowerCase(Locale.ROOT);
        if (text.isEmpty() || GREETING.matcher(text).matches()) return Level.LOW;
        if (CONFLICT.matcher(text).find()) return Level.HIGH;
        JSONObject mood = state.optJSONObject("state");
        boolean stressed = mood != null && mood.optInt("stress") >= 75;
        boolean pressuredActivity = "conditional".equals(state.optString("availability"))
                && ("training".equals(state.optString("activity")) || "working".equals(state.optString("activity")));
        if (REFLECTION.matcher(text).find() || !state.optString("memories").isBlank()
                || text.codePointCount(0, text.length()) >= 100
                || (stressed || pressuredActivity) && text.codePointCount(0, text.length()) >= 45)
            return Level.MEDIUM;
        return Level.LOW;
    }

    static Level forProvider(JSONObject config, Level recommendation) {
        if (recommendation == null || !"gemini".equals(config.optString("provider"))
                || !"generativelanguage.googleapis.com".equalsIgnoreCase(URI.create(config.optString("address")).getHost()))
            return null;
        String model = config.optString("model");
        if (model.startsWith("models/")) model = model.substring(7);
        return switch (model) {
            case "gemini-3.8-flash", "gemini-3-flash-preview" -> {
                Level configured = configuredLevel(config);
                yield configured == null ? recommendation : configured;
            }
            default -> null;
        };
    }

    static Level configuredLevel(JSONObject config) {
        String configured = config.optString("encounter_reasoning_level").trim().toUpperCase(Locale.ROOT);
        return switch (configured) {
            case "LOW" -> Level.LOW;
            case "MEDIUM" -> Level.MEDIUM;
            case "HIGH" -> Level.HIGH;
            default -> null;
        };
    }
}
