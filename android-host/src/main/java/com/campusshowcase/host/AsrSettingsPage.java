package com.campusshowcase.host;

import android.content.Context;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.widget.EditText;
import android.widget.TextView;

final class AsrSettingsPage extends SettingsSubpage {
    AsrSettingsPage(Context context, GlassUi glass, Runnable back) {
        super(context, glass, context.getString(R.string.asr_title), back);
        var prefs = AsrConfig.preferences(context);
        var config = AsrConfig.load(context);
        modelDownload();
        String[] labels = context.getResources().getStringArray(R.array.asr_languages);
        choice(R.string.asr_language, AsrConfig.LANGUAGES, labels, config.language(),
                value -> prefs.edit().putString(AsrConfig.LANGUAGE, value).apply());
        integer(R.string.asr_call_pause, AsrConfig.CALL_SILENCE, config.callSilenceDurationMs(), new String[]{"650", "800", "1000"});
        integer(R.string.asr_note_pause, AsrConfig.NOTE_SILENCE, config.voiceNoteSilenceDurationMs(), new String[]{"800", "1000", "1200"});

        var toggle = LiquidControls.toggle(context, glass);
        toggle.setText(R.string.asr_pcm);
        styleSettingToggle(toggle);
        toggle.setChecked(config.savePcm());
        toggle.setOnCheckedChangeListener((view, checked) -> prefs.edit().putBoolean(AsrConfig.PCM, checked).apply());
        addSettingCard(body, toggle);
        body.addView(description(glass, R.string.asr_pcm_hint), new LayoutParams(-1, -2));

        body.addView(description(glass, R.string.asr_vocab), new LayoutParams(-1, -2));
        var aliases = new EditText(context);
        aliases.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        aliases.setMinLines(3);
        aliases.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        aliases.setPadding(dp(13), dp(10), dp(13), dp(10));
        aliases.setHint(R.string.asr_vocab_hint);
        aliases.setContentDescription(context.getString(R.string.asr_vocab));
        glass.text(aliases, 15, 0xff163b35);
        GlassInput.style(aliases, glass);
        aliases.setText(prefs.getString(AsrConfig.ALIASES, ""));
        aliases.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable value) {
                prefs.edit().putString(AsrConfig.ALIASES, value.toString()).apply();
            }
        });
        body.addView(aliases, new LayoutParams(-1, -2));
    }

    private void modelDownload() {
        Context context = getContext();
        boolean ready = AsrModel.available(context);
        var row = (android.view.ViewGroup) action(context.getString(
                ready ? R.string.asr_model_ready : R.string.asr_model_download), () -> {});
        var label = (TextView) row.getChildAt(0);
        row.setEnabled(!ready);
        if (ready) return;
        row.setOnClickListener(view -> {
            row.setEnabled(false);
            label.setText(context.getString(R.string.asr_model_downloading, 0));
            new Thread(() -> {
                try {
                    AsrModel.prepare(context, progress ->
                            row.post(() -> label.setText(context.getString(R.string.asr_model_downloading, progress))));
                    row.post(() -> label.setText(R.string.asr_model_ready));
                } catch (java.io.IOException unavailable) {
                    android.util.Log.w(AsrDiagnostics.TAG, "Unable to download local recognition model", unavailable);
                    row.post(() -> {
                        label.setText(R.string.asr_model_retry);
                        row.setEnabled(true);
                    });
                }
            }, "sensevoice-download").start();
        });
    }

    private void integer(int title, String key, int value, String[] values) {
        String[] labels = java.util.Arrays.stream(values).map(ms -> ms + " ms").toArray(String[]::new);
        choice(title, values, labels, Integer.toString(value),
                selected -> AsrConfig.preferences(getContext()).edit().putInt(key, Integer.parseInt(selected)).apply());
    }

    private void choice(int title, String[] values, String[] names, String selected,
                        java.util.function.Consumer<String> save) {
        String label = getContext().getString(title);
        int initial = java.util.Arrays.asList(values).indexOf(selected);
        int[] index = {initial};
        String shown = initial >= 0 ? names[initial] : selected + " ms";
        var row = (android.view.ViewGroup) action(label + " · " + shown, () -> {});
        var text = (TextView) row.getChildAt(0);
        row.setOnClickListener(view -> {
            index[0] = (index[0] + 1) % values.length;
            save.accept(values[index[0]]);
            text.setText(label + " · " + names[index[0]]);
        });
    }

    private TextView description(GlassUi glass, int value) {
        var label = new TextView(getContext());
        label.setPadding(dp(8), dp(6), dp(8), dp(8));
        glass.text(label, 13, 0xff48645a);
        label.setText(value);
        return label;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
