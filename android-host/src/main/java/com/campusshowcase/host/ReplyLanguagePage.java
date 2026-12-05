package com.campusshowcase.host;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.function.Consumer;

final class ReplyLanguagePage extends SettingsSubpage {
    private static final GlassSegments.Choice CHINESE = new GlassSegments.Choice("zh-CN", R.string.reply_lang_chinese);
    private static final GlassSegments.Choice ENGLISH = new GlassSegments.Choice("en", R.string.reply_lang_english);
    private static final GlassSegments.Choice JAPANESE = new GlassSegments.Choice("ja", R.string.reply_lang_japanese);
    private static final GlassSegments.Choice OFF = new GlassSegments.Choice("none", R.string.reply_lang_off);
    private static final GlassSegments.Choice FOLLOW_REPLY = new GlassSegments.Choice(
            ReplyLanguages.FOLLOW_REPLY, R.string.reply_lang_follow_reply);

    private final Activity activity;
    private final GlassUi glass;
    private final TextView status;
    private boolean busy;

    static String path(String character) {
        return "/v1/characters/" + Uri.encode(character) + "/reply-languages";
    }

    ReplyLanguagePage(Activity activity, GlassUi glass, B6Client client, String character, String name,
                      Runnable back, Consumer<JSONObject> updated) {
        super(activity, glass, activity.getString(R.string.reply_lang_title), back);
        this.activity = activity;
        this.glass = glass;
        var portrait = new LinearLayout(activity);
        portrait.setGravity(Gravity.CENTER_VERTICAL);
        portrait.setPaddingRelative(dp(14), dp(8), dp(14), dp(8));
        portrait.setMinimumHeight(AppTheme.touchSize(activity));
        portrait.addView(glass.glyph("translate", 0xff2b6255), new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView owner = labelView(activity, glass, name);
        owner.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        portrait.addView(owner, new LinearLayout.LayoutParams(0, -2, 1));
        addSettingCard(body, portrait);
        status = label("");
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        if (client == null) {
            status.setText(R.string.reply_lang_connect);
            return;
        }
        String path = path(character);
        var retry = button(R.string.reply_lang_reload, false);
        retry.setOnClickListener(view -> request(client, path, null, loaded -> {
            body.removeView(retry);
            form(client, path, loaded, updated);
        }));
        post(() -> retry.performClick());
    }

    private void form(B6Client client, String path, JSONObject saved, Consumer<JSONObject> updated) {
        updated.accept(saved);
        var initial = new ReplyLanguages(saved.optString("reply", "zh-CN"), saved.optString("tts", "zh-CN"),
                saved.optString("translation", "none"), saved.optBoolean("translation_only"),
                saved.optString("narration", ReplyLanguages.FOLLOW_REPLY));
        var fields = new Fields(activity, glass, initial);
        body.addView(fields, -1, -2);
        var save = button(R.string.reply_lang_save, true);
        save.setOnClickListener(v -> {
            try {
                request(client, path, fields.value().json(), value -> {
                    updated.accept(value);
                    status.setText(R.string.reply_lang_saved);
                });
            } catch (org.json.JSONException error) {
                status.setText(R.string.reply_lang_save_error);
            }
        });
        body.removeView(status);
        body.addView(status, -1, -2);
    }

    static final class Fields extends LinearLayout {
        private final GlassUi glass;
        private final GlassSegments reply, speech, narration, translation;
        private final Switch only;
        private Consumer<ReplyLanguages> listener;

        Fields(Context context, GlassUi glass, ReplyLanguages initial) {
            super(context);
            this.glass = glass;
            setOrientation(VERTICAL);
            reply = choices(R.string.reply_lang_reply, initial.reply(), CHINESE, ENGLISH, JAPANESE);
            speech = choices(R.string.reply_lang_tts, initial.tts(), CHINESE, ENGLISH, JAPANESE);
            narration = choices(R.string.reply_lang_narration, initial.narration(),
                    FOLLOW_REPLY, CHINESE, ENGLISH, JAPANESE);

            translation = choices(R.string.reply_lang_translation, initial.translation(),
                    CHINESE, ENGLISH, JAPANESE, OFF);
            var surface = glass.panel(20, 0xa2ffffff);
            only = LiquidControls.toggle(context, glass);
            only.setText(R.string.reply_lang_only);
            glass.text(only, 15, 0xff163b35);
            only.setMinHeight(AppTheme.touchSize(context));
            only.setPaddingRelative(dp(context, 12), dp(context, 4), dp(context, 12), dp(context, 4));
            only.setChecked(initial.translationOnly());
            only.setEnabled(!"none".equals(translation.value()));
            translation.onChanged(language -> {
                boolean active = !"none".equals(language);
                only.setEnabled(active);
                if (!active && only.isChecked()) only.setChecked(false);
                else changed();
            });
            only.setOnCheckedChangeListener((button, checked) -> changed());
            reply.onChanged(language -> changed());
            speech.onChanged(language -> changed());
            narration.onChanged(language -> changed());
            surface.addView(only, new FrameLayout.LayoutParams(-1, -2));
            addView(surface, spaced(context, -2));
        }

        ReplyLanguages value() {
            return new ReplyLanguages(reply.value(), speech.value(), translation.value(), only.isChecked(), narration.value());
        }

        void onChanged(Consumer<ReplyLanguages> listener) { this.listener = listener; }

        private void changed() { if (listener != null) listener.accept(value()); }

        private GlassSegments choices(int title, String selected, GlassSegments.Choice... items) {
            Context context = getContext();
            TextView caption = labelView(context, glass, context.getString(title));
            caption.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            androidx.core.view.ViewCompat.setAccessibilityHeading(caption, true);
            addView(caption, -1, -2);
            var selector = new GlassSegments(context, glass, selected, items);
            addView(selector, spaced(context, -2));
            return selector;
        }
    }

    private View button(int text, boolean primary) {
        var button = glass.control(primary ? 0xb5abd8c7 : 0x82e6f0ec);
        var title = labelView(activity, glass, activity.getString(text));
        title.setGravity(Gravity.CENTER);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.addView(title, new FrameLayout.LayoutParams(-1, -1));
        button.setFocusable(true);
        button.setContentDescription(title.getText());
        title.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        body.addView(button, spaced(activity, AppTheme.touchSize(activity)));
        return button;
    }

    private TextView label(String text) {
        TextView view = labelView(activity, glass, text);
        body.addView(view, -1, -2);
        return view;
    }

    private static TextView labelView(Context context, GlassUi glass, String text) {
        var label = new TextView(context);
        label.setText(text);
        label.setPadding(dp(context, 9), dp(context, 6), dp(context, 9), dp(context, 6));
        glass.text(label, 15, 0xff163b35);
        return label;
    }

    private static LayoutParams spaced(Context context, int height) {
        var slot = new LayoutParams(-1, height);
        slot.bottomMargin = dp(context, 8);
        return slot;
    }

    private int dp(int value) { return dp(activity, value); }
    private static int dp(Context context, int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }

    private void request(B6Client client, String path, JSONObject body, Consumer<JSONObject> received) {
        if (busy) return;
        busy = true;
        status.setText(body == null ? R.string.reply_lang_loading : R.string.reply_lang_saving);
        new Thread(() -> {
            try {
                JSONObject result = client.json(path, body);
                activity.runOnUiThread(() -> {
                    busy = false;
                    status.setText("");
                    if (isAttachedToWindow() || body != null) received.accept(result);
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    busy = false;
                    status.setText(body == null ? R.string.reply_lang_load_error : R.string.reply_lang_save_error);
                });
            }
        }, "reply-language-settings").start();
    }
}
