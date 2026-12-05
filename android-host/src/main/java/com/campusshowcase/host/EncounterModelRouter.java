package com.campusshowcase.host;

import java.util.Locale;
import java.util.function.IntPredicate;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

final class EncounterModelRouter {
    static final String SETTINGS = "encounterModelRouting";
    static final String CURRENT = "CURRENT";
    enum Tier {
        FAST, BALANCED, QUALITY;
        String key() { return name().toLowerCase(Locale.ROOT); }
        EncounterReasoningPolicy.Level reasoning() {
            return switch (this) {
                case FAST -> EncounterReasoningPolicy.Level.LOW;
                case BALANCED -> EncounterReasoningPolicy.Level.MEDIUM;
                case QUALITY -> EncounterReasoningPolicy.Level.HIGH;
            };
        }
    }

    record Decision(Tier recommendedTier, Tier tier, int primary, int fallback, boolean routed) {}

    private static final Pattern DISPUTE = Pattern.compile(
            "谁的问题|谁的错|谁该道歉|争执.*(解释|责任)|誰のせい|whose fault|who was to blame");
    private static final Pattern RELATIONSHIP = Pattern.compile(
            "躲着我|不理我|避けて|よそよそしい|avoiding me|ignoring me");

    static Decision choose(JSONObject settings, JSONObject state, String text, Tier previous, int current,
                           IntPredicate verified) {
        Tier recommended = recommend(state, text);
        if (!settings.optBoolean("enabled")) return new Decision(recommended, recommended, current, 0, false);
        String override = state.optString("encounterModelTier", settings.optString("override"));
        if (CURRENT.equals(override)) return new Decision(recommended, recommended, current, 0, false);
        Tier explicit = tier(override);
        // Hold the earlier tier for one turn before a downgrade.
        Tier selected = explicit != null ? explicit
                : previous != null && previous.ordinal() > recommended.ordinal() ? previous : recommended;
        int configured = settings.optInt(selected.key());
        if (configured < 1 || configured > 3 || !verified.test(configured))
            return new Decision(recommended, selected, current, 0, false);
        int fallback = configured != current && settings.optBoolean("fallbackCurrent") ? current : 0;
        return new Decision(recommended, selected, configured, fallback, true);
    }

    static Tier tier(String value) {
        for (Tier tier : Tier.values()) if (tier.name().equals(value)) return tier;
        return null;
    }

    private static Tier recommend(JSONObject state, String text) {
        if (text.isBlank()) return Tier.FAST;
        String normalized = text.toLowerCase(Locale.ROOT);
        JSONArray others = state.optJSONArray("relatedCharacters");
        JSONArray canon = state.optJSONArray("canonKnowledge");
        if (state.optBoolean("importantStoryEvent") || others != null && others.length() >= 2
                || canon != null && canon.length() >= 4 || DISPUTE.matcher(normalized).find()) return Tier.QUALITY;
        return switch (EncounterReasoningPolicy.recommend(state, text)) {
            case HIGH -> Tier.QUALITY;
            case MEDIUM -> Tier.BALANCED;
            case LOW -> RELATIONSHIP.matcher(normalized).find() ? Tier.BALANCED : Tier.FAST;
        };
    }

    static boolean verified(JSONObject capabilities, String language) {
        if (capabilities == null || !capabilities.optBoolean("streaming") || !capabilities.optBoolean("beatV1"))
            return false;
        JSONArray languages = capabilities.optJSONArray("languages");
        for (int i = 0; languages != null && i < languages.length(); i++)
            if (language.equals(languages.optString(i))) return true;
        return false;
    }
}
