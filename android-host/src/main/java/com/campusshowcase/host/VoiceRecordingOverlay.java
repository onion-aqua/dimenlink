package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.Build;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;

final class VoiceRecordingOverlay extends FrameLayout {
    enum Target { VOICE, CANCEL, REVIEW }

    private static final int LIGHT = 0xfff1fff7;
    private final GlassUi glass;
    private final TextView instruction;
    private final FrameLayout cancelZone, textZone, sendZone, original, sendText;
    private final LinearLayout gestureControls, reviewControls, reviewTools;
    private final View translate;
    private final Waveform waveform;
    private final EditText transcript;
    private final int[] controlsPosition = new int[2];
    private boolean holding, hasAudio;
    private String recognized, pendingTranslation;

    VoiceRecordingOverlay(Context context, GlassUi glass, DoubleSupplier level,
                          Runnable cancel, Runnable review, Runnable send,
                          BiConsumer<Boolean, String> submit, Consumer<String> requestTranslation, boolean holding) {
        super(context);
        this.glass = glass;
        this.holding = holding;
        setClickable(true);
        setFocusableInTouchMode(true);
        if (Build.VERSION.SDK_INT >= 28) setAccessibilityPaneTitle(getContext().getString(R.string.shell_voice_recording));
        setBackgroundColor(0xba101916);

        var layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);
        layout.setPadding(dp(14), dp(8), dp(14), dp(8));
        addView(layout, new LayoutParams(-1, -1));

        layout.addView(new View(context), new LinearLayout.LayoutParams(-1, 0, 4));
        var waveformSlot = new FrameLayout(context);
        layout.addView(waveformSlot, new LinearLayout.LayoutParams(-1, dp(86)));
        var card = glass.panel(27, 0xffacf0bb);
        waveform = new Waveform(context, level);
        card.addView(waveform, new LayoutParams(-1, -1));
        transcript = new EditText(context);
        transcript.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        transcript.setBackgroundColor(Color.TRANSPARENT);
        transcript.setPadding(dp(16), dp(10), dp(16), dp(10));
        transcript.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        transcript.setVerticalScrollBarEnabled(true);
        glass.text(transcript, 16, 0xff18392c);
        transcript.setTextColor(0xff18392c);
        transcript.setHintTextColor(0xff385b49);
        transcript.setHint(R.string.shell_voice_recognizing);
        transcript.setContentDescription(context.getString(R.string.shell_voice_edit_transcript));
        transcript.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        transcript.setEnabled(false);
        transcript.setVisibility(GONE);
        card.addView(transcript, new LayoutParams(-1, -1));
        int width = Math.min(dp(234), Math.round(getResources().getDisplayMetrics().widthPixels * .63f));
        waveformSlot.addView(card, new LayoutParams(width, -1, Gravity.CENTER));

        var captionSlot = new FrameLayout(context);
        layout.addView(captionSlot, new LinearLayout.LayoutParams(-1, AppTheme.touchSize(context)));
        instruction = label(getContext().getString(R.string.shell_voice_release_send), 17);
        instruction.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        captionSlot.addView(instruction, new LayoutParams(-1, -1));
        reviewTools = new LinearLayout(context);
        var close = glass.icon("close", context.getString(R.string.shell_voice_exit_review), cancel);
        int touch = AppTheme.touchSize(context);
        reviewTools.addView(close, touch, touch);
        reviewTools.addView(new View(context), new LinearLayout.LayoutParams(0, 0, 1));
        translate = glass.icon("translate", context.getString(R.string.shell_translate), () -> {
            pendingTranslation = transcriptText();
            updateReview();
            requestTranslation.accept(pendingTranslation);
        });
        reviewTools.addView(translate, touch, touch);
        reviewTools.setVisibility(INVISIBLE);
        captionSlot.addView(reviewTools, new LayoutParams(width, -1, Gravity.CENTER));

        layout.addView(new View(context), new LinearLayout.LayoutParams(-1, 0, 3));
        var controls = new FrameLayout(context);
        layout.addView(controls, new LinearLayout.LayoutParams(-1, Math.max(dp(64), touch)));
        gestureControls = new LinearLayout(context);
        controls.addView(gestureControls, new LayoutParams(-1, -1));
        cancelZone = zone(getContext().getString(R.string.shell_cancel), cancel);
        textZone = zone(getContext().getString(R.string.shell_voice_to_text_short), review);
        addChoices(gestureControls, cancelZone, textZone);
        reviewControls = new LinearLayout(context);
        controls.addView(reviewControls, new LayoutParams(-1, -1));
        reviewControls.setVisibility(INVISIBLE);
        original = zone(context.getString(R.string.shell_voice_send_original), () -> submit.accept(true, transcriptText()));
        sendText = zone(context.getString(R.string.shell_voice_send_text), () -> submit.accept(false, transcriptText()));
        sendText.setBackground(glass.controlDrawable(sendText, 0xff376048));
        addChoices(reviewControls, original, sendText);

        sendZone = zone(getContext().getString(R.string.shell_voice_send), send);
        sendZone.setVisibility(holding ? INVISIBLE : VISIBLE);
        var sendSlot = new LinearLayout.LayoutParams(-1, dp(48));
        sendSlot.topMargin = dp(12);
        layout.addView(sendZone, sendSlot);
        if (holding) {
            var band = new View(context) {
                private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                private final Path curve = new Path();

                @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
                    curve.reset();
                    curve.moveTo(0, h);
                    curve.cubicTo(w * .25f, 0, w * .75f, 0, w, h);
                    curve.close();
                }

                @Override protected void onDraw(Canvas canvas) {
                    paint.setColor(0x6697c9aa);
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawPath(curve, paint);
                    paint.setColor(0x88e2ffee);
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(1);
                    canvas.drawPath(curve, paint);
                }
            };
            band.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(band, new LayoutParams(-1, dp(48), Gravity.BOTTOM));
        }
        transcript.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (pendingTranslation != null && !pendingTranslation.contentEquals(s)) pendingTranslation = null;
                updateReview();
            }
            public void afterTextChanged(Editable s) {}
        });
        update(Target.VOICE, holding);
    }

    void beginReview(boolean holding) {
        this.holding = holding;
        waveform.setVisibility(GONE);
        transcript.setVisibility(VISIBLE);
        gestureControls.setVisibility(INVISIBLE);
        sendZone.setVisibility(INVISIBLE);
        if (Build.VERSION.SDK_INT >= 28) setAccessibilityPaneTitle(getContext().getString(R.string.shell_voice_to_text));
        updateReview();
    }

    void releaseReview() {
        holding = false;
        updateReview();
    }

    void showTranscript(String text, boolean hasAudio) {
        recognized = text;
        this.hasAudio = hasAudio;
        transcript.setText(text);
        transcript.setSelection(transcript.length());
    }

    void translation(String source, String translated) {
        if (!source.equals(pendingTranslation)) return;
        pendingTranslation = null;
        if (translated != null && !translated.trim().isEmpty() && source.equals(transcriptText())) {
            transcript.setText(translated);
            transcript.setSelection(transcript.length());
        }
        updateReview();
    }

    private String transcriptText() { return transcript.getText().toString(); }

    private void updateReview() {
        int visibility = holding ? INVISIBLE : VISIBLE;
        reviewTools.setVisibility(visibility);
        reviewControls.setVisibility(visibility);
        boolean ready = recognized != null;
        boolean noSpeech = ready && recognized.isEmpty();
        boolean editable = ready && !holding;
        boolean hasText = editable && !transcriptText().trim().isEmpty();
        transcript.setEnabled(editable);
        int hint = R.string.shell_voice_recognizing;
        if (ready) hint = noSpeech ? R.string.shell_voice_no_speech : R.string.shell_voice_edit_transcript;
        transcript.setHint(hint);
        transcript.setGravity(noSpeech && transcript.length() == 0 ? Gravity.CENTER : Gravity.START | Gravity.CENTER_VERTICAL);
        setAvailable(original, editable && hasAudio && (!recognized.isEmpty() || hasText));
        setAvailable(sendText, hasText);
        setAvailable(translate, hasText && pendingTranslation == null);
        instruction.setVisibility(pendingTranslation == null ? INVISIBLE : VISIBLE);
        if (pendingTranslation != null) instruction.setText(R.string.shell_translating);
    }

    private void setAvailable(View view, boolean available) {
        view.setEnabled(available);
        view.setAlpha(available ? 1f : .5f);
    }

    private void addChoices(LinearLayout row, View left, View right) {
        row.addView(left, new LinearLayout.LayoutParams(0, -1, 1));
        var rightSlot = new LinearLayout.LayoutParams(0, -1, 1);
        rightSlot.setMarginStart(dp(12));
        row.addView(right, rightSlot);
    }

    Target target(float rawX, float rawY, float downX, float downY) {
        textZone.getLocationOnScreen(controlsPosition);
        if (textZone.getWidth() > 0 && rawX >= controlsPosition[0] && rawY >= controlsPosition[1]
                && rawX < controlsPosition[0] + textZone.getWidth()
                && rawY < controlsPosition[1] + textZone.getHeight()) return Target.REVIEW;
        float dx = rawX - downX;
        return downY - rawY >= dp(26) && dx <= -dp(22) ? Target.CANCEL : Target.VOICE;
    }

    void update(Target target, boolean holding) {
        instruction.setText(holding ? switch (target) {
            case VOICE -> getContext().getString(R.string.shell_voice_release_send);
            case CANCEL -> getContext().getString(R.string.shell_voice_release_cancel);
            case REVIEW -> getContext().getString(R.string.shell_voice_recognizing);
        } : getContext().getString(R.string.shell_voice_recording));
        cancelZone.setSelected(target == Target.CANCEL);
        cancelZone.setBackground(glass.controlDrawable(cancelZone, target == Target.CANCEL ? 0xff8f4150 : 0xbf293a34));
        textZone.setSelected(target == Target.REVIEW);
        textZone.setBackground(glass.controlDrawable(textZone, target == Target.REVIEW ? 0xff376048 : 0xbf293a34));
        waveform.color = target == Target.CANCEL ? 0xff784048 : 0xff24543b;
        waveform.invalidate();
    }

    private FrameLayout zone(String title, Runnable action) {
        var zone = new FrameLayout(getContext()) {
            @Override public CharSequence getAccessibilityClassName() {
                return android.widget.Button.class.getName();
            }
        };
        var caption = label(title, 16);
        caption.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        caption.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        zone.addView(caption, new LayoutParams(-1, -1));
        zone.setBackground(glass.controlDrawable(zone, 0xbf293a34));
        zone.setContentDescription(title);
        zone.setFocusable(true);
        zone.setOnClickListener(view -> action.run());
        if (glass.experimentalGlass()) GlassPress.attachSurface(zone, GlassUi.PILL);
        else HostMotion.press(zone);
        return zone;
    }

    private TextView label(String text, float sp) {
        var view = new TextView(getContext());
        glass.text(view, sp, LIGHT);
        view.setTextColor(LIGHT);
        view.setText(text);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private final class Waveform extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final DoubleSupplier level;
        private final float[] readings = new float[25];
        private long sampledAt;
        private int color;

        Waveform(Context context, DoubleSupplier level) {
            super(context);
            this.level = level;
            paint.setStrokeCap(Paint.Cap.ROUND);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            long now = SystemClock.uptimeMillis();
            if (now - sampledAt >= 32) {
                System.arraycopy(readings, 1, readings, 0, readings.length - 1);
                readings[readings.length - 1] = (float) level.getAsDouble();
                sampledAt = now;
            }
            paint.setColor(color);
            paint.setStrokeWidth(dp(2));
            float step = Math.min(dp(5), getWidth() * .70f / readings.length);
            float left = (getWidth() - step * (readings.length - 1)) * .5f;
            float middle = getHeight() * .5f;
            for (int i = 0; i < readings.length; i++) {
                float bar = dp(2) + readings[i] * dp(20);
                float x = left + step * i;
                canvas.drawLine(x, middle - bar, x, middle + bar, paint);
            }
            postInvalidateDelayed(32);
        }
    }
}

