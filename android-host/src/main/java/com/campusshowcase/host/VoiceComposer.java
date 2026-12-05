package com.campusshowcase.host;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.campusshowcase.host.VoiceRecordingOverlay.Target;

/** The chat dock owns the gesture. The host owns the microphone and the pending file. */
final class VoiceComposer extends FrameLayout {
    interface Actions {
        boolean startVoice();
        float voiceLevel();
        void finishVoice(boolean convert);
        void cancelVoice();
        void submitVoiceReview(boolean original, String edited);
        void translateVoiceReview(String text);
    }

    private enum State { IDLE, RECORDING, SENDING, CONVERTING, REVIEW }

    private final ViewGroup page;
    private final Actions actions;
    private final GlassUi glass;
    private final EditText input;
    private final View plus, stickers, send, mic, keyboard;
    private final TextView hold;
    private final FrameLayout entry;
    private final GenerationRim generationRim;
    private State state = State.IDLE;
    private Target target = Target.VOICE;
    private boolean voiceMode, pointerDown;
    private boolean busy;
    private long pressedAt;
    private float downX, downY;
    private VoiceRecordingOverlay recording;
    private int previousAccessibility, previousFocus;

    VoiceComposer(ViewGroup page, GlassUi glass, Actions actions, EditText input, View plus, View stickers, View send) {
        super(page.getContext());
        this.page = page;
        this.glass = glass;
        this.actions = actions;
        this.input = input;
        this.plus = plus;
        this.stickers = stickers;
        this.send = send;

        var dockPanel = glass.control(0x85ffffff);
        addView(dockPanel, new LayoutParams(-1, -2, Gravity.BOTTOM));
        var row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(3), dp(5), dp(3), dp(5));
        row.addView(plus, dp(48), dp(48));

        var entrySlot = new FrameLayout(getContext());
        entrySlot.setMinimumHeight(dp(48));
        entry = glass.panel(24, 0xb5ffffff);
        entry.addView(input, new LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
        generationRim = new GenerationRim(dp(24));
        entrySlot.addView(entry, new LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
        hold = new TextView(getContext()) {
            @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }
        };
        glass.text(hold, 16, 0xff163b35);
        hold.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        hold.setSingleLine(true);
        hold.setGravity(Gravity.CENTER);
        hold.setFocusable(true);
        hold.setOnClickListener(view -> begin());
        hold.setOnTouchListener((view, event) -> touch(event));
        hold.setVisibility(GONE);
        entrySlot.addView(hold, new LayoutParams(-1, -1));
        row.addView(entrySlot, new LinearLayout.LayoutParams(0, -2, 1));

        var modeSwitch = new FrameLayout(getContext());
        mic = glass.icon("mic", getContext().getString(R.string.shell_voice_switch_hold), () -> voiceMode(true));
        keyboard = glass.icon("keyboard", getContext().getString(R.string.shell_voice_switch_keyboard), this::showKeyboard);
        keyboard.setVisibility(GONE);
        modeSwitch.addView(mic);
        modeSwitch.addView(keyboard);
        row.addView(modeSwitch, dp(48), dp(48));
        if (stickers != null) row.addView(stickers, dp(48), dp(48));
        row.addView(send, dp(48), dp(48));
        dockPanel.addView(row);
        render();
    }

    void setGenerationInProgress(boolean working) {
        if (working != (entry.getForeground() == generationRim))
            entry.setForeground(working ? generationRim : null);
    }

    void setBusy(boolean busy) {
        this.busy = busy;
        render();
    }

    private static final class GenerationRim extends Drawable {
        private static final float STROKE_PX = 3f;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bounds = new RectF();
        private final Matrix rotation = new Matrix();
        private final int radius;
        private final Runnable frame = this::invalidateSelf;
        private SweepGradient color;

        GenerationRim(int radius) {
            this.radius = radius;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(STROKE_PX);
        }

        @Override protected void onBoundsChange(Rect area) {
            float inset = STROKE_PX / 2;
            bounds.set(area.left + inset, area.top + inset, area.right - inset, area.bottom - inset);
            color = new SweepGradient(bounds.centerX(), bounds.centerY(),
                    new int[]{0xff35ad94, 0xff5e85f3, 0xffa76ee7, 0xffe878ad, 0xffecb36e, 0xff35ad94}, null);
            paint.setShader(color);
        }

        @Override public void draw(Canvas canvas) {
            if (bounds.isEmpty()) return;
            boolean animate = ValueAnimator.areAnimatorsEnabled();
            if (animate) {
                float degrees = SystemClock.uptimeMillis() % 2200L * (360f / 2200f);
                rotation.setRotate(degrees, bounds.centerX(), bounds.centerY());
                color.setLocalMatrix(rotation);
            }
            float corner = Math.min(radius - STROKE_PX / 2, bounds.height() / 2);
            canvas.drawRoundRect(bounds, corner, corner, paint);
            if (animate) scheduleSelf(frame, SystemClock.uptimeMillis() + 16L);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private void voiceMode(boolean enabled) {
        if (state != State.IDLE || voiceMode == enabled) return;
        voiceMode = enabled;
        if (enabled) {
            input.clearFocus();
            ime().hideSoftInputFromWindow(input.getWindowToken(), 0);
        }
        input.setVisibility(enabled ? INVISIBLE : VISIBLE);
        hold.setVisibility(enabled ? VISIBLE : GONE);
        mic.setVisibility(enabled ? GONE : VISIBLE);
        keyboard.setVisibility(enabled ? VISIBLE : GONE);
        send.setAlpha(enabled ? .42f : 1f);
        send.setClickable(!enabled);
        send.setFocusable(!enabled);
        send.setImportantForAccessibility(enabled ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : IMPORTANT_FOR_ACCESSIBILITY_YES);
        render();
        if (enabled) hold.requestFocus();
    }

    void showKeyboard() {
        if (!voiceMode || state != State.IDLE) return;
        voiceMode(false);
        input.requestFocus();
        ime().showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
    }

    void useTextMode() { voiceMode(false); }

    private boolean begin() {
        if (state != State.IDLE || !send.isEnabled() || !isShown() || !actions.startVoice()) return false;
        state = State.RECORDING;
        target = Target.VOICE;
        showRecording();
        render();
        return true;
    }

    private final Runnable reviewHover = this::openReview;

    private boolean touch(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getRawX();
                downY = event.getRawY();
                pressedAt = event.getEventTime();
                pointerDown = true;
                if (!begin()) pointerDown = false;
                else getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pointerDown && state == State.RECORDING) select(event);
                return true;
            case MotionEvent.ACTION_UP:
                if (!pointerDown) return true;
                if (state == State.RECORDING) {
                    if (event.getEventTime() - pressedAt < 220) {
                        cancel();
                        return true;
                    }
                    select(event);
                    if (target == Target.REVIEW) openReview();
                }
                endPointer();
                if (state == State.CONVERTING || state == State.REVIEW) recording.releaseReview();
                else if (target == Target.CANCEL) cancel();
                else sendRecording();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                if (pointerDown) cancel();
                return true;
            default:
                return pointerDown;
        }
    }

    private void select(MotionEvent event) {
        Target next = recording.target(event.getRawX(), event.getRawY(), downX, downY);
        if (next != target) {
            removeCallbacks(reviewHover);
            target = next;
            recording.update(target, true);
            if (target == Target.REVIEW) postDelayed(reviewHover, 120);
        }
    }

    private void openReview() {
        if (state != State.RECORDING) return;
        state = State.CONVERTING;
        recording.beginReview(pointerDown);
        actions.finishVoice(true);
        render();
    }

    private void sendRecording() {
        if (state != State.RECORDING) return;
        endPointer();
        state = State.SENDING;
        closeRecording();
        render();
        actions.finishVoice(false);
    }

    private void showRecording() {
        recording = new VoiceRecordingOverlay(getContext(), glass, actions::voiceLevel, this::cancel,
                this::openReview, this::sendRecording, this::submit, actions::translateVoiceReview, pointerDown);
        var parent = (FrameLayout) page.getParent();
        previousAccessibility = page.getImportantForAccessibility();
        previousFocus = page.getDescendantFocusability();
        page.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        page.setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        parent.addView(recording, new FrameLayout.LayoutParams(-1, -1));
        if (!pointerDown) recording.requestFocus();
        HostMotion.page(recording);
    }

    private void closeRecording() {
        removeCallbacks(reviewHover);
        var old = recording;
        if (old == null) return;
        recording = null;
        if (old.hasFocus()) ime().hideSoftInputFromWindow(old.getWindowToken(), 0);
        page.setImportantForAccessibility(previousAccessibility);
        page.setDescendantFocusability(previousFocus);
        if (old.getParent() instanceof ViewGroup parent) parent.removeView(old);
    }

    private void submit(boolean original, String text) {
        if (state == State.REVIEW && !pointerDown) actions.submitVoiceReview(original, text);
    }

    void ready(String text, boolean hasAudio) {
        if (state == State.SENDING && text.isEmpty()) {
            showRecording();
            recording.beginReview(false);
        } else if (state != State.CONVERTING) return;
        state = State.REVIEW;
        recording.showTranscript(text, hasAudio);
        render();
    }

    void translation(String source, String translated) {
        if (state == State.REVIEW) recording.translation(source, translated);
    }

    private void endPointer() {
        if (!pointerDown) return;
        pointerDown = false;
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
    }

    void failed() {
        endPointer();
        state = State.IDLE;
        target = Target.VOICE;
        closeRecording();
        render();
    }

    void cancel() {
        if (state == State.IDLE) return;
        failed();
        actions.cancelVoice();
    }

    boolean back() {
        if (state != State.IDLE) { cancel(); return true; }
        if (!voiceMode) return false;
        voiceMode(false);
        mic.requestFocus();
        return true;
    }

    @Override protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (visibility != VISIBLE && state != null) cancel();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused && (state == State.RECORDING || pointerDown)) cancel();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE && state != null) cancel();
    }

    @Override protected void onDetachedFromWindow() {
        cancel();
        super.onDetachedFromWindow();
    }

    private void render() {
        boolean available = state == State.IDLE && !busy;
        plus.setEnabled(available);
        if (stickers != null) stickers.setEnabled(state == State.IDLE);
        keyboard.setEnabled(available);
        int label = state == State.SENDING ? R.string.shell_voice_processing : R.string.shell_voice_hold;
        hold.setText(label);
        hold.setContentDescription(available ? getContext().getString(R.string.shell_voice_hold_accessibility) : hold.getText());
        hold.setClickable(available || state == State.RECORDING);
    }

    private InputMethodManager ime() { return getContext().getSystemService(InputMethodManager.class); }
    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}

