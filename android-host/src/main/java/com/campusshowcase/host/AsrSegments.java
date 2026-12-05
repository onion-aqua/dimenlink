package com.campusshowcase.host;

import android.content.res.AssetManager;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;
import java.util.Arrays;
import java.util.function.Consumer;

final class AsrSegments implements AutoCloseable {
    record Segment(int id, float[] samples, int vadStart, int vadEnd, int silence, int padding, long capturedAt) {}

    private final Vad vad;
    private final float[] history;
    private final int pre, post;
    private final boolean call;
    private int frames, deliveredEnd, nextId;
    private boolean flushed;

    AsrSegments(AssetManager assets, AsrConfig config, boolean call) {
        this.call = call;
        var vadConfig = new VadModelConfig();
        var silero = vadConfig.getSileroVadModelConfig();
        silero.setModel(CallAsr.MODELS + "silero_vad.onnx");
        silero.setWindowSize(AsrConfig.WINDOW);
        silero.setThreshold(config.vadThreshold());
        silero.setMinSpeechDuration(config.minSpeechDurationMs() / 1000f);
        silero.setMinSilenceDuration(config.silence(call) / 1000f);
        silero.setMaxSpeechDuration(config.maxSpeechDurationMs() / 1000f);
        vad = new Vad(assets, vadConfig);
        // Silero already rolls back by minSpeechDuration plus two windows.
        pre = Math.max(0, AsrConfig.samples(config.preSpeechPaddingMs())
                - AsrConfig.samples(config.minSpeechDurationMs()) - 2 * AsrConfig.WINDOW);
        post = AsrConfig.samples(config.postSpeechPaddingMs());
        int windowMs = config.silence(call) + config.postSpeechPaddingMs();
        if (pre > 0) windowMs += config.maxSpeechDurationMs() + config.preSpeechPaddingMs();
        history = new float[AsrConfig.samples(windowMs) + 2 * AsrConfig.WINDOW];
    }

    boolean speaking() { return vad.isSpeechDetected(); }

    void accept(float[] waveform, int count, Consumer<Segment> sink) {
        for (int i = 0; i < count; i++) history[(frames + i) % history.length] = waveform[i];
        frames += count;
        if (count < waveform.length) Arrays.fill(waveform, count, waveform.length, 0f);
        vad.acceptWaveform(waveform);
        drain(sink);
    }

    void finish(Consumer<Segment> sink) {
        if (flushed) return;
        flushed = true;
        vad.flush();
        drain(sink);
    }

    private void drain(Consumer<Segment> sink) {
        while (!vad.empty()) {
            var nativeSegment = vad.front();
            vad.pop();
            float[] speech = nativeSegment.getSamples();
            int vadStart = nativeSegment.getStart();
            // A final partial window is zero-filled for Silero. Only recorded samples reach ASR.
            int vadEnd = Math.min(frames, vadStart + speech.length);
            int availableStart = Math.max(0, frames - history.length);
            int start = Math.max(deliveredEnd, vadStart - pre);
            if (start < vadStart) start = Math.max(start, Math.min(availableStart, vadStart));
            int end = Math.max(vadEnd, Math.min(frames, vadEnd + post));
            if (start >= end || vadEnd <= deliveredEnd) continue;
            float[] audio = new float[end - start];
            for (int i = start; i < end; i++) {
                audio[i - start] = i >= vadStart && i < vadEnd ? speech[i - vadStart] : history[i % history.length];
            }
            int padding = Math.max(0, vadStart - start) + end - vadEnd;
            deliveredEnd = end;
            long observedAt = android.os.SystemClock.elapsedRealtime();
            if (call) observedAt -= AsrConfig.duration(frames - vadEnd);
            sink.accept(new Segment(++nextId, audio, vadStart, vadEnd, frames - vadEnd, padding, observedAt));
        }
    }

    @Override public void close() { vad.release(); }
}
