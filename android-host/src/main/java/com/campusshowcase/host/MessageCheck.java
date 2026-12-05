package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Checkable;
import android.widget.FrameLayout;

final class MessageCheck extends FrameLayout implements Checkable {
    private final FrameLayout lens;
    private final View mark;
    private final GradientDrawable ring = new GradientDrawable();
    private final boolean dark;
    private boolean checked;

    MessageCheck(Context context, GlassUi glass) {
        super(context);
        dark = glass.dark;
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        lens = glass.control(GlassUi.CLEAR_GLASS);
        lens.setDuplicateParentStateEnabled(true);
        lens.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        int size = Math.round(26 * getResources().getDisplayMetrics().density);
        addView(lens, new LayoutParams(size, size, Gravity.CENTER));
        ring.setShape(GradientDrawable.OVAL);
        lens.setForeground(ring);
        mark = glass.glyph("check", Color.WHITE);
        int glyph = Math.round(15 * getResources().getDisplayMetrics().density);
        addView(mark, new LayoutParams(glyph, glyph, Gravity.CENTER));
        if (glass.experimentalGlass()) GlassPress.attach(this);
        else HostMotion.press(this);
        drawState();
    }

    @Override public boolean isChecked() { return checked; }
    @Override public void toggle() { setChecked(!checked); }
    @Override public void setChecked(boolean value) {
        if (checked == value) return;
        checked = value;
        drawState();
        refreshDrawableState();
    }

    private void drawState() {
        ring.setColor(checked ? (dark ? 0xff407661 : 0xff255d4d) : Color.TRANSPARENT);
        ring.setStroke(1, checked ? 0xcaffffff : dark ? 0xafffffff : 0x96315049);
        mark.setVisibility(checked ? VISIBLE : INVISIBLE);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName(android.widget.CheckBox.class.getName());
        info.setCheckable(true);
        info.setChecked(checked);
    }
}
