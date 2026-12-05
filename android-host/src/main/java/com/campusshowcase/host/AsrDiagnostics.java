package com.campusshowcase.host;

import android.content.Context;
import android.media.AudioRecord;
import android.media.AudioTimestamp;
import android.os.SystemClock;
import android.util.Log;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.UUID;

final class AsrDiagnostics implements AutoCloseable {
    static final String TAG = "LocalAsr";
    final String sessionId = UUID.randomUUID().toString();
    private final String mode;
    private final AudioTimestamp timestamp = new AudioTimestamp();
    private BufferedOutputStream rawFile, processedFile;
    private long captureSamples, lastTimestampCheck, timestampOffset = Long.MIN_VALUE;
    private volatile boolean frameGap;
    private int sampleRate = AsrConfig.RATE;
    private long captureEnded;

    AsrDiagnostics(Context context, String mode, AsrConfig config) {
        this.mode = mode;
        if (!config.savePcm()) return;
        File directory = new File(context.getFilesDir(), "asr-diagnostics");
        try {
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("mkdir");
            rawFile = new BufferedOutputStream(new FileOutputStream(new File(directory, mode + "-raw.pcm")));
            processedFile = new BufferedOutputStream(new FileOutputStream(new File(directory, mode + "-processed.pcm")));
        } catch (IOException failure) {
            close();
            error("pcm_open", failure);
        }
    }

    void recorder(AudioRecord mic, boolean aec) {
        sampleRate = mic.getSampleRate();
        var active = android.os.Build.VERSION.SDK_INT >= 29 ? mic.getActiveRecordingConfiguration() : null;
        int deviceRate = active == null ? 0 : active.getFormat().getSampleRate();
        StringBuilder effects = new StringBuilder();
        if (active != null && android.os.Build.VERSION.SDK_INT >= 29) {
            for (var effect : active.getEffects()) effects.append(effect.type).append(',');
        }
        Log.i(TAG, "sessionId=" + sessionId + " mode=" + mode + " sampleRate=" + sampleRate
                + " deviceRate=" + deviceRate + " channels=" + mic.getChannelCount()
                + " format=" + mic.getAudioFormat() + " source=" + mic.getAudioSource()
                + " aec=" + aec + " effects=" + effects);
    }

    void read(AudioRecord mic, int count) {
        captureSamples += count;
        long now = SystemClock.elapsedRealtime();
        if (now - lastTimestampCheck < 250) return;
        lastTimestampCheck = now;
        if (mic.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC) != AudioRecord.SUCCESS) return;
        long difference = timestamp.framePosition - captureSamples;
        if (timestampOffset == Long.MIN_VALUE) timestampOffset = difference;
        else if (difference - timestampOffset > mic.getBufferSizeInFrames()) frameGap = true;
    }

    void pcm(short[] raw, float[] processed, int count) {
        if (rawFile == null || captureSamples > AsrConfig.RATE * 300L) return;
        try {
            for (int i = 0; i < count; i++) {
                int clean = processed == null ? raw[i] : Math.max(Short.MIN_VALUE,
                        Math.min(Short.MAX_VALUE, Math.round(processed[i] * 32768)));
                writeSample(rawFile, raw[i]);
                writeSample(processedFile, clean);
            }
        } catch (IOException failure) {
            close();
            error("pcm_write", failure);
        }
    }

    private static void writeSample(BufferedOutputStream file, int value) throws IOException {
        file.write(value & 255);
        file.write(value >>> 8 & 255);
    }

    void captureEnded() { captureEnded = SystemClock.elapsedRealtime(); }

    void segment(AsrSegments.Segment segment, long asrStart, long asrEnd, int textLength, int queue, String error) {
        float[] samples = segment.samples();
        float peak = 0;
        double squares = 0;
        int silence = 0, clipped = 0;
        for (float sample : samples) {
            float magnitude = Math.abs(sample);
            squares += magnitude * magnitude;
            peak = Math.max(peak, magnitude);
            if (magnitude < .0032f) silence++;
            if (magnitude >= .9999f) clipped++;
        }
        long duration = AsrConfig.duration(samples.length), inference = asrEnd - asrStart;
        Log.i(TAG, String.format(Locale.ROOT,
                "sessionId=%s segmentId=%d mode=%s sampleRate=%d sampleCount=%d durationMs=%d vadStart=%d vadEnd=%d "
                + "silenceDuration=%d paddingDuration=%d asrStart=%d asrEnd=%d inferenceMs=%d finalDelayMs=%d "
                + "textLength=%d rms=%.5f peak=%.5f silenceRatio=%.4f clipRatio=%.4f rtf=%.4f queue=%d frameGapSuspected=%b error=%s",
                sessionId, segment.id(), mode, sampleRate, samples.length, duration, segment.vadStart(), segment.vadEnd(),
                AsrConfig.duration(segment.silence()), AsrConfig.duration(segment.padding()), asrStart, asrEnd,
                inference, asrEnd - (captureEnded == 0 ? segment.capturedAt() : captureEnded),
                textLength, Math.sqrt(squares / samples.length), peak,
                (double) silence / samples.length, (double) clipped / samples.length, inference / Math.max(1d, duration),
                queue, frameGap, error));
    }

    void error(String stage, Throwable failure) {
        Log.w(TAG, "sessionId=" + sessionId + " mode=" + mode + " stage=" + stage
                + " error=" + failure.getClass().getSimpleName());
    }

    @Override public void close() {
        for (BufferedOutputStream file : new BufferedOutputStream[]{rawFile, processedFile}) {
            if (file != null) try { file.close(); } catch (IOException error) { error("pcm_close", error); }
        }
        rawFile = processedFile = null;
    }
}
