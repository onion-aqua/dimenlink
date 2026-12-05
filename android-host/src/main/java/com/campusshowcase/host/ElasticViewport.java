package com.campusshowcase.host;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ListView;
import android.widget.ScrollView;

/** A fixed clip around a native scroller. Only the foreground participates in the stretch. */
final class ElasticViewport extends FrameLayout {
    private static final float MAX_STRETCH = .045f;
    private static final float MAX_SHIFT_DP = 3f;
    private final ViewGroup scroll;
    private final boolean horizontal;
    private final int slop;
    private final ValueAnimator rebound = new ValueAnimator();
    private float down, acrossDown, previous, pull;
    private boolean alongAxis, crossAxis, touching;

    static ElasticViewport wrap(ViewGroup scroll) {
        return new ElasticViewport(scroll);
    }

    private ElasticViewport(ViewGroup scroll) {
        super(scroll.getContext());
        this.scroll = scroll;
        horizontal = scroll instanceof HorizontalScrollView;
        slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        setClipChildren(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        addView(scroll, new LayoutParams(-1, -1));
        rebound.setDuration(240);
        rebound.setInterpolator(new DecelerateInterpolator(1.7f));
        rebound.addUpdateListener(a -> stretch((float) a.getAnimatedValue()));
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        float axis = horizontal ? event.getX() : event.getY();
        float across = horizontal ? event.getY() : event.getX();
        if (action == MotionEvent.ACTION_DOWN) {
            reset();
            touching = true;
            previous = down = axis;
            acrossDown = across;
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            touching = false;
            release();
        } else if (action == MotionEvent.ACTION_MOVE && touching) {
            if (!alongAxis && !crossAxis) {
                float along = axis - down, acrossDistance = Math.abs(across - acrossDown);
                if (Math.max(Math.abs(along), acrossDistance) > slop) {
                    alongAxis = Math.abs(along) > acrossDistance;
                    crossAxis = !alongAxis;
                    previous = down + Math.copySign(slop, along);
                }
            }
            if (alongAxis) {
                float delta = axis - previous;
                previous = axis;
                if (delta != 0 && scroll.isShown() && !canScroll(delta > 0 ? -1 : 1)) {
                    rebound.cancel();
                    stretch(pull + delta);
                } else if (delta * pull < 0) {
                    release();
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            touching = false;
            release();
        }
        return super.dispatchTouchEvent(event);
    }

    private boolean canScroll(int direction) {
        if (scroll instanceof ListView list) return list.canScrollList(direction);
        return horizontal ? scroll.canScrollHorizontally(direction) : scroll.canScrollVertically(direction);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        // A short form has no native scroll range. Cancel its row click once a real drag begins.
        return event.getActionMasked() == MotionEvent.ACTION_MOVE && touching && alongAxis
                && !canScroll(-1) && !canScroll(1);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        return true;
    }

    private void stretch(float distance) {
        View foreground = scroll instanceof ListView ? scroll : scroll.getChildAt(0);
        if (foreground == null) return;
        int size = horizontal ? getWidth() : getHeight();
        if (size <= 0) return;
        pull = Math.max(-size, Math.min(size, distance));
        float fraction = Math.abs(pull) / size;
        float strain = 1f - (float) Math.pow(1f - fraction, 1.4);
        float scale = 1f + MAX_STRETCH * strain;
        float shift = Math.copySign(MAX_SHIFT_DP * getResources().getDisplayMetrics().density * strain, pull);
        // Express the fixed viewport edge in the scrolled child's local coordinates.
        if (horizontal) {
            foreground.setPivotX(scroll.getScrollX() - foreground.getLeft() + (pull < 0 ? size : 0));
            foreground.setScaleX(scale);
            foreground.setTranslationX(shift);
        } else {
            float origin = foreground == scroll ? 0 : scroll.getScrollY() - foreground.getTop();
            foreground.setPivotY(origin + (pull < 0 ? size : 0));
            foreground.setScaleY(scale);
            foreground.setTranslationY(shift);
        }
    }

    private void release() {
        if (pull == 0 || rebound.isRunning()) return;
        rebound.setFloatValues(pull, 0f);
        rebound.start();
    }

    private void reset() {
        rebound.cancel();
        if (pull != 0) stretch(0);
        touching = alongAxis = crossAxis = false;
    }

    @Override protected void onDetachedFromWindow() {
        reset();
        super.onDetachedFromWindow();
    }

    // The framework reports the unused part of a fling here, including for recycled ListView rows.
    private static void impact(View scroll, boolean touch, int next, int range) {
        if (touch || !(scroll.getParent() instanceof ElasticViewport viewport)
                || viewport.touching || viewport.rebound.isRunning()) return;
        int excess = next - Math.max(0, Math.min(next, range));
        if (excess != 0) {
            viewport.stretch(-2f * excess);
            viewport.release();
        }
    }

    static ScrollView vertical(Context context) {
        return new ScrollView(context) {
            @Override protected boolean overScrollBy(int dx, int dy, int x, int y, int rx, int ry,
                                                      int mx, int my, boolean touch) {
                impact(this, touch, y + dy, ry);
                return super.overScrollBy(dx, dy, x, y, rx, ry, mx, my, touch);
            }
        };
    }

    static HorizontalScrollView horizontal(Context context) {
        return new HorizontalScrollView(context) {
            @Override protected boolean overScrollBy(int dx, int dy, int x, int y, int rx, int ry,
                                                      int mx, int my, boolean touch) {
                impact(this, touch, x + dx, rx);
                return super.overScrollBy(dx, dy, x, y, rx, ry, mx, my, touch);
            }
        };
    }

    static ListView list(Context context) {
        return new ListView(context) {
            @Override protected boolean overScrollBy(int dx, int dy, int x, int y, int rx, int ry,
                                                      int mx, int my, boolean touch) {
                impact(this, touch, y + dy, ry);
                return super.overScrollBy(dx, dy, x, y, rx, ry, mx, my, touch);
            }
        };
    }
}
