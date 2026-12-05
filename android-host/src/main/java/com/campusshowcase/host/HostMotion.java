package com.campusshowcase.host;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.StateListAnimator;
import android.animation.ValueAnimator;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;

/** Motion for native host content. Call on the UI thread. */
public final class HostMotion {
    private static final DecelerateInterpolator EASE = new DecelerateInterpolator(1.5f);

    private HostMotion() {}

    /** Run after layout, before the next frame of this attached view. */
    static void beforeDraw(View view, Runnable action) {
        if (!view.isAttachedToWindow()) return;
        class Once implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
            final ViewTreeObserver tree = view.getViewTreeObserver();

            void remove() {
                if (tree.isAlive()) tree.removeOnPreDrawListener(this);
                view.removeOnAttachStateChangeListener(this);
            }

            @Override public boolean onPreDraw() {
                remove();
                action.run();
                return true;
            }

            @Override public void onViewDetachedFromWindow(View v) { remove(); }
            @Override public void onViewAttachedToWindow(View v) {}
        }
        var once = new Once();
        view.addOnAttachStateChangeListener(once);
        once.tree.addOnPreDrawListener(once);
    }

    /** Install on a plain button face or clickable row when building it. */
    public static void press(View face) {
        if (!ValueAnimator.areAnimatorsEnabled() || face.getStateListAnimator() != null
                || face.getForeground() instanceof GlassPress
                || face.getForeground() instanceof RippleDrawable || face.getBackground() instanceof RippleDrawable)
            return;
        var states = new StateListAnimator();
        states.addState(new int[]{android.R.attr.state_enabled, android.R.attr.state_pressed}, scale(.975f, 85));
        states.addState(new int[0], scale(1f, 140));
        face.setStateListAnimator(states);
    }

    private static ObjectAnimator scale(float target, long duration) {
        var motion = new ObjectAnimator();
        motion.setValues(
                PropertyValuesHolder.ofFloat(View.SCALE_X, target),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, target));
        motion.setDuration(duration);
        motion.setInterpolator(EASE);
        return motion;
    }

    /** Enter the new page once, after attaching its root to the host. */
    public static void page(View root) {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        float distance = 7 * root.getResources().getDisplayMetrics().density;
        root.setTranslationY(distance);
        root.setAlpha(.78f);
        root.animate().translationY(0).alpha(1).setStartDelay(0).setDuration(180).setInterpolator(EASE).start();
    }

    /** Reveal a newly inserted row or changed content region; leaves scroll transforms alone. */
    public static void content(View region) {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        if (region.getAlpha() < 1f) return;
        region.setAlpha(.68f);
        region.animate().alpha(1f).setStartDelay(0).setDuration(145).setInterpolator(EASE).start();
    }
}
