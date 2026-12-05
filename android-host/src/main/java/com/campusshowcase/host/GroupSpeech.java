package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

final class GroupSpeech {
    static final List<String> LANGUAGES = List.of("zh-CN", "en", "ja");
    static final int[] LANGUAGE_LABELS = {
            R.string.shell_language_zh, R.string.shell_language_en, R.string.shell_language_ja
    };

    private final Context context;
    private final GroupChats engine;
    private final GroupChats.Group group;
    private final Consumer<String> notice;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<GroupChats.Message> pending = new ArrayDeque<>();
    private final LinkedHashMap<String, ChatPlayback.Clip> clips = new LinkedHashMap<>();
    private final ChatPlayback playback;
    private AgentHttp.Control request;
    private String current = "";
    PhoneClient client;

    GroupSpeech(Context context, GroupChats engine, GroupChats.Group group, Consumer<String> notice,
                BiConsumer<String, Float> progress) {
        this.context = context;
        this.engine = engine;
        this.group = group;
        this.notice = notice;
        playback = new ChatPlayback((id, position) -> {
            progress.accept(id, position);
            if (id.isEmpty()) {
                current = "";
                main.post(this::next);
            }
        }, () -> notice.accept(context.getString(R.string.host_ui_playback_error)));
    }

    private static SharedPreferences settings(Context context) {
        return context.getSharedPreferences("host", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context context, String id) { return settings(context).getBoolean("group:tts:" + id, false); }
    static void setEnabled(Context context, String id, boolean value) {
        settings(context).edit().putBoolean("group:tts:" + id, value).apply();
    }

    static String language(Context context, String id) {
        String code = settings(context).getString("group:tts-language:" + id, ReplyLanguages.DEFAULTS.tts());
        return LANGUAGES.contains(code) ? code : ReplyLanguages.DEFAULTS.tts();
    }

    static void setLanguage(Context context, String id, String code) {
        settings(context).edit().putString("group:tts-language:" + id, code).apply();
    }

    void auto(GroupChats.Message message) {
        if (message.sender().isEmpty() || !enabled(context, group.id()) || client == null || !client.hasStorySpeech()) return;
        pending.add(message);
        next();
    }

    void play(GroupChats.Message message, boolean regenerate) {
        interrupt();
        if (client == null || !client.hasStorySpeech()) {
            notice.accept(context.getString(R.string.host_ui_tts));
            return;
        }
        speak(message, regenerate);
    }

    void interrupt() {
        pending.clear();
        if (request != null) PhoneClient.stop(request);
        request = null;
        playback.stop();
        current = "";
    }

    void stop() {
        interrupt();
        for (var clip : clips.values()) clip.file().delete();
        clips.clear();
    }

    private void next() {
        if (request != null || !current.isEmpty()) return;
        GroupChats.Message next = pending.poll();
        if (next != null) speak(next, false);
    }

    private void speak(GroupChats.Message message, boolean regenerate) {
        String language = language(context, group.id());
        String key = language + ":" + message.id();
        ChatPlayback.Clip existing = regenerate ? clips.remove(key) : clips.get(key);
        if (existing != null && !regenerate && existing.file().isFile()) {
            playClip(message.id(), existing);
            return;
        }
        if (existing != null) existing.file().delete();
        var control = new AgentHttp.Control();
        request = control;
        PhoneClient source = client;
        new Thread(() -> {
            File file = null;
            ChatPlayback.Clip ready = null;
            try {
                String text = message.text();
                if (ReplyLanguages.wrongLanguage(text, language)) text = engine.translate(text, language, control);
                if (text.isBlank() || ReplyLanguages.wrongLanguage(text, language)) throw new IllegalStateException("TTS translation");
                var specification = source.storySpeechRequest(message.sender(), text, language, "", "");
                byte[] audio = source.synthesizeSpeech(specification, control, 0, null);
                file = File.createTempFile("group-tts-", ".wav", context.getCacheDir());
                Files.write(file.toPath(), audio);
                var inspected = ChatPlayback.Clip.inspect(file, true);
                ready = new ChatPlayback.Clip(file, inspected.durationMs(), false);
            } catch (Exception error) {
                if (file != null) file.delete();
                if (!control.isCancelled()) Log.w("GroupChats", "Group speech failed", error);
            }
            ChatPlayback.Clip clip = ready;
            main.post(() -> {
                if (request != control) {
                    if (clip != null) clip.file().delete();
                    return;
                }
                request = null;
                if (clip == null) {
                    notice.accept(context.getString(R.string.host_ui_replay_error));
                    next();
                    return;
                }
                if (source.encounterSpeechCacheEnabled()) {
                    clips.put(key, clip);
                    if (clips.size() > 12) clips.remove(clips.keySet().iterator().next()).file().delete();
                }
                playClip(message.id(), clips.containsKey(key) ? clip
                        : new ChatPlayback.Clip(clip.file(), clip.durationMs(), true));
            });
        }, "group-speech").start();
    }

    private void playClip(String id, ChatPlayback.Clip clip) {
        playback.play(id, List.of(clip));
        current = id;
    }
}
