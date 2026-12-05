package com.campusshowcase.host;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.io.File;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

final class ChatMessageActions {
    private final Activity activity;
    private final GlassUi glass;
    private final String scope;
    private final B6Client api;
    private final SharedPreferences favorites;
    private final PageFeedback feedback;
    private AlertDialog active;
    private int assistGeneration;

    ChatMessageActions(Activity activity, GlassUi glass, String scope, B6Client api, PageFeedback feedback) {
        this.activity = activity;
        this.glass = glass;
        this.scope = scope;
        this.api = api;
        this.feedback = feedback;
        favorites = activity.getSharedPreferences("chat_favorites", Context.MODE_PRIVATE);
    }

    void favorite(String thread, String messageKey, String sender, String text) {
        String key = new JSONArray().put(scope).put(thread).put(messageKey).toString();
        if (favorites.contains(key)) { notice(activity.getString(R.string.shell_already_favorite)); return; }
        try {
            JSONObject entry = new JSONObject().put("scope", scope).put("sender", sender)
                    .put("text", text).put("saved_at", System.currentTimeMillis());
            favorites.edit().putString(key, entry.toString()).apply();
            notice(activity.getString(R.string.shell_saved_favorite));
        } catch (JSONException error) { throw new IllegalArgumentException(error); }
    }

    View favoritesPage(Runnable back) {
        ChatAttachments files = new ChatAttachments(activity, null, item -> {}, feedback::notice);
        class LocalMedia implements Consumer<ChatTimeline.Row>, View.OnAttachStateChangeListener {
            VoiceNotes player;

            @Override public void accept(ChatTimeline.Row row) {
                if (!"voice".equals(row.mediaKind())) {
                    files.open(files.find(scope, row.localKey()));
                    return;
                }
                if (player == null) player = new VoiceNotes(activity, new VoiceNotes.Listener() {
                    public void onReady(String text, String path, long duration) {}
                    public void onError(String message) { notice(message); }
                });
                player.play(row.localPath());
            }
            public void onViewAttachedToWindow(View v) {}
            public void onViewDetachedFromWindow(View v) {
                if (player != null) player.close();
                player = null;
            }
        }
        LocalMedia media = new LocalMedia();
        View page = favoritesPage(back, media);
        page.addOnAttachStateChangeListener(media);
        return page;
    }

    void favorite(String thread, String sender, ChatTimeline.Row row) {
        notice(storeFavorite(thread, sender, row) ? activity.getString(R.string.shell_saved_favorite) : activity.getString(R.string.shell_already_favorite));
    }

    void favorite(String thread, List<ChatTimeline.Row> rows, Function<ChatTimeline.Row, String> sender) {
        int added = 0;
        for (ChatTimeline.Row row : rows) {
            if (storeFavorite(thread, sender.apply(row), row)) added++;
        }
        if (added == 0) notice(activity.getString(R.string.shell_already_favorite));
        else notice(rows.size() == 1 ? activity.getString(R.string.shell_saved_favorite) : activity.getString(R.string.shell_favorite_added_count, added));
    }

    private boolean storeFavorite(String thread, String sender, ChatTimeline.Row row) {
        var keys = ChatFavorite.keys(scope, thread, row);
        String primary = keys.iterator().next();
        long savedAt = System.currentTimeMillis();
        boolean existed = false;
        try {
            JSONObject snapshot = ChatFavorite.pack(row);
            var edit = favorites.edit();
            for (String key : keys) {
                String value = favorites.getString(key, null);
                if (value == null) continue;
                existed = true;
                JSONObject old = new JSONObject(value);
                savedAt = Math.min(savedAt, old.getLong("saved_at"));
                JSONObject previous = old.optJSONObject("row");
                if (previous != null) {
                    if (snapshot.optString("messageId").isEmpty() && !previous.optString("messageId").isEmpty())
                        snapshot = previous;
                    else {
                        for (String field : new String[]{"requestId", "turnId", "localKey", "localPath"}) {
                            if (snapshot.optString(field).isEmpty()) snapshot.put(field, previous.optString(field));
                        }
                    }
                }
                if (!key.equals(primary)) edit.remove(key);
            }
            JSONObject entry = new JSONObject().put("scope", scope).put("sender", sender).put("row", snapshot)
                    .put("text", snapshot.getString("text")).put("saved_at", savedAt);
            edit.putString(primary, entry.toString()).apply();
            return !existed;
        } catch (JSONException error) { throw new IllegalStateException(error); }
    }

    View favoritesPage(Runnable back, Consumer<ChatTimeline.Row> openMedia) {
        var page = new SettingsSubpage(activity, glass, activity.getString(R.string.shell_favorite_messages), back);
        var entries = new ArrayList<JSONObject>();
        for (Object value : favorites.getAll().values()) {
            try {
                JSONObject entry = new JSONObject((String) value);
                if (scope.equals(entry.getString("scope"))) entries.add(entry);
            } catch (JSONException error) { throw new IllegalStateException(error); }
        }
        entries.sort(Comparator.comparingLong((JSONObject o) -> o.optLong("saved_at")).reversed());
        if (entries.isEmpty()) {
            TextView empty = new TextView(activity);
            glass.text(empty, 15, 0xff49645b);
            empty.setText(activity.getString(R.string.shell_favorite_empty));
            page.body.addView(empty);
        }
        for (JSONObject entry : entries) {
            String text = entry.optString("text"), sender = entry.optString("sender");
            String preview = text.replace('\n', ' ');
            if (preview.codePointCount(0, preview.length()) > 64)
                preview = preview.substring(0, preview.offsetByCodePoints(0, 64)) + "…";
            JSONObject stored = entry.optJSONObject("row");
            ChatTimeline.Row row;
            try { row = stored == null ? null : ChatFavorite.unpack(stored); }
            catch (JSONException error) { throw new IllegalStateException(error); }
            String media = row == null ? "text" : row.mediaKind();
            String action = switch (media) {
                case "voice" -> activity.getString(R.string.shell_play_voice);
                case "image" -> activity.getString(R.string.shell_open_image);
                case "file" -> activity.getString(R.string.shell_open_file);
                default -> "";
            };
            page.action(sender + "\n" + preview + (action.isEmpty() ? "" : " · " + action), () -> {
                if (action.isEmpty()) feedback.present(sender, text, null, null, activity.getString(R.string.shell_dismiss), this::dismiss);
                else if (media.equals("voice") && !new File(row.localPath()).isFile()) notice(activity.getString(R.string.shell_voice_missing));
                else if (!media.equals("voice") && row.localKey().isEmpty()) notice(activity.getString(R.string.shell_attachment_missing_record));
                else openMedia.accept(row);
            });
        }
        return page;
    }

    void translate(String text) { assist(text, null); }

    void suggest(String text, Consumer<String> useDraft) {
        assist(text, java.util.Objects.requireNonNull(useDraft));
    }

    private void assist(String text, Consumer<String> useDraft) {
        boolean translate = useDraft == null;
        if (api == null) { notice(activity.getString(R.string.shell_service_required)); return; }
        int generation = ++assistGeneration;
        feedback.present(translate ? activity.getString(R.string.shell_translate) : activity.getString(R.string.shell_suggest_reply), activity.getString(R.string.shell_requesting_model), null, null, activity.getString(R.string.shell_cancel), this::dismiss);
        new Thread(() -> {
            try {
                JSONObject request = new JSONObject().put("action", translate ? "translate" : "suggest").put("text", text);
                String result = api.json("/v1/message-assist", request, 130000).getString("text");
                activity.runOnUiThread(() -> {
                    if (!current(generation)) return;
                    feedback.present(translate ? activity.getString(R.string.shell_translation) : activity.getString(R.string.shell_suggest_reply), result, translate ? null : activity.getString(R.string.shell_insert_draft),
                            () -> { dismiss(); useDraft.accept(result); }, activity.getString(R.string.shell_dismiss), this::dismiss);
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (!current(generation)) return;
                    String reason = error instanceof B6Client.Failure failure
                            && "real_model_required".equals(failure.code) ? activity.getString(R.string.shell_real_model_required) : error.getMessage();
                    feedback.present(translate ? activity.getString(R.string.shell_translation_failed) : activity.getString(R.string.shell_generation_failed), reason == null ? activity.getString(R.string.shell_request_failed) : reason,
                            activity.getString(R.string.shell_retry), () -> assist(text, useDraft), activity.getString(R.string.shell_dismiss), this::dismiss);
                });
            }
        }, "chat-message-assist").start();
    }

    void dismiss() {
        assistGeneration++;
        feedback.clearResult();
        if (active != null) active.dismiss();
        active = null;
    }

    private boolean current(int generation) {
        return assistGeneration == generation && feedback.isAttachedToWindow() && !activity.isFinishing() && !activity.isDestroyed();
    }

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(activity, glass.dark ? android.R.style.Theme_Material_Dialog_Alert
                : android.R.style.Theme_Material_Light_Dialog_Alert);
    }

    private AlertDialog show(AlertDialog.Builder builder) {
        dismiss();
        active = builder.show();
        active.setOnDismissListener(d -> { if (active == d) active = null; });
        return active;
    }

    private void notice(String message) { feedback.notice(message); }
}
