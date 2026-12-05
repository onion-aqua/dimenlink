package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;

record AsrConfig(int callSilenceDurationMs, int voiceNoteSilenceDurationMs, float vadThreshold,
                 int preSpeechPaddingMs, int postSpeechPaddingMs, int minSpeechDurationMs,
                 int maxSpeechDurationMs, String language, boolean savePcm) {
    static final int RATE = 16000, WINDOW = 512;
    static final String[] LANGUAGES = {"auto", "zh", "yue", "en", "ja", "ko"};
    static final String CALL_SILENCE = "call_silence_ms", NOTE_SILENCE = "voice_note_silence_ms";
    static final String LANGUAGE = "language", PCM = "save_pcm", ALIASES = "aliases";
    static final AsrConfig DEFAULT = new AsrConfig(800, 1000, .5f, 150, 200, 250, 15000, "auto", false);

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("local_asr", Context.MODE_PRIVATE);
    }

    static AsrConfig load(Context context) {
        var prefs = preferences(context);
        String language = prefs.getString(LANGUAGE, DEFAULT.language);
        if (!java.util.List.of(LANGUAGES).contains(language)) language = DEFAULT.language;
        return new AsrConfig(
                milliseconds(prefs, CALL_SILENCE, DEFAULT.callSilenceDurationMs, 200, 2500),
                milliseconds(prefs, NOTE_SILENCE, DEFAULT.voiceNoteSilenceDurationMs, 200, 2500),
                Math.max(.1f, Math.min(.95f, prefs.getFloat("vad_threshold", DEFAULT.vadThreshold))),
                milliseconds(prefs, "pre_speech_ms", DEFAULT.preSpeechPaddingMs, 0, 1000),
                milliseconds(prefs, "post_speech_ms", DEFAULT.postSpeechPaddingMs, 0, 500),
                milliseconds(prefs, "min_speech_ms", DEFAULT.minSpeechDurationMs, 64, 800),
                milliseconds(prefs, "max_speech_ms", DEFAULT.maxSpeechDurationMs, 2000, 25000),
                language, prefs.getBoolean(PCM, false));
    }

    private static int milliseconds(SharedPreferences prefs, String key, int defaultValue, int min, int max) {
        return Math.max(min, Math.min(max, prefs.getInt(key, defaultValue)));
    }

    static int samples(int ms) { return ms * (RATE / 1000); }
    static long duration(long samples) { return samples * 1000 / RATE; }

    int silence(boolean call) { return call ? callSilenceDurationMs : voiceNoteSilenceDurationMs; }
}
