package com.campusshowcase.host;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

final class CallControls extends LinearLayout {
    private final Control microphone, output, camera;

    CallControls(Context context, GlassUi glass, boolean video,
                 Runnable toggleMicrophone, Runnable toggleSpeaker, Runnable hangup, Runnable upgradeVideo) {
        super(context);
        setClipChildren(false);
        setClipToPadding(false);
        int normal = video ? 0xff26353d : 0xaaffffff;
        int icon = video ? Color.WHITE : 0xff183e32;
        microphone = addControl(glass, icon, normal, video ? 0xff70404a : 0xc5eed0d4,
                "mic", "micMuted", toggleMicrophone);
        output = addControl(glass, icon, normal, video ? 0xff345651 : 0xc5c4e4d8,
                "speakerQuiet", "speaker", toggleSpeaker);
        camera = upgradeVideo == null ? null : addControl(glass, icon, normal, normal, "video", null, upgradeVideo);
        Control end = addControl(glass, Color.WHITE, 0xff9b2e41, 0xff9b2e41,
                "hangup", null, hangup);
        end.display(false, R.string.shell_call_hang_up, true);
        update(false, false, video);
    }

    void update(boolean available, boolean muted, boolean speaker) {
        microphone.display(muted, muted ? R.string.shell_call_mic_off : R.string.shell_call_mic_on, available);
        output.display(speaker, speaker ? R.string.shell_call_speaker_on : R.string.shell_call_speaker_off, available);
        if (camera != null) camera.display(false, R.string.shell_video_call, available);
    }

    private Control addControl(GlassUi glass, int ink, int fill, int selectedFill, String symbol,
                               String selectedSymbol, Runnable action) {
        var control = new Control(getContext(), glass, ink, fill, selectedFill, symbol, selectedSymbol);
        control.setOnClickListener(view -> action.run());
        var slot = new LayoutParams(0, -1, 1);
        if (getChildCount() > 0) slot.setMarginStart(dp(8));
        addView(control, slot);
        return control;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private final class Control extends GlassPress.Frame {
        private final View idleGlyph, selectedGlyph;
        private final TextView caption;

        Control(Context context, GlassUi glass, int ink, int fill, int selectedFill, String symbol, String selectedSymbol) {
            super(context);
            var material = new StateListDrawable();
            if (selectedFill != fill)
                material.addState(new int[]{android.R.attr.state_selected}, glass.controlDrawable(this, selectedFill));
            material.addState(new int[0], glass.controlDrawable(this, fill));
            setBackground(glass.experimentalGlass() ? material
                    : new RippleDrawable(ColorStateList.valueOf(0x302e584d), material, null));
            if (glass.experimentalGlass()) GlassPress.attach(this);

            setMinimumHeight(Math.max(dp(68), AppTheme.touchSize(context)));
            var stack = new LinearLayout(context);
            stack.setOrientation(VERTICAL);
            stack.setGravity(Gravity.CENTER);
            stack.setPaddingRelative(dp(8), dp(10), dp(8), dp(10));
            stack.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            var glyph = new FrameLayout(context);
            idleGlyph = glass.glyph(symbol, ink);
            glyph.addView(idleGlyph, new FrameLayout.LayoutParams(-1, -1));
            selectedGlyph = selectedSymbol == null ? null : glass.glyph(selectedSymbol, ink);
            if (selectedGlyph != null) glyph.addView(selectedGlyph, new FrameLayout.LayoutParams(-1, -1));
            stack.addView(glyph, new LinearLayout.LayoutParams(dp(23), dp(23)));
            caption = new TextView(context);
            glass.text(caption, 13, ink);
            if (ink == Color.WHITE) caption.setTextColor(Color.WHITE);
            caption.setGravity(Gravity.CENTER);
            caption.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            var textSlot = new LinearLayout.LayoutParams(-1, -2);
            textSlot.topMargin = dp(4);
            stack.addView(caption, textSlot);
            addView(stack, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
            setFocusable(true);
        }

        @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }

        void display(boolean selected, int title, boolean available) {
            setSelected(selected);
            if (selectedGlyph != null) {
                idleGlyph.setVisibility(selected ? INVISIBLE : VISIBLE);
                selectedGlyph.setVisibility(selected ? VISIBLE : INVISIBLE);
            }
            caption.setText(title);
            setContentDescription(caption.getText());
            setEnabled(available);
            setAlpha(available ? 1f : .65f);
        }
    }
}
