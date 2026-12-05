package com.campusshowcase.host;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Typeface;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The capsule moves under stationary, independently accessible segment buttons. */
final class DockTabs extends FrameLayout implements Choreographer.FrameCallback {
    private final View capsule;
    private final LinearLayout row;
    private final int slop;
    private final Spring position = new Spring(1000f, 1f);
    private final Spring stretch = new Spring(250f, .6f);
    private int selected = -1;
    private int pressedTab = -1;
    private boolean dragging;
    private float downX, downY, target;
    private boolean scheduled;
    private long previousFrame;

    DockTabs(Context context, View capsule) {
        super(context);
        this.capsule = capsule;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setClipToPadding(false);
        capsule.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        capsule.setFocusable(false);
        capsule.setClickable(false);
        addView(capsule, new LayoutParams(1, -1, Gravity.LEFT | Gravity.TOP));

        row = new LinearLayout(context);
        row.setMotionEventSplittingEnabled(false);
        row.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(row, new LayoutParams(-1, -1));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void addTab(View glyph, int iconSize, TextView caption, Runnable open) {
        int index = row.getChildCount();
        LinearLayout button = new LinearLayout(getContext()) {
            @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }

            @Override public void setSelected(boolean selected) {
                super.setSelected(selected);
                setAlpha(selected ? 1f : .74f);
                caption.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
            }
        };
        button.setOrientation(LinearLayout.VERTICAL);
        button.setGravity(Gravity.CENTER);
        button.setFocusable(true);
        button.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        button.setContentDescription(caption.getText());
        if (glyph != null) {
            glyph.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            button.addView(glyph, new LinearLayout.LayoutParams(iconSize, iconSize));
        }
        caption.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        caption.setGravity(Gravity.CENTER);
        button.addView(caption, new LinearLayout.LayoutParams(-2, -2));
        button.setOnClickListener(v -> {
            boolean keyboardFocus = v.isFocused() && !v.isInTouchMode();
            open.run();
            if (keyboardFocus) v.requestFocus();
        });
        button.setOnTouchListener((v, event) -> touch(index, event));
        row.addView(button, new LinearLayout.LayoutParams(0, -1, 1));
    }

    void select(int index) {
        boolean initial = selected < 0;
        selected = index;
        pressedTab = -1;
        capsule.setPressed(false);
        target = index;
        for (int i = 0; i < row.getChildCount(); i++) row.getChildAt(i).setSelected(i == index);
        if (initial) position.snap(index);
        animateCapsule();
    }

    private boolean touch(int index, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressedTab = index;
                capsule.setPressed(true);
                downX = event.getX();
                downY = event.getY();
                dragging = false;
                target = index;
                animateCapsule();
                return true;
            case MotionEvent.ACTION_MOVE:
            case MotionEvent.ACTION_UP:
                if (pressedTab != index) return true;
                float dx = event.getX() - downX;
                float dy = event.getY() - downY;
                if (!dragging && Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx)) {
                    cancelPress();
                    return true;
                }
                if (Math.abs(dx) > slop) dragging = true;
                if (dragging) {
                    float tabWidth = (float) row.getWidth() / row.getChildCount();
                    float delta = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? -dx : dx;
                    target = clamp(index + delta / tabWidth, 0, row.getChildCount() - 1);
                }
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    int destination = Math.round(target);
                    pressedTab = -1;
                    capsule.setPressed(false);
                    target = destination;
                    if (!dragging || destination != selected) row.getChildAt(destination).performClick();
                }
                animateCapsule();
                return true;
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_DOWN:
                cancelPress();
                return true;
            default:
                return true;
        }
    }

    private void cancelPress() {
        pressedTab = -1;
        capsule.setPressed(false);
        target = selected;
        animateCapsule();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        super.onMeasure(widthSpec, heightSpec);
        if (row.getChildCount() > 0) {
            int width = Math.round((float) row.getMeasuredWidth() / row.getChildCount());
            capsule.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(row.getMeasuredHeight(), MeasureSpec.EXACTLY));
        }
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        placeCapsule();
    }

    private void placeCapsule() {
        int last = row.getChildCount() - 1;
        int width = capsule.getWidth(), height = capsule.getHeight();
        if (last < 1 || width == 0 || height == 0) return;
        float index = clamp(position.value, 0, last);
        float fraction = index / last;
        if (getLayoutDirection() == LAYOUT_DIRECTION_RTL) fraction = 1f - fraction;
        int span = row.getWidth() - width;
        capsule.setTranslationX(span * fraction);
        // Anchor the outer end in the first and last slots so the stretched rim stays visible.
        capsule.setPivotX(width * fraction);
        float speed = Math.min(1f, Math.abs(position.velocity) / 10f);
        float sx = 1f + stretch.value * (.14f + .10f * speed);
        float sy = 1f + stretch.value * (.10f - .08f * speed);
        capsule.setScaleX(Math.min(sx, (float) row.getWidth() / width));
        // At either rounded end stretch inward. Vertical clearance opens toward the middle.
        float clearance = Math.min(getPaddingTop(), getPaddingBottom()) * 2f;
        float interior = 2f * Math.min(fraction, 1f - fraction);
        capsule.setScaleY(Math.min(sy, 1f + clearance * interior / height));
    }

    private void animateCapsule() {
        if (!isLaidOut() || !isShown() || !ValueAnimator.areAnimatorsEnabled()) {
            position.snap(target);
            stretch.snap(0f);
            placeCapsule();
        } else if (!scheduled) {
            scheduled = true;
            previousFrame = 0;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    @Override public void doFrame(long time) {
        float dt = previousFrame == 0 ? 1f / 60f : Math.min(.032f, (time - previousFrame) * 1e-9f);
        previousFrame = time;
        float press = pressedTab >= 0 || Math.abs(target - position.value) > .05f ? 1f : 0f;
        // Small integration steps keep the drag and release springs stable across refresh rates.
        int steps = Math.max(1, (int) Math.ceil(dt * 120f));
        for (int i = 0; i < steps; i++) {
            position.advance(target, dt / steps);
            stretch.advance(press, dt / steps);
        }
        placeCapsule();
        scheduled = position.value != target || stretch.value != press ||
                (press != 0 && pressedTab < 0);
        if (scheduled) Choreographer.getInstance().postFrameCallback(this);
    }

    @Override protected void onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(this);
        scheduled = false;
        pressedTab = -1;
        capsule.setPressed(false);
        target = selected;
        position.snap(target);
        stretch.snap(0f);
        super.onDetachedFromWindow();
    }

    private static float clamp(float value, float min, float max) {
        return Math.min(max, Math.max(value, min));
    }

    private static final class Spring {
        final float stiffness, friction;
        float value, velocity;

        Spring(float stiffness, float dampingRatio) {
            this.stiffness = stiffness;
            friction = 2f * dampingRatio * (float) Math.sqrt(stiffness);
        }

        void advance(float goal, float dt) {
            velocity += (stiffness * (goal - value) - friction * velocity) * dt;
            value += velocity * dt;
            if (Math.abs(value - goal) < .001f && Math.abs(velocity) < .01f) snap(goal);
        }

        void snap(float goal) {
            value = goal;
            velocity = 0;
        }
    }
}
