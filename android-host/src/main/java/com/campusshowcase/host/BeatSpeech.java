package com.campusshowcase.host;

import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

final class BeatSpeech {
    static final String SAME = "@SAME";
    static final String INSTRUCTIONS = """
            Use the speaking character's speechRequirements. Write SAY in SAY_LANGUAGE and TTS in SPEECH_LANGUAGE.
            If INDEPENDENT_TTS_REQUIRED is true, write a complete localized TTS field immediately after SAY.
            Include an independent TTS line for short utterances as well. Translate the same meaning and tone
            without adding stage directions. Use TTS: @SAME only when SAY_LANGUAGE and SPEECH_LANGUAGE match.
            Write TRANSLATION in TRANSLATION_LANGUAGE when it differs from SAY_LANGUAGE and is not none.
            TRANSLATION may be used for speech only if TRANSLATION_CAN_SUPPLY_TTS is true and the text is valid.
            """;
    private static final Pattern KANA = Pattern.compile("[\\u3041-\\u3096\\u30a1-\\u30fa\\uff66-\\uff9d]");
    private static final Pattern HAN = Pattern.compile("\\p{IsHan}");
    private static final Pattern LATIN = Pattern.compile("\\p{IsLatin}");
    private static final Pattern SIMPLIFIED_ONLY = Pattern.compile("[书买练习场课语见们请时还这过吗说对谢步进没边师园]");

    static JSONObject requirements(JSONObject settings) throws JSONException {
        String reply = settings.optString("reply", ReplyLanguages.DEFAULTS.reply());
        String tts = settings.optString("tts", reply);
        String translation = settings.optString("translation", ReplyLanguages.DEFAULTS.translation());
        boolean independent = !reply.equals(tts);
        return PhoneClient.object("SAY_LANGUAGE", reply, "SPEECH_LANGUAGE", tts, "TRANSLATION_LANGUAGE", translation,
                "INDEPENDENT_TTS_REQUIRED", independent, "TRANSLATION_CAN_SUPPLY_TTS", independent && tts.equals(translation));
    }

    record Selection(String text, String source, boolean independent, String explicitStatus, String skipReason) {
        void writeMetadata(JSONObject data) throws JSONException {
            data.put("ttsTextSource", source).put("independentTtsRequired", independent)
                    .put("explicitTtsStatus", explicitStatus);
            if (!skipReason.isEmpty()) data.put("ttsSkipReason", skipReason);
        }
    }

    static Selection select(JSONObject line, String original, ReplyLanguages languages) {
        boolean independent = languages.separateSpeech();
        if (!pronounceable(original))
            return new Selection("", "none", false, "not_applicable", "speech_text_nonverbal");
        if (!independent) {
            String originalIssue = issue(original, languages.tts());
            return originalIssue.isEmpty() ? new Selection(original, "say", false, "not_required", "")
                    : new Selection("", "none", false, "not_required", originalIssue);
        }

        String explicit = ReplyLanguages.text(line, "ttsText");
        String explicitIssue = issue(explicit, languages.tts());
        if (explicitIssue.isEmpty()) return new Selection(explicit, "tts", true, "valid", "");

        String skip = explicitIssue;
        if (languages.tts().equals(languages.translation())) {
            String translation = ReplyLanguages.text(line, "translation");
            String translationIssue = issue(translation, languages.tts());
            if (translationIssue.isEmpty()) return new Selection(translation, "translation", true, explicitIssue, "");
            if ("speech_text_missing".equals(skip)) skip = translationIssue;
        }
        return new Selection("", "none", true, explicitIssue, skip);
    }

    private static boolean pronounceable(String value) {
        return value.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    private static String issue(String text, String language) {
        if (text.isEmpty()) return "speech_text_missing";
        if (SAME.equals(text)) return "speech_same_language_token_mismatch";
        if (text.length() > 600) return "speech_text_invalid";
        if (!pronounceable(text)) return "speech_text_nonverbal";
        if (ReplyLanguages.wrongLanguage(text, language)) return "speech_language_mismatch";
        boolean kana = KANA.matcher(text).find();
        if ("ja".equals(language) && !kana && SIMPLIFIED_ONLY.matcher(text).find()
                || !"ja".equals(language) && kana && !HAN.matcher(text).find() && !LATIN.matcher(text).find())
            return "speech_language_mismatch";
        return "";
    }

    private BeatSpeech() {}
}
