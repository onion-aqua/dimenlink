package com.campusshowcase.host;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.function.ToLongFunction;

final class SpeechTransportPolicy {
    static final String ADAPTIVE_ENABLED = "adaptiveSpeechTransportEnabled";
    static final String MODE = "encounterSpeechTransport";
    static final String PREDICTIVE_ENABLED = "predictiveAudioBufferEnabled";
    private static final int MAX_PROFILES = 48, MAX_SAMPLES = 8, MIN_COMPARABLE_SAMPLES = 3;
    private static final long RECENT_MS = 15 * 60_000L;

    enum Mode { AUTO, WAV, PCM_STREAM }
    enum Length { SHORT, MEDIUM, LONG }

    record Profile(String provider, String model, String endpoint, String configVersion, String language,
                   String voice, Length length) {}
    record Sample(long at, long firstDataMs, long completeMs, long unityStartMs, long nonSilentMs,
                  int underrunFrames, boolean failed) {}
    record Choice(Mode mode, String reason) {}

    private final LinkedHashMap<Profile, Formats> recent = new LinkedHashMap<>(16, .75f, true);

    private static final class Formats {
        final ArrayDeque<Sample> wav = new ArrayDeque<>(), pcm = new ArrayDeque<>();
    }

    static Mode mode(boolean adaptiveEnabled, String configuredMode, boolean legacyPcm) {
        if (!adaptiveEnabled) return legacyPcm ? Mode.PCM_STREAM : Mode.WAV;
        return switch (configuredMode) {
            case "WAV" -> Mode.WAV;
            case "PCM_STREAM" -> Mode.PCM_STREAM;
            default -> Mode.AUTO;
        };
    }

    static Length length(String text, String language) {
        int units = (int)text.codePoints().filter(Character::isLetterOrDigit).count();
        int shortLimit = language.startsWith("ja") || language.startsWith("zh") || language.startsWith("ko") ? 24 : 48;
        return units <= shortLimit ? Length.SHORT : units <= 2 * shortLimit ? Length.MEDIUM : Length.LONG;
    }

    synchronized Choice choose(Mode requested, boolean capable, boolean cacheHit, Profile profile, long now) {
        if (cacheHit) return new Choice(Mode.WAV, "wav_cache");
        if (requested == Mode.WAV) return new Choice(Mode.WAV, "wav_preferred");
        if (!capable) return new Choice(Mode.WAV, "pcm_unverified");
        if (requested == Mode.PCM_STREAM) return new Choice(Mode.PCM_STREAM, "pcm_preferred");
        Formats history = recent.get(profile);
        if (history != null) {
            expire(history, now);
            long unstable = history.pcm.stream().filter(sample -> sample.failed() || sample.underrunFrames() >= 5400).count();
            if (history.pcm.size() >= MIN_COMPARABLE_SAMPLES && unstable * 2 >= history.pcm.size())
                return new Choice(Mode.WAV, "recent_pcm_instability");
            long pcmLead = median(history.pcm, Sample::nonSilentMs);
            long wavLead = median(history.wav, Sample::nonSilentMs);
            if (pcmLead >= 0 && wavLead >= 0)
                return wavLead <= pcmLead + 150 ? new Choice(Mode.WAV, "recent_wav_latency") :
                        new Choice(Mode.PCM_STREAM, "recent_pcm_latency");
        }
        return profile.length() == Length.SHORT ? new Choice(Mode.WAV, "short_line") :
                new Choice(Mode.PCM_STREAM, "verified_longer_line");
    }

    synchronized void record(Profile profile, Mode transport, Sample sample) {
        Formats formats = recent.computeIfAbsent(profile, ignored -> new Formats());
        expire(formats, sample.at());
        var samples = transport == Mode.PCM_STREAM ? formats.pcm : formats.wav;
        samples.addLast(sample);
        if (samples.size() > MAX_SAMPLES) samples.removeFirst();
        if (recent.size() > MAX_PROFILES) recent.remove(recent.keySet().iterator().next());
    }

    synchronized int initialBuffer(Profile profile, long now) {
        Formats history = recent.get(profile);
        if (history == null) return 180;
        expire(history, now);
        int unstable = 0;
        for (var sample : history.pcm) {
            if (sample.underrunFrames() >= 2400) unstable++;
        }
        return 180 + Math.min(120, unstable * 40);
    }

    private static long median(ArrayDeque<Sample> samples, ToLongFunction<Sample> value) {
        long[] valid = samples.stream().filter(sample -> !sample.failed()).mapToLong(value)
                .filter(sample -> sample >= 0).sorted().toArray();
        return valid.length < MIN_COMPARABLE_SAMPLES ? -1 : valid[valid.length / 2];
    }

    private static void expire(Formats history, long now) {
        history.wav.removeIf(sample -> now - sample.at() > RECENT_MS);
        history.pcm.removeIf(sample -> now - sample.at() > RECENT_MS);
    }
}
