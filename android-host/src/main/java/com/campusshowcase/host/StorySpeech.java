package com.campusshowcase.host;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.json.JSONArray;
import org.json.JSONObject;

final class StorySpeech {
    private static final long ENCOUNTER_SPEECH_BUDGET_MS = 18000;
    private static final java.util.concurrent.ExecutorService ENCOUNTER_SPEECH = Executors.newFixedThreadPool(2);
    private static final SpeechTransportPolicy TRANSPORT = new SpeechTransportPolicy();

    private record Line(String script, String node, String speaker, String reply, String language, String translation,
                        String text, String emotion, String intensity, String skipReason) {
        static Line read(String script, JSONObject node) throws org.json.JSONException {
            if (!"dialogue".equals(node.optString("type"))) return null;
            var data = node.getJSONObject("data");
            String text = data.getString("ttsText");
            return new Line(script, node.getString("nodeId"), node.getString("speakerSlotId"), data.getString("language"),
                    data.getString("ttsLanguage"), data.optString("configuredTranslationLanguage", "none"), text,
                    data.optString("emotionIntent", "neutral"), data.optString("emotionIntensity", "low"),
                    data.optString("ttsSkipReason", "speech_text_missing"));
        }

        void report(String status, String details) {
            android.util.Log.i("CampusB7", status + " script=" + script + " node=" + node + " character=" + speaker
                    + " slot=" + speaker + " reply=" + reply + " tts=" + language + " translation=" + translation + details);
        }
    }

    record Voice(JSONObject reference, byte[] bytes) {}

    static final class PcmTiming {
        volatile long started, firstDataMs = -1, completeMs = -1, unityStartMs = -1, nonSilentMs = -1;
    }

    static final class WavTiming {
        final SpeechTransportPolicy.Profile profile;
        final long started, firstDataMs, completeMs;
        long unityStartMs = -1, nonSilentMs = -1;

        WavTiming(SpeechTransportPolicy.Profile profile, long started, long firstDataMs, long completeMs) {
            this.profile = profile;
            this.started = started;
            this.firstDataMs = firstDataMs;
            this.completeMs = completeMs;
        }

        void observe(String type, long now) {
            switch (type) {
                case "speechWavAudioSourceStarted" -> unityStartMs = now - started;
                case "speechWavStarted" -> nonSilentMs = now - started;
                case "speechWavCompleted", "speechWavFailed" -> TRANSPORT.record(profile,
                        SpeechTransportPolicy.Mode.WAV, new SpeechTransportPolicy.Sample(now, firstDataMs, completeMs,
                                unityStartMs, nonSilentMs, 0, "speechWavFailed".equals(type)));
                default -> { }
            }
        }
    }

    record PcmLine(String node, String speaker, String language, PhoneProviders.SpeechRequest request, String cacheKey,
                   SpeechTransportPolicy.Profile profile, int initialBufferMs, PcmTiming timing) {}

    private static SpeechTransportPolicy.Profile profile(PhoneProviders.SpeechRequest request, Line line) {
        return new SpeechTransportPolicy.Profile(request.provider(), request.model(), request.address(),
                request.configVersion(), line.language(), request.voice(),
                SpeechTransportPolicy.length(line.text(), line.language()));
    }

    static PcmLine pcmLine(PhoneClient phone, OnDeviceStoryCompiler.Result result, File cacheDir,
                           SpeechTransportPolicy.Mode mode, boolean predictiveBuffer, JSONObject metrics) throws Exception {
        metrics.put("speechTransportRequested", mode.name());
        if (mode == SpeechTransportPolicy.Mode.WAV) {
            metrics.put("speechTransportReason", "wav_preferred");
            return null;
        }
        var script = result.script();
        var nodes = script.getJSONArray("nodes");
        Line dialogue = null;
        for (int i = 0; i < nodes.length(); i++) {
            var line = Line.read(script.getString("scriptId"), nodes.getJSONObject(i));
            if (line == null) continue;
            if (dialogue != null || line.text().isBlank()) return null;
            dialogue = line;
        }
        if (dialogue == null || !phone.hasStorySpeech()) return null;
        PhoneProviders.SpeechRequest request;
        try {
            request = phone.storySpeechRequest(dialogue.speaker(), dialogue.text(), dialogue.language(),
                    dialogue.emotion(), dialogue.intensity());
        } catch (B6Client.Failure unavailable) {
            return null;
        }
        boolean capable = PhoneProviders.supportsPcm(request);
        String cacheKey = capable && phone.encounterSpeechCacheEnabled() ? EncounterSpeechCache.key(request,
                dialogue.speaker(), dialogue.language(), dialogue.emotion(), dialogue.intensity()) : null;
        boolean cached = cacheKey != null && EncounterSpeechCache.read(cacheDir, cacheKey) != null;
        var profile = profile(request, dialogue);
        long now = android.os.SystemClock.elapsedRealtime();
        var choice = TRANSPORT.choose(mode, capable, cached, profile, now);
        metrics.put("speechTransportReason", choice.reason()).put("speechLength", profile.length().name());
        if (choice.mode() != SpeechTransportPolicy.Mode.PCM_STREAM) return null;
        int initialBuffer = predictiveBuffer ? TRANSPORT.initialBuffer(profile, now) : 0;
        metrics.put("speechInitialBufferMs", initialBuffer == 0 ? 180 : initialBuffer);
        return new PcmLine(dialogue.node(), dialogue.speaker(), dialogue.language(), request, cacheKey,
                profile, initialBuffer, new PcmTiming());
    }

    static void recordPcmPlayback(PcmLine line, String type, String error, int underrunFrames, long now) {
        var timing = line.timing();
        if ("speechStreamStarted".equals(type)) {
            timing.nonSilentMs = now - timing.started;
        } else if ("speechStreamAudioSourceStarted".equals(type)) {
            timing.unityStartMs = now - timing.started;
        } else if (!"pcm_stream_interrupted".equals(error)) {
            boolean failed = "speechStreamFailed".equals(type);
            TRANSPORT.record(line.profile(), SpeechTransportPolicy.Mode.PCM_STREAM,
                    new SpeechTransportPolicy.Sample(now, timing.firstDataMs, timing.completeMs,
                            timing.unityStartMs, timing.nonSilentMs, underrunFrames, failed));
        }
    }

    static Map<String, byte[]> prepare(PhoneClient phone, OnDeviceStoryCompiler.Result result, File cacheDir) throws Exception {
        return prepare(phone, result, cacheDir, new AgentHttp.Control(), false);
    }

    static Map<String, byte[]> prepare(PhoneClient phone, OnDeviceStoryCompiler.Result result, File cacheDir,
                                       AgentHttp.Control control, boolean encounter) throws Exception {
        return prepare(phone, result, cacheDir, control, encounter, 0, null);
    }

    static Map<String, byte[]> prepare(PhoneClient phone, OnDeviceStoryCompiler.Result result, File cacheDir,
                                       AgentHttp.Control control, boolean encounter, long deadline,
                                       JSONObject metrics) throws Exception {
        return prepare(phone, result, cacheDir, control, encounter, deadline, metrics, null);
    }

    static Map<String, byte[]> prepare(PhoneClient phone, OnDeviceStoryCompiler.Result result, File cacheDir,
                                       AgentHttp.Control control, boolean encounter, long deadline,
                                       JSONObject metrics, java.util.function.Consumer<WavTiming> timing) throws Exception {
        var audio = new HashMap<String, byte[]>();
        var script = result.script();
        String scriptId = script.getString("scriptId");
        boolean configured = phone.hasStorySpeech();
        var nodes = script.getJSONArray("nodes");
        var lines = new LinkedHashMap<String, Line>();
        for (int i = 0; i < nodes.length(); i++) {
            var node = nodes.getJSONObject(i);
            Line line = Line.read(scriptId, node);
            if (line == null) continue;
            if (line.text().isBlank()) line.report("TTS_SKIPPED", " reason=" + line.skipReason());
            else if (!configured) line.report("TTS_SKIPPED", " reason=provider_not_configured");
            else lines.put(line.node(), line);
        }
        if (lines.isEmpty()) return audio;
        Map<Line, Voice> prepared = new HashMap<>();
        if (encounter && deadline == 0) deadline = android.os.SystemClock.elapsedRealtime() + ENCOUNTER_SPEECH_BUDGET_MS;
        if (encounter && deadline > android.os.SystemClock.elapsedRealtime() && lines.size() == 1) {
            var line = lines.values().iterator().next();
            Voice voice = synthesize(phone, line, cacheDir, control, deadline, metrics, timing);
            if (voice != null) prepared.put(line, voice);
        } else if (encounter && deadline > android.os.SystemClock.elapsedRealtime()) {
            prepared = prepareEncounter(phone, lines, cacheDir, control, deadline);
        } else if (encounter) {
            for (var line : lines.values()) line.report("TTS_SKIPPED", " reason=deadline_before_request");
        }
        var voices = new HashMap<String, Voice>();
        for (var item : lines.entrySet()) {
            control.check();
            Line line = item.getValue();
            Voice voice = prepared.get(line);
            if (voice == null && !encounter) {
                voice = synthesize(phone, line, cacheDir, control, 0);
                if (voice != null) prepared.put(line, voice);
            }
            if (voice != null) voices.put(item.getKey(), voice);
        }
        return attach(result, voices, encounter);
    }

    static Voice prepareLine(PhoneClient phone, String scriptId, JSONObject node, File cacheDir,
                             AgentHttp.Control control) throws Exception {
        Line line = Line.read(scriptId, node);
        if (line == null) return null;
        if (line.text().isBlank() || !phone.hasStorySpeech()) {
            line.report("TTS_SKIPPED", " reason=" + (line.text().isBlank() ? line.skipReason() : "provider_not_configured"));
            return null;
        }
        return synthesize(phone, line, cacheDir, control, 0);
    }

    static Map<String, byte[]> attach(OnDeviceStoryCompiler.Result result, Map<String, Voice> voices,
                                      boolean encounter) throws Exception {
        var audio = new HashMap<String, byte[]>();
        if (voices.isEmpty()) return audio;
        var nodes = result.script().getJSONArray("nodes");
        var tracks = result.script().getJSONArray("tracks");

        double addedTime = 0;
        var cueNodes = new HashMap<String, JSONObject>();
        for (int i = 0; i < nodes.length(); i++) {
            var node = nodes.getJSONObject(i);
            String nodeId = node.getString("nodeId");
            double start = node.getDouble("sourceTimeSeconds") + addedTime;
            node.put("sourceTimeSeconds", start);
            cueNodes.put(nodeId, node);
            var prepared = voices.get(nodeId);
            if (prepared == null) continue;
            var voice = prepared.reference();
            audio.putIfAbsent(voice.getString("audioId"), prepared.bytes());
            double voiceSeconds = voice.getDouble("durationSeconds");
            double readingSeconds = node.getDouble("durationSeconds");
            if (encounter || voiceSeconds > readingSeconds) {
                addedTime += voiceSeconds - readingSeconds;
                node.put("durationSeconds", voiceSeconds);
            }
            String voiceId = "voice:" + nodeId;
            node.put("voiceEventId", voiceId);
            var event = new JSONObject().put("eventId", voiceId).put("operation", "voice")
                    .put("startSeconds", start).put("durationSeconds", voiceSeconds).put("branchScope", "root")
                    .put("data", new JSONObject().put("generatedVoice", voice));
            tracks.put(new JSONObject().put("trackId", voiceId).put("type", "voice")
                    .put("actorSlotId", node.getString("speakerSlotId")).put("events", new JSONArray().put(event)));
        }
        for (int i = 0; i < tracks.length(); i++) {
            var events = tracks.getJSONObject(i).getJSONArray("events");
            for (int j = 0; j < events.length(); j++) {
                var event = events.getJSONObject(j);
                var data = event.optJSONObject("data");
                var node = data == null ? null : cueNodes.get(data.optString("dialogueAnchorNodeId"));
                if (node == null) continue;
                double start = node.getDouble("sourceTimeSeconds");
                double duration = node.getDouble("durationSeconds");
                switch (event.optString("operation")) {
                    case "story_enter" -> event.put("startSeconds", start - event.getDouble("durationSeconds"));
                    case "story_exit" -> event.put("startSeconds", start + duration + .24
                            + node.getJSONObject("data").optInt("directorPauseAfterMs") / 1000.0);
                    case "story_handheld" -> event.put("startSeconds", start);
                    default -> event.put("startSeconds", start).put("durationSeconds",
                            data.optBoolean("directorReaction") ? Math.min(duration, 1.6) : duration);
                }
            }
        }
        result.generation().getJSONObject("timing").put("durationSeconds",
                nodes.getJSONObject(nodes.length() - 1).getDouble("sourceTimeSeconds"));
        return audio;
    }

    private static Map<Line, Voice> prepareEncounter(PhoneClient phone, Map<String, Line> lines, File cacheDir,
                                                     AgentHttp.Control control, long deadline) throws InterruptedException {
        control.check();
        var jobs = new LinkedHashMap<Line, Future<Voice>>();
        for (Line line : lines.values()) jobs.computeIfAbsent(line,
                work -> ENCOUNTER_SPEECH.submit(() -> synthesize(phone, work, cacheDir, control, deadline)));
        var prepared = new HashMap<Line, Voice>();
        try {
            for (var job : jobs.entrySet()) {
                control.check();
                long remaining = Math.max(0, deadline - android.os.SystemClock.elapsedRealtime());
                try {
                    Voice voice = job.getValue().get(remaining, TimeUnit.MILLISECONDS);
                    if (voice != null) prepared.put(job.getKey(), voice);
                } catch (TimeoutException timeout) {
                    job.getKey().report("TTS_FAILED", " reason=deadline");
                } catch (ExecutionException failure) {
                    control.check();
                    job.getKey().report("TTS_FAILED", " reason=worker");
                }
            }
        } finally {
            for (var job : jobs.values()) if (!job.isDone()) job.cancel(true);
        }
        return prepared;
    }

    private static Voice synthesize(PhoneClient phone, Line line, File cacheDir, AgentHttp.Control control, long deadline) {
        return synthesize(phone, line, cacheDir, control, deadline, null, null);
    }

    private static Voice synthesize(PhoneClient phone, Line line, File cacheDir, AgentHttp.Control control,
                                    long deadline, JSONObject metrics, java.util.function.Consumer<WavTiming> timing) {
        String stage = "configuration";
        SpeechTransportPolicy.Profile transportProfile = null;
        long transportStarted = -1;
        long[] firstData = {-1};
        try {
            control.check();
            if (deadline != 0 && android.os.SystemClock.elapsedRealtime() >= deadline) {
                line.report("TTS_SKIPPED", " reason=deadline_before_request");
                return null;
            }
            var request = phone.storySpeechRequest(line.speaker(), line.text(), line.language(), line.emotion(), line.intensity());
            var profile = new JSONObject().put("provider", request.provider()).put("model", request.model())
                    .put("voice", request.voice()).put("language", line.language()).put("configVersion", request.configVersion());
            if (metrics != null) {
                metrics.put("ttsProfile", profile);
                metrics.put("ttsStartedMs", android.os.SystemClock.elapsedRealtime() - metrics.getLong("requestStart"));
            }
            String cacheKey = deadline != 0 && phone.encounterSpeechCacheEnabled() ? EncounterSpeechCache.key(
                    request, line.speaker(), line.language(), line.emotion(), line.intensity()) : null;
            byte[] cached = cacheKey == null ? null : EncounterSpeechCache.read(cacheDir, cacheKey);
            if (metrics != null) metrics.put("speechCache", cacheKey == null ? "disabled" : cached == null ? "miss" : "hit");
            if (cached != null) {
                line.report("TTS_CACHE_HIT", " profile=" + profile);
                return new Voice(StoryPackageValidation.generatedVoice(cached), cached);
            }
            stage = "provider";
            line.report("TTS_REQUESTED", " profile=" + profile);
            if (metrics != null) transportProfile = profile(request, line);
            transportStarted = android.os.SystemClock.elapsedRealtime();
            long requestedAt = transportStarted;
            byte[] wav = phone.synthesizeSpeech(request, control, deadline, () -> {
                firstData[0] = android.os.SystemClock.elapsedRealtime() - requestedAt;
                if (metrics != null && metrics.has("requestStart")) try {
                    metrics.put("ttsFirstByteMs", android.os.SystemClock.elapsedRealtime() - metrics.getLong("requestStart"));
                } catch (org.json.JSONException error) {
                    throw new IllegalStateException(error);
                }
            });
            stage = "wav_validation";
            wav = finishStreamedWave(wav, cacheDir);
            var reference = StoryPackageValidation.generatedVoice(wav);
            if (metrics != null) {
                metrics.put("ttsWavReadyMs", android.os.SystemClock.elapsedRealtime() - metrics.getLong("requestStart"));
                metrics.put("ttsWaveBytes", wav.length);
                metrics.put("ttsWaveSeconds", reference.getDouble("durationSeconds"));
                long now = android.os.SystemClock.elapsedRealtime();
                if (timing != null) timing.accept(new WavTiming(transportProfile, transportStarted, firstData[0],
                        now - transportStarted));
            }
            line.report("TTS_COMPLETED", " bytes=" + wav.length + " profile=" + profile);
            if (cacheKey != null) EncounterSpeechCache.store(cacheDir, cacheKey, wav);
            return new Voice(reference, wav);
        } catch (Exception failure) {
            try {
                control.check();
            } catch (CancellationException cancelled) {
                line.report("TTS_CANCELLED", " stage=" + stage);
                throw cancelled;
            }
            if (Thread.currentThread().isInterrupted()) {
                line.report("TTS_CANCELLED", " stage=" + stage);
                return null;
            }
            if (transportProfile != null) {
                long now = android.os.SystemClock.elapsedRealtime();
                TRANSPORT.record(transportProfile, SpeechTransportPolicy.Mode.WAV,
                        new SpeechTransportPolicy.Sample(now, firstData[0], -1, -1, -1, 0, true));
            }
            if (stage.equals("configuration") && failure instanceof B6Client.Failure provider) {
                String reason = switch (provider.code) {
                    case "voice_unavailable", "speech_language_unsupported" -> provider.code;
                    case "speech_text_unavailable" -> "speech_text_invalid";
                    default -> "provider_configuration_unavailable";
                };
                line.report("TTS_SKIPPED", " reason=" + reason);
                return null;
            }
            String detail = failure instanceof B6Client.Failure provider
                    ? "http_" + provider.status : failure.getClass().getSimpleName();
            line.report("TTS_FAILED", " stage=" + stage + " reason=" + detail);
            android.util.Log.w("CampusB7", "STORY_SPEECH_UNAVAILABLE " + detail);
            return null;
        }
    }

    private static byte[] finishStreamedWave(byte[] wav, File cacheDir) throws IOException {
        var path = Files.createTempFile(cacheDir.toPath(), "story-voice-", ".wav");
        try {
            Files.write(path, wav);
            VoiceNoteWav.finishStreamedHeader(path.toFile());
            return Files.readAllBytes(path);
        } finally {
            Files.deleteIfExists(path);
        }
    }

    private StorySpeech() {}
}
