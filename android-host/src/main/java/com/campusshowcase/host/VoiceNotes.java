package com.campusshowcase.host;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Foreground voice notes. Public controls and listener callbacks use the main thread. */
public final class VoiceNotes implements AutoCloseable {
    public interface Listener {
        /** The caller owns the delivered WAV. An empty review can have no WAV. */
        void onReady(String text, String path, long durationMs);
        void onError(String message);
        default void onStatus(String message) {}
        default void onPlaybackStopped() {}
    }

    private static final AudioAttributes SPEECH = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService capture = Executors.newSingleThreadExecutor();
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final AudioManager audio;
    private AudioFocusRequest focus;
    private int focusGeneration;
    private MediaPlayer player;
    private Note current;
    private boolean closed;

    private static final class Note {
        volatile boolean finished, cancelled;
        volatile float level;
        final AsrConfig config;
        final AsrTextNormalizer normalizer;
        AsrDiagnostics diagnostics;

        Note(AsrConfig config, AsrTextNormalizer normalizer) {
            this.config = config;
            this.normalizer = normalizer;
        }
    }

    public VoiceNotes(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        audio = context.getSystemService(AudioManager.class);
    }

    /** Called after RECORD_AUDIO is granted. True means capture was queued. */
    public boolean start() {
        return start(AsrVocabularyProvider.from(context, "", "", ""));
    }

    boolean start(AsrTextNormalizer normalizer) {
        if (closed || current != null) return false;
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            listener.onError(context.getString(R.string.shell_mic_permission));
            return false;
        }
        stopPlayback();
        if (!takeFocus()) return false;
        var note = new Note(AsrConfig.load(context), normalizer);
        current = note;
        capture.execute(() -> record(note));
        return true;
    }

    float level() { return current == null ? 0 : current.level; }

    /** Finalize the clip now, including when the gesture enters review before pointer release. */
    void finishCapture() {
        if (current != null) current.finished = true;
    }

    /** Discard either a recording or a pending transcription. */
    public void cancel() {
        if (current == null) return;
        current.cancelled = true;
        current = null;
        dropFocus();
    }

    private void record(Note note) {
        if (note.cancelled) return;
        note.diagnostics = new AsrDiagnostics(context, "voice_note", note.config);
        File temp = null;
        try {
            temp = File.createTempFile("voice-", ".wav", context.getCacheDir());
            long duration;
            try (var wav = new VoiceNoteWav(temp)) {
                if (!note.finished && !note.cancelled) capturePcm(note, wav);
                note.diagnostics.captureEnded();
                duration = wav.finish();
            }
            File recorded = temp;
            main.post(() -> recorded(note, recorded, duration));
        } catch (IOException | RuntimeException e) {
            if (temp != null) temp.delete();
            note.diagnostics.error("capture", e);
            main.post(() -> fail(note, context.getString(R.string.shell_recording_failed, e.getMessage())));
        } finally {
            note.diagnostics.close();
        }
    }

    private void capturePcm(Note note, VoiceNoteWav wav) throws IOException {
        AudioRecord mic = CallAsr.openMic(context, MediaRecorder.AudioSource.MIC);
        try {
            note.diagnostics.recorder(mic, false);
            short[] frame = new short[CallAsr.WINDOW];
            int tail = mic.getBufferSizeInFrames();
            while (!note.cancelled && (!note.finished || tail > 0)) {
                boolean draining = note.finished;
                int count = mic.read(frame, 0, draining ? Math.min(tail, frame.length) : frame.length,
                        AudioRecord.READ_NON_BLOCKING);
                if (count < 0) throw new IOException(context.getString(R.string.shell_mic_read_error, count));
                if (count == 0) {
                    if (note.finished) break;
                    SystemClock.sleep(5);
                } else {
                    if (draining) tail -= count;
                    note.diagnostics.read(mic, count);
                    note.diagnostics.pcm(frame, null, count);
                    wav.append(frame, count);
                    int peak = 0;
                    for (int i = 0; i < count; i++) peak = Math.max(peak, Math.abs((int) frame[i]));
                    note.level = Math.max(note.level * .75f, Math.min(1f, peak / 8000f));
                }
            }
        } finally {
            mic.release();
        }
    }

    private void recorded(Note note, File temp, long duration) {
        if (current != note) { temp.delete(); return; }
        dropFocus();
        if (duration == 0) {
            temp.delete();
            current = null;
            listener.onReady("", null, 0);
            return;
        }
        decoder.execute(() -> decode(note, temp, duration));
    }

    private void decode(Note note, File temp, long duration) {
        try {
            if (note.cancelled) { temp.delete(); return; }
            AsrModel model = null;
            try {
                model = AsrModel.prepare(context, progress -> {
                    if (progress == 0) main.post(() -> {
                        if (current == note) listener.onStatus(context.getString(R.string.asr_model_preparing_note));
                    });
                });
            } catch (IOException unavailable) {
                note.diagnostics.error("model_download", unavailable);
                main.post(() -> {
                    if (current == note) listener.onStatus(context.getString(R.string.asr_model_note_unavailable));
                });
            }
            String text = model == null || note.cancelled ? "" : transcribe(note, temp, model);
            main.post(() -> {
                if (current != note) { temp.delete(); return; }
                File folder = new File(context.getFilesDir(), "voice-notes");
                File saved = new File(folder, temp.getName());
                if ((!folder.isDirectory() && !folder.mkdirs()) || !temp.renameTo(saved)) {
                    temp.delete();
                    fail(note, context.getString(R.string.shell_recording_save_failed));
                    return;
                }
                current = null;
                listener.onReady(text, saved.getAbsolutePath(), duration);
            });
        } catch (IOException | RuntimeException | LinkageError e) {
            temp.delete();
            note.diagnostics.error("transcribe", e);
            main.post(() -> fail(note, context.getString(R.string.shell_voice_recognition_failed, e.getMessage())));
        }
    }

    private String transcribe(Note note, File temp, AsrModel model) throws IOException {
        try (var segments = new AsrSegments(context.getAssets(), note.config, false);
             var input = new DataInputStream(new BufferedInputStream(new FileInputStream(temp)))) {
            input.readFully(new byte[VoiceNoteWav.HEADER]);
            long remaining = temp.length() - VoiceNoteWav.HEADER;
            byte[] bytes = new byte[CallAsr.WINDOW * 2];
            float[] frame = new float[CallAsr.WINDOW];
            StringBuilder text = new StringBuilder();
            OfflineRecognizer[] engine = {null};
            java.util.function.Consumer<AsrSegments.Segment> decode = segment -> {
                if (note.cancelled) return;
                if (engine[0] == null) engine[0] = CallAsr.recognizer(model, note.config.language());
                long start = SystemClock.elapsedRealtime();
                String part = "";
                String error = "";
                try {
                    var raw = CallAsr.transcribe(engine[0], segment.samples());
                    part = note.normalizer.result(raw, segment, SystemClock.elapsedRealtime() - start).correctedText();
                    AsrTextNormalizer.append(text, part);
                } catch (RuntimeException | LinkageError failure) {
                    error = failure.getClass().getSimpleName();
                    throw failure;
                } finally {
                    note.diagnostics.segment(segment, start, SystemClock.elapsedRealtime(),
                            part.codePointCount(0, part.length()), 1, error);
                }
            };
            try {
                while (remaining > 0 && !note.cancelled) {
                    int count = (int) Math.min(remaining, bytes.length);
                    input.readFully(bytes, 0, count);
                    for (int i = 0; i < count / 2; i++)
                        frame[i] = ((bytes[2 * i] & 255) | bytes[2 * i + 1] << 8) / 32768f;
                    remaining -= count;
                    segments.accept(frame, count / 2, decode);
                }
                if (!note.cancelled) segments.finish(decode);
            } finally {
                if (engine[0] != null) engine[0].release();
            }
            return text.toString();
        }
    }

    private void fail(Note note, String message) {
        if (current != note) return;
        cancel();
        listener.onError(message);
    }

    private boolean takeFocus() {
        int generation = ++focusGeneration;
        var request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(SPEECH).setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(change -> {
                    if (change >= 0 || focusGeneration != generation) return;
                    if (current != null) fail(current, context.getString(R.string.shell_recording_interrupted));
                    else stopPlayback();
                }, main).build();
        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            listener.onError(context.getString(R.string.shell_audio_focus_unavailable));
            return false;
        }
        focus = request;
        return true;
    }

    private void dropFocus() {
        focusGeneration++;
        if (focus != null) audio.abandonAudioFocusRequest(focus);
        focus = null;
    }

    public void play(String path) {
        if (closed || current != null) return;
        stopPlayback();
        if (!takeFocus()) return;
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(SPEECH);
            player.setOnPreparedListener(ready -> {
                if (player == ready) {
                    try { ready.start(); }
                    catch (IllegalStateException e) { playbackFailed(); }
                }
            });
            player.setOnCompletionListener(done -> { if (player == done) stopPlayback(); });
            player.setOnErrorListener((failed, what, extra) -> {
                if (player == failed) playbackFailed();
                return true;
            });
            player.setDataSource(path);
            player.prepareAsync();
        } catch (IOException | RuntimeException e) {
            playbackFailed();
        }
    }

    private void playbackFailed() {
        if (player == null) dropFocus();
        else stopPlayback();
        listener.onError(context.getString(R.string.shell_voice_playback_failed));
    }

    public void stopPlayback() {
        if (player == null) return;
        player.release();
        player = null;
        dropFocus();
        listener.onPlaybackStopped();
    }

    public void onStop() {
        cancel();
        stopPlayback();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        onStop();
        capture.shutdown();
        decoder.shutdown();
    }
}
