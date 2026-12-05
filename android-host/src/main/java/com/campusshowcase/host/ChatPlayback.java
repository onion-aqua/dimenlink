package com.campusshowcase.host;

import android.media.AudioAttributes;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/** Native playback for a single bubble, including replies split across TTS jobs. */
final class ChatPlayback {
    record Clip(File file, int durationMs, boolean temporary) {
        static Clip inspect(File file, boolean temporary) throws Exception {
            if (temporary) VoiceNoteWav.finishStreamedHeader(file);
            var info = new MediaMetadataRetriever();
            try {
                info.setDataSource(file.getAbsolutePath());
                int duration = Integer.parseInt(info.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
                if (duration <= 0) throw new java.io.IOException("Audio duration unavailable");
                return new Clip(file, duration, temporary);
            } finally { info.release(); }
        }

        void discard() { if (temporary) file.delete(); }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final BiConsumer<String, Float> progress;
    private final Runnable failed;
    private final List<Clip> clips = new ArrayList<>();
    private String bubble = "";
    private MediaPlayer player;
    private int index, totalMs, offsetMs, startMs, expected;
    private boolean prepared, scrubbing, seeking;

    ChatPlayback(BiConsumer<String, Float> progress, Runnable failed) {
        this.progress = progress;
        this.failed = failed;
    }

    void play(String key, List<Clip> items) {
        play(key, items, items.size());
    }

    void play(String key, List<Clip> items, int expectedClips) {
        stop();
        clips.addAll(items);
        expected = expectedClips;
        bubble = key;
        for (Clip clip : items) totalMs += clip.durationMs();
        progress.accept(bubble, 0f);
        open(0, 0, 0);
    }

    void append(String key, Clip clip) {
        if (!key.equals(bubble)) {
            clip.discard();
            return;
        }
        int offset = totalMs;
        clips.add(clip);
        totalMs += clip.durationMs();
        if (player == null) open(clips.size() - 1, offset, 0);
    }

    void finishLoading(String key) {
        if (!key.equals(bubble)) return;
        expected = clips.size();
        if (player == null) stop();
    }

    private void open(int part, int offset, int position) {
        release();
        index = part;
        offsetMs = offset;
        startMs = position;
        try {
            var next = new MediaPlayer();
            player = next;
            next.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            next.setDataSource(clips.get(part).file().getAbsolutePath());
            next.setOnPreparedListener(ready -> {
                if (player != ready) return;
                prepared = true;
                if (startMs > 0) seekPrepared(startMs);
                else resume();
            });
            next.setOnSeekCompleteListener(ready -> {
                if (player != ready) return;
                seeking = false;
                resume();
            });
            next.setOnCompletionListener(ended -> {
                if (player != ended) return;
                if (part + 1 < clips.size()) {
                    open(part + 1, offset + clips.get(part).durationMs(), 0);
                } else if (clips.size() < expected) {
                    release();
                } else stop();
            });
            next.setOnErrorListener((error, what, extra) -> {
                if (player == error) fail();
                return true;
            });
            next.prepareAsync();
        } catch (Exception error) { fail(); }
    }

    boolean beginSeek(String key) {
        if (!key.equals(bubble) || player == null) return false;
        scrubbing = true;
        main.removeCallbacks(tick);
        if (prepared && player.isPlaying()) player.pause();
        return true;
    }

    boolean restart(String key) {
        if (!key.equals(bubble) || clips.isEmpty()) return false;
        if (player == null) {
            progress.accept(bubble, 0f);
            open(0, 0, 0);
        } else seek(key, 0f);
        return true;
    }

    void cancelSeek(String key) {
        if (!key.equals(bubble) || !scrubbing) return;
        scrubbing = false;
        resume();
    }

    void seek(String key, float fraction) {
        if (!key.equals(bubble) || player == null || totalMs <= 0) return;
        scrubbing = false;
        int position = Math.max(0, Math.round(totalMs * fraction));
        if (position >= totalMs) {
            stop();
            return;
        }
        int part = 0, offset = 0;
        while (part + 1 < clips.size() && position >= offset + clips.get(part).durationMs()) {
            offset += clips.get(part++).durationMs();
        }
        int local = position - offset;
        progress.accept(bubble, position / (float) totalMs);
        if (part != index) open(part, offset, local);
        else if (prepared) seekPrepared(local);
        else startMs = local;
    }

    private void seekPrepared(int position) {
        seeking = true;
        player.seekTo(position, MediaPlayer.SEEK_CLOSEST);
    }

    private void resume() {
        if (!prepared || scrubbing || seeking) return;
        player.start();
        main.removeCallbacks(tick);
        tick.run();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (player == null || !prepared || scrubbing || seeking || totalMs <= 0) return;
            progress.accept(bubble, Math.min(1f, (offsetMs + player.getCurrentPosition()) / (float) totalMs));
            main.postDelayed(this, 60);
        }
    };

    private void release() {
        main.removeCallbacks(tick);
        if (player != null) player.release();
        player = null;
        prepared = false;
        seeking = false;
    }

    void stop() {
        release();
        scrubbing = false;
        if (!bubble.isEmpty()) progress.accept("", 0f);
        bubble = "";
        totalMs = 0;
        expected = 0;
        for (Clip clip : clips) clip.discard();
        clips.clear();
    }

    private void fail() {
        stop();
        failed.run();
    }
}
