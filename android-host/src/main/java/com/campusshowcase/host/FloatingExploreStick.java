package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;

final class FloatingExploreStick extends View {
    interface Listener {
        void change(float x, float y, boolean active);
    }

    private final Listener listener;
    private final Drawable base, thumb;
    private final float density;
    private int pointer = -1;
    private float originX, originY, centerX, centerY, radius, x, y;

    FloatingExploreStick(Context context, GlassUi glass, Listener listener) {
        super(context);
        this.listener = listener;
        density = getResources().getDisplayMetrics().density;
        base = glass.controlDrawable(this, glass.dark ? 0x9a32333e : 0x85e4eff3);
        thumb = glass.controlDrawable(this, glass.dark ? 0xe0d0e4ef : 0xefeef9ff);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setEnabled(false);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            pointer = event.getPointerId(0);
            originX = event.getX();
            originY = event.getY();
            float inset = 2 * density;
            radius = Math.min(47 * density, Math.min(getWidth(), getHeight()) * .5f - inset);
            centerX = clamp(originX, radius + inset, getWidth() - radius - inset);
            centerY = clamp(originY, radius + inset, getHeight() - radius - inset);
            listener.change(0, 0, true);
            invalidate();
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL ||
                (action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == pointer)) {
            release();
        } else if (action == MotionEvent.ACTION_MOVE && pointer != -1) {
            int index = event.findPointerIndex(pointer);
            if (index < 0) release();
            else move(event.getX(index) - originX, originY - event.getY(index));
        }
        return true;
    }

    private void move(float dx, float dy) {
        float range = radius * .58f;
        float dead = 5 * density;
        float length = (float) Math.hypot(dx, dy);
        float strength = clamp((length - dead) / (range - dead), 0, 1);
        float scale = strength > 0 ? strength / length : 0;
        float nextX = dx * scale;
        float nextY = dy * scale;
        if (x == nextX && y == nextY) return;
        x = nextX;
        y = nextY;
        listener.change(x, y, true);
        invalidate();
    }

    void release() {
        if (pointer == -1) return;
        pointer = -1;
        x = y = 0;
        listener.change(0, 0, false);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (pointer == -1) return;
        circle(canvas, base, centerX, centerY, radius);
        float range = radius * .58f;
        circle(canvas, thumb, centerX + x * range, centerY - y * range, radius * .36f);
    }

    private static void circle(Canvas canvas, Drawable drawable, float x, float y, float radius) {
        drawable.setBounds(Math.round(x - radius), Math.round(y - radius),
                Math.round(x + radius), Math.round(y + radius));
        drawable.draw(canvas);
    }

    private static float clamp(float value, float low, float high) {
        return Math.max(low, Math.min(high, value));
    }

    @Override protected void onDetachedFromWindow() {
        release();
        super.onDetachedFromWindow();
    }
}
