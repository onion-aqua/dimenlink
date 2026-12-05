package com.campusshowcase.host;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.icu.text.BreakIterator;
import android.text.Layout;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Selection coordinates follow the TextView's actual wrapped layout inside its bubble. */
final class BubbleSelection extends Drawable implements ViewTreeObserver.OnScrollChangedListener {
    private final FrameLayout panel;
    private final TextView text;
    private final ScrollView scroll;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path highlight = new Path();
    private final Rect textBounds = new Rect(), visible = new Rect();
    private final int[] screen = new int[2];
    private final PointF startKnob = new PointF(), endKnob = new PointF();
    private final PointF startCaret = new PointF(), endCaret = new PointF();
    private final BreakIterator characters = BreakIterator.getCharacterInstance();
    private final float density, knobRadius;
    private final int accent, wash, slop;
    private final Runnable scrollFrame = this::scrollWhileDragging;
    private CharSequence source;
    private String value = "";
    private int start, end;
    private PointF dragging;
    private boolean moved;
    private float downX, downY, rawX, rawY, grabX, grabY;

    BubbleSelection(FrameLayout panel, TextView text, ScrollView scroll, boolean dark) {
        this.panel = panel;
        this.text = text;
        this.scroll = scroll;
        density = text.getResources().getDisplayMetrics().density;
        knobRadius = 5.5f * density;
        accent = dark ? 0xffa0f2c5 : 0xff126c4c;
        wash = dark ? 0x5594e8b6 : 0x4641ba80;
        slop = ViewConfiguration.get(panel.getContext()).getScaledTouchSlop();
        syncText();
        setBounds(0, 0, panel.getWidth(), panel.getHeight());
        panel.getOverlay().add(this);
        panel.addOnLayoutChangeListener(resize);
        panel.getViewTreeObserver().addOnScrollChangedListener(this);
    }

    private final View.OnLayoutChangeListener resize = (v, l, t, r, b, ol, ot, or, ob) -> {
        setBounds(0, 0, r - l, b - t);
        invalidateSelf();
    };

    private void syncText() {
        if (source == text.getText()) return;
        boolean all = start == 0 && end == value.length();
        source = text.getText();
        value = source.toString();
        characters.setText(value);
        end = all ? value.length() : Math.min(end, value.length());
        if (!characters.isBoundary(end)) end = characters.following(end);
        start = end == 0 ? 0 : Math.min(start, characters.preceding(end));
        if (!characters.isBoundary(start)) start = characters.preceding(start);
    }

    String excerpt() {
        syncText();
        return value.substring(start, end);
    }

    private boolean locate() {
        syncText();
        Layout layout = text.getLayout();
        if (layout == null || end == 0 || layout.getText().length() < end || !panel.getLocalVisibleRect(visible)) return false;
        textBounds.set(0, 0, text.getWidth(), text.getHeight());
        panel.offsetDescendantRectToMyCoords(text, textBounds);
        textBounds.offset(text.getTotalPaddingLeft() - text.getScrollX(), text.getTotalPaddingTop() - text.getScrollY());
        position(layout, start, true, startCaret, startKnob);
        position(layout, end, false, endCaret, endKnob);
        return true;
    }

    private void position(Layout layout, int offset, boolean first, PointF caret, PointF knob) {
        int line = layout.getLineForOffset(first ? offset : offset - 1);
        boolean rtl = layout.isRtlCharAt(first ? offset : offset - 1);
        float x = layout.getPrimaryHorizontal(offset);
        if (!first && layout.getLineForOffset(offset) != line)
            x = layout.getParagraphDirection(line) > 0 ? layout.getLineRight(line) : layout.getLineLeft(line);
        float outward = first != rtl ? -1 : 1;
        float baseY = textBounds.top + layout.getLineBottom(line);
        if (baseY < visible.top || baseY > visible.bottom) {
            // Keep the distant endpoint reachable when the message spans several screens.
            x = first ? layout.getLineLeft(line) : layout.getLineRight(line);
        }
        caret.set(textBounds.left + x, clamp(baseY, visible.top, visible.bottom));
        knob.set(clamp(caret.x + outward * knobRadius, visible.left + knobRadius, visible.right - knobRadius),
                clamp(baseY + knobRadius, visible.top + knobRadius, visible.bottom - knobRadius));
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(v, max));
    }

    @Override public void draw(Canvas canvas) {
        if (!locate()) return;
        Layout layout = text.getLayout();
        highlight.rewind();
        layout.getSelectionPath(start, end, highlight);
        int save = canvas.save();
        canvas.translate(textBounds.left, textBounds.top);
        paint.setColor(wash);
        canvas.drawPath(highlight, paint);
        canvas.restoreToCount(save);
        paint.setColor(accent);
        paint.setStrokeWidth(1.5f * density);
        canvas.drawLine(startCaret.x, startCaret.y, startKnob.x, startKnob.y, paint);
        canvas.drawLine(endCaret.x, endCaret.y, endKnob.x, endKnob.y, paint);
        canvas.drawCircle(startKnob.x, startKnob.y, knobRadius, paint);
        canvas.drawCircle(endKnob.x, endKnob.y, knobRadius, paint);
    }

    boolean touch(View target, MotionEvent event) {
        if (target != panel) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (!locate()) return false;
            float x = event.getX(), y = event.getY();
            float left = PointF.length(startKnob.x - x, startKnob.y - y);
            float right = PointF.length(endKnob.x - x, endKnob.y - y);
            if (Math.min(left, right) > 24 * density) return false;
            dragging = left <= right ? startKnob : endKnob;
            grabX = x - dragging.x;
            grabY = y - dragging.y;
            downX = event.getRawX();
            downY = event.getRawY();
            moved = false;
            panel.getParent().requestDisallowInterceptTouchEvent(true);
            return true;
        }
        if (dragging == null) return false;
        if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            rawX = event.getRawX();
            rawY = event.getRawY();
            moved |= Math.hypot(rawX - downX, rawY - downY) > slop;
            if (moved) {
                updateEndpoint();
                panel.removeCallbacks(scrollFrame);
                if (action == MotionEvent.ACTION_MOVE && edgeStep() != 0) panel.postOnAnimation(scrollFrame);
            }
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) release();
        return true;
    }

    private void updateEndpoint() {
        if (!locate()) return;
        boolean first = dragging == startKnob;
        panel.getLocationOnScreen(screen);
        Layout layout = text.getLayout();
        int currentLine = layout.getLineForOffset(first ? start : end - 1);
        float lineHeight = layout.getLineBottom(currentLine) - layout.getLineTop(currentLine);
        float y = rawY - screen[1] - grabY - knobRadius - lineHeight * .5f - textBounds.top;
        int line = layout.getLineForVertical(Math.round(y));
        boolean rtl = layout.isRtlCharAt(first ? start : end - 1);
        float x = rawX - screen[0] - grabX + (first != rtl ? knobRadius : -knobRadius) - textBounds.left;
        int offset = layout.getOffsetForHorizontal(line, x);
        if (first) {
            if (!characters.isBoundary(offset)) offset = characters.preceding(offset);
            start = Math.min(offset, characters.preceding(end));
        } else {
            if (!characters.isBoundary(offset)) offset = characters.following(offset);
            end = Math.max(offset, characters.following(start));
        }
        invalidateSelf();
    }

    private int edgeStep() {
        scroll.getLocationOnScreen(screen);
        float y = rawY - screen[1];
        if (y < 28 * density && visible.top > 0) return -Math.round(8 * density);
        if (y > scroll.getHeight() - 28 * density && visible.bottom < panel.getHeight()) return Math.round(8 * density);
        return 0;
    }

    private void scrollWhileDragging() {
        if (dragging == null) return;
        int step = edgeStep();
        if (step == 0) return;
        int before = scroll.getScrollY();
        scroll.scrollBy(0, step);
        if (scroll.getScrollY() == before) return;
        updateEndpoint();
        panel.postOnAnimation(scrollFrame);
    }

    private void release() {
        if (dragging == null) return;
        dragging = null;
        panel.removeCallbacks(scrollFrame);
        if (panel.getParent() != null) panel.getParent().requestDisallowInterceptTouchEvent(false);
    }

    void close() {
        release();
        panel.removeOnLayoutChangeListener(resize);
        if (panel.getViewTreeObserver().isAlive()) panel.getViewTreeObserver().removeOnScrollChangedListener(this);
        panel.getOverlay().remove(this);
    }

    @Override public void onScrollChanged() { invalidateSelf(); }
    @Override public void setAlpha(int alpha) {}
    @Override public void setColorFilter(ColorFilter filter) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
