package com.campusshowcase.host;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.Handler;
import android.os.Process;
import android.os.SystemClock;

import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

final class CallAsr {
    static final int RATE = AsrConfig.RATE;
    static final int WINDOW = AsrConfig.WINDOW;
    static final String MODELS = "call-asr/";
    private final ExecutorService capture = Executors.newSingleThreadExecutor();
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final AtomicInteger pending = new AtomicInteger();
    private final AssetManager assets;
    private final Context context;
    private final AsrConfig config;
    private final AsrTextNormalizer normalizer;
    private final Handler main;
    private final CallAudio.Listener listener;
    private final CallEcho echo;
    private final Runnable speechStarted;
    private volatile int generation;
    private boolean listening;
    private OfflineRecognizer recognizer;

    CallAsr(Context context, Handler main, CallAudio.Listener listener, CallEcho echo,
            Runnable speechStarted, AsrTextNormalizer normalizer) {
        this.context = context;
        assets = context.getAssets();
        config = AsrConfig.load(context);
        this.normalizer = normalizer;
        this.main = main;
        this.listener = listener;
        this.echo = echo;
        this.speechStarted = speechStarted;
    }

    static OfflineRecognizer recognizer(AsrModel source, String language) {
        OfflineRecognizerConfig config = new OfflineRecognizerConfig();
        OfflineModelConfig model = config.getModelConfig();
        model.setTokens(source.tokens());
        model.setNumThreads(2);
        model.getSenseVoice().setModel(source.model());
        model.getSenseVoice().setLanguage(language);
        model.getSenseVoice().setUseInverseTextNormalization(true);
        return new OfflineRecognizer(source.assets(), config);
    }

    static String transcribe(OfflineRecognizer engine, float[] samples) {
        OfflineStream stream = engine.createStream();
        try {
            stream.acceptWaveform(samples, RATE);
            engine.decode(stream);
            return engine.getResult(stream).getText();
        } finally {
            stream.release();
        }
    }

    // Control methods and listener delivery run on the main looper.
    void start() {
        if (listening) return;
        listening = true;
        int session = ++generation;
        decoder.execute(() -> {
            if (session != generation) return;
            try {
                if (recognizer == null) {
                    AsrModel model = AsrModel.prepare(context, progress -> {
                        if (progress % 5 == 0) deliver(session, () ->
                                listener.status(context.getString(R.string.asr_model_downloading, progress)));
                    });
                    if (session != generation) return;
                    recognizer = recognizer(model, config.language());
                }
                deliver(session, () -> capture.execute(() -> record(session)));
            } catch (IOException | RuntimeException | LinkageError error) {
                android.util.Log.w(AsrDiagnostics.TAG, "Unable to prepare local recognition", error);
                deliver(session, () -> {
                    stop();
                    listener.asrUnavailable(context.getString(R.string.asr_model_unavailable));
                });
            }
        });
        listener.status("正在准备本地语音识别");
    }

    void stop() {
        if (!listening) return;
        listening = false;
        generation++;
    }

    void close() {
        listening = false;
        generation++;
        // The recorder can enqueue its last segment until its read loop exits.
        capture.execute(() -> {
            decoder.execute(() -> {
                if (recognizer != null) recognizer.release();
                recognizer = null;
            });
            decoder.shutdown();
        });
        capture.shutdown();
    }

    private void deliver(int session, Runnable action) {
        main.post(() -> {
            if (session == generation) action.run();
        });
    }

    private void record(int session) {
        if (session != generation) return;
        AudioRecord mic = null;
        AcousticEchoCanceler aec = null;
        var diagnostics = new AsrDiagnostics(context, "call", config);
        try (var segments = new AsrSegments(assets, config, true)) {
            if (session != generation) return;
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            try {
                mic = openMic(context, MediaRecorder.AudioSource.VOICE_COMMUNICATION);
            } catch (IllegalArgumentException | IllegalStateException unavailable) {
                mic = openMic(context, MediaRecorder.AudioSource.MIC);
            }
            if (AcousticEchoCanceler.isAvailable()) {
                try {
                    aec = AcousticEchoCanceler.create(mic.getAudioSessionId());
                    if (aec != null && !aec.getEnabled()) aec.setEnabled(true);
                } catch (RuntimeException ignored) {
                    // Some audio HALs advertise an effect they cannot attach to this session.
                }
            }
            if (session != generation) return;
            diagnostics.recorder(mic, aec != null && aec.getEnabled());
            deliver(session, () -> listener.status("正在倾听"));
            listen(session, mic, segments, diagnostics);
        } catch (RuntimeException | LinkageError error) {
            diagnostics.error("capture", error);
            deliver(session, () -> {
                stop();
                listener.status("本地收音或识别失败：" + error.getMessage());
            });
        } finally {
            if (aec != null) aec.release();
            if (mic != null) mic.release();
            diagnostics.close();
        }
    }

    static AudioRecord openMic(Context context, int source) {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("未授予麦克风权限");
        int minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) throw new IllegalStateException("设备不支持 16 kHz 单声道录音");
        int buffer = Math.max(minimum, WINDOW * 8);
        AudioRecord mic = new AudioRecord(source, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, buffer);
        try {
            if (mic.getSampleRate() != RATE || mic.getChannelCount() != 1
                    || mic.getAudioFormat() != AudioFormat.ENCODING_PCM_16BIT)
                throw new IllegalStateException("录音通道未提供 16 kHz 单声道 PCM16");
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING)
                throw new IllegalStateException("麦克风录音未启动");
            return mic;
        } catch (RuntimeException error) {
            mic.release();
            throw error;
        }
    }

    private void listen(int session, AudioRecord mic, AsrSegments segments, AsrDiagnostics diagnostics) {
        short[] pcm = new short[WINDOW];
        float[] frame = new float[WINDOW];
        int offset = 0;
        boolean speaking = false;
        java.util.function.Consumer<AsrSegments.Segment> submit = segment -> queueSegment(session, segment, diagnostics);
        while (generation == session) {
            int count = mic.read(pcm, offset, WINDOW - offset, AudioRecord.READ_NON_BLOCKING);
            if (count < 0) throw new IllegalStateException("麦克风读取错误 " + count);
            if (count > 0) diagnostics.read(mic, count);
            offset += count;
            if (offset < WINDOW) {
                if (count == 0) SystemClock.sleep(5);
                continue;
            }
            offset = 0;
            for (int i = 0; i < WINDOW; i++) frame[i] = pcm[i] / 32768f;
            echo.filter(frame, SystemClock.elapsedRealtime());
            diagnostics.pcm(pcm, frame, WINDOW);
            segments.accept(frame, WINDOW, submit);
            boolean detected = segments.speaking();
            if (detected && !speaking) deliver(session, speechStarted);
            speaking = detected;
        }
    }

    private void queueSegment(int session, AsrSegments.Segment segment, AsrDiagnostics diagnostics) {
        int depth = pending.incrementAndGet();
        if (depth == 5) deliver(session, () -> listener.status("本地识别正在处理积压语音"));
        decoder.execute(() -> {
            long started = SystemClock.elapsedRealtime();
            int textLength = 0;
            String detail = "";
            try {
                if (session != generation) return;
                started = SystemClock.elapsedRealtime();
                String raw = transcribe(recognizer, segment.samples());
                var result = normalizer.result(raw, segment, SystemClock.elapsedRealtime() - started);
                String text = result.correctedText();
                textLength = text.codePointCount(0, text.length());
                if (!text.isEmpty()) deliver(session, () -> listener.heard(text));
            } catch (RuntimeException | LinkageError error) {
                detail = error.getClass().getSimpleName();
                deliver(session, () -> listener.status("语音转写失败：" + error.getMessage()));
            } finally {
                pending.decrementAndGet();
                if (session == generation)
                    diagnostics.segment(segment, started, SystemClock.elapsedRealtime(), textLength, depth, detail);
            }
        });
    }
}
