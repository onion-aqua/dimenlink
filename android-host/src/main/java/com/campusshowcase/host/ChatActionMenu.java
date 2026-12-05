package com.campusshowcase.host;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Activity-window menu. The underlying page keeps ownership of selection gestures. */
final class ChatActionMenu extends FrameLayout implements ViewTreeObserver.OnPreDrawListener,
        View.OnAttachStateChangeListener {
    private static final int INK = 0xff163b35;
    private final View page;
    private final View anchor, target;
    private final Menu menu;
    private final Runnable onDismiss;
    private final FrameLayout host, surface;
    private final LinearLayout rows;
    private final Rect viewport = new Rect(), bubble = new Rect(), handleArea = new Rect(), frame = new Rect();
    private final Rect end = new Rect();
    private final RectF shape = new RectF();
    private final Path clip = new Path();
    private final int[] screen = new int[2], rootScreen = new int[2], anchorScreen = new int[2];
    private final float rawX, rawY;
    private float offsetX, offsetY, originX, originY, progress;
    private final int columns, preferredWidth, preferredHeight;
    private int measuredWidth, measuredHeight;
    private boolean positioned, closed, performing;
    private ValueAnimator animation;

    static void show(View page, View anchor, Menu menu, GlassUi glass, int columns, float rawX, float rawY,
                     Runnable onDismiss) {
        dismiss(page);
        FrameLayout host = page.getRootView().findViewById(android.R.id.content);
        if (host == null || !anchor.isAttachedToWindow() || !page.isAttachedToWindow() || !menu.hasVisibleItems()) {
            if (onDismiss != null) onDismiss.run();
            return;
        }
        ChatActionMenu layer = new ChatActionMenu(page, anchor, menu, glass, host, columns, rawX, rawY, onDismiss);
        host.addView(layer, new LayoutParams(-1, -1));
        page.addOnAttachStateChangeListener(layer);
        anchor.addOnAttachStateChangeListener(layer);
        layer.getViewTreeObserver().addOnPreDrawListener(layer);
    }

    static boolean dismiss(View page) {
        FrameLayout host = page.getRootView().findViewById(android.R.id.content);
        if (host == null) return false;
        for (int i = host.getChildCount() - 1; i >= 0; i--) {
            if (host.getChildAt(i) instanceof ChatActionMenu layer && layer.page == page) {
                layer.close();
                return true;
            }
        }
        return false;
    }

    static MenuItem addBubbleItem(Menu menu, Context context, GlassUi glass, int titleId, String glyph, Runnable click) {
        var cell = new LinearLayout(context);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(pixels(context, 2), pixels(context, 8), pixels(context, 2), pixels(context, 5));
        int edge = pixels(context, 22);
        var icon = new LinearLayout.LayoutParams(edge, edge);
        icon.bottomMargin = pixels(context, 3);
        cell.addView(glass.glyph(glyph, INK), icon);
        String title = context.getString(titleId);
        var caption = new TextView(context);
        glass.text(caption, 12, INK);
        caption.setText(title);
        caption.setLines(2);
        caption.setEllipsize(TextUtils.TruncateAt.END);
        caption.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        caption.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        cell.addView(caption, new LinearLayout.LayoutParams(-1, -2));
        return addMenuItem(menu, glass, title, cell, click);
    }

    static MenuItem addListItem(Menu menu, Context context, GlassUi glass, int titleId, String glyph, Runnable click) {
        var line = new LinearLayout(context);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(pixels(context, 48));
        line.setPaddingRelative(pixels(context, 16), pixels(context, 4), pixels(context, 16), pixels(context, 4));
        int edge = pixels(context, 22);
        var icon = new LinearLayout.LayoutParams(edge, edge);
        icon.setMarginEnd(pixels(context, 14));
        line.addView(glass.glyph(glyph, INK), icon);
        String title = context.getString(titleId);
        var label = new TextView(context);
        glass.text(label, 16, INK);
        label.setText(title);
        line.addView(label, new LinearLayout.LayoutParams(-2, -2));
        return addMenuItem(menu, glass, title, line, click);
    }

    private static MenuItem addMenuItem(Menu menu, GlassUi glass, String title, View cell, Runnable click) {
        int highlight = glass.dark ? 0x40ffffff : 0x30163b35;
        cell.setBackground(new RippleDrawable(ColorStateList.valueOf(highlight), null, new ColorDrawable(0xffffffff)));
        return menu.add(0, menu.size() + 1, 0, title).setActionView(cell).setOnMenuItemClickListener(item -> {
            click.run();
            return true;
        });
    }

    private static int pixels(Context context, int dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    private ChatActionMenu(View page, View anchor, Menu menu, GlassUi glass, FrameLayout host,
                           int columns, float rawX, float rawY, Runnable onDismiss) {
        super(page.getContext());
        this.page = page;
        this.anchor = anchor;
        this.menu = menu;
        this.host = host;
        this.columns = columns;
        this.rawX = rawX;
        this.rawY = rawY;
        this.onDismiss = onDismiss;
        // The pressed-line marker in a tall bubble is a one-pixel child of the bubble.
        target = anchor.getWidth() <= 1 && anchor.getHeight() <= 1 && anchor.getParent() instanceof View parent
                ? parent : anchor;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        surface = glass.panel(16, 0xe6f6fff9);
        surface.setPivotX(0);
        surface.setPivotY(0);
        surface.setClickable(true);
        rows = new LinearLayout(getContext());
        rows.setOrientation(LinearLayout.VERTICAL);
        int inset = columns > 1 ? dp(4) : 0;
        rows.setPadding(inset, dp(4), inset, dp(4));
        LinearLayout row = rows;
        int index = 0;
        for (int i = 0; i < menu.size(); i++) {
            MenuItem item = menu.getItem(i);
            if (!item.isVisible()) continue;
            if (columns > 1 && index % columns == 0) {
                row = new LinearLayout(getContext());
                row.setWeightSum(columns);
                rows.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            addItem(row, item, glass);
            index++;
        }
        rows.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
        preferredWidth = columns > 1 ? dp(392) : Math.max(dp(160), rows.getMeasuredWidth());
        preferredHeight = rowsHeight(preferredWidth);
        ScrollView scroll = new ScrollView(getContext());
        scroll.setFillViewport(false);
        scroll.addView(rows);
        surface.addView(scroll, new LayoutParams(-1, -1));
        addView(surface);
    }

    private void addItem(LinearLayout container, MenuItem item, GlassUi glass) {
        View row = item.getActionView();
        if (row == null) {
            TextView label = new TextView(getContext());
            glass.text(label, 16, 0xff193b33);
            label.setText(item.getTitle());
            label.setGravity(Gravity.CENTER_VERTICAL);
            label.setPadding(dp(14), 0, dp(14), 0);
            label.setCompoundDrawablesRelativeWithIntrinsicBounds(item.getIcon(), null, null, null);
            label.setCompoundDrawablePadding(dp(8));
            row = label;
        } else if (row.getParent() instanceof ViewGroup previous) {
            previous.removeView(row);
        }
        row.setMinimumHeight(Math.max(dp(48), row.getMinimumHeight()));
        row.setContentDescription(item.getTitle());
        row.setFocusable(true);
        row.setOnClickListener(v -> activate(item));
        row.setEnabled(item.isEnabled());
        if (!item.isEnabled()) row.setAlpha(.5f);
        container.addView(row, columns > 1 ? new LinearLayout.LayoutParams(0, -2, 1)
                : new LinearLayout.LayoutParams(-1, -2));
    }

    private void activate(MenuItem item) {
        if (closed || performing) return;
        performing = true;
        try {
            menu.performIdentifierAction(item.getItemId(), 0);
        } finally {
            performing = false;
            if (closed) notifyDismissed(); // The action may synchronously leave the page.
            else close();
        }
    }

    private void close() {
        if (closed) return;
        closed = true;
        if (animation != null) animation.cancel();
        if (getViewTreeObserver().isAlive()) getViewTreeObserver().removeOnPreDrawListener(this);
        page.removeOnAttachStateChangeListener(this);
        anchor.removeOnAttachStateChangeListener(this);
        if (getParent() == host) host.removeView(this);
        if (!performing) notifyDismissed();
    }

    private void notifyDismissed() {
        if (onDismiss != null) onDismiss.run();
    }

    @Override public void onViewAttachedToWindow(View v) {}
    @Override public void onViewDetachedFromWindow(View v) { close(); }

    @Override protected void onMeasure(int width, int height) {
        setMeasuredDimension(MeasureSpec.getSize(width), MeasureSpec.getSize(height));
    }

    // The pre-draw pass lays out the surface using final window and anchor coordinates.
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {}

    @Override public boolean onPreDraw() {
        if (closed) return true;
        getLocationOnScreen(screen);
        getRootView().getLocationOnScreen(rootScreen);
        if (!visibleBounds(page, viewport) || !visibleBounds(target, bubble)) {
            close();
            return true;
        }
        getWindowVisibleDisplayFrame(frame);
        frame.offset(-screen[0], -screen[1]);
        if (!viewport.intersect(frame) || !bubble.intersect(viewport)) {
            close();
            return true;
        }
        anchor.getLocationOnScreen(anchorScreen);
        if (!positioned) {
            offsetX = Float.isFinite(rawX) ? rawX - anchorScreen[0] : anchor.getWidth() * .5f;
            offsetY = Float.isFinite(rawY) ? rawY - anchorScreen[1] : anchor.getHeight() * .5f;
        }
        originX = clamp(anchorScreen[0] + offsetX - screen[0], bubble.left, bubble.right);
        originY = clamp(anchorScreen[1] + offsetY - screen[1], bubble.top, bubble.bottom);
        viewport.inset(dp(6), dp(6));
        if (viewport.isEmpty()) { close(); return true; }
        place();
        boolean first = !positioned;
        positioned = true;
        if (first) {
            if (ValueAnimator.areAnimatorsEnabled()) {
                animation = ValueAnimator.ofFloat(0f, 1f);
                animation.setDuration(300);
                animation.setInterpolator(new PathInterpolator(.22f, .68f, .15f, 1f));
                animation.addUpdateListener(a -> {
                    progress = (float) a.getAnimatedValue();
                    transform();
                    invalidate();
                });
                animation.start();
            } else progress = 1f;
        }
        transform();
        return true;
    }

    private boolean visibleBounds(View view, Rect rect) {
        if (!view.isShown() || !view.getGlobalVisibleRect(rect)) return false;
        rect.offset(rootScreen[0] - screen[0], rootScreen[1] - screen[1]);
        return true;
    }

    private int rowsHeight(int width) {
        if (measuredWidth != width) {
            rows.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED);
            measuredWidth = width;
            measuredHeight = rows.getMeasuredHeight();
        }
        return measuredHeight;
    }

    private void place() {
        handleArea.set(bubble);
        handleArea.inset(-dp(24), -dp(28));
        int above = handleArea.top - viewport.top, below = viewport.bottom - handleArea.bottom;
        int left = handleArea.left - viewport.left, right = viewport.right - handleArea.right;
        int width = Math.min(preferredWidth, viewport.width());
        int height = Math.min(width == preferredWidth ? preferredHeight : rowsHeight(width), viewport.height());
        int x, y;
        int verticalSpace = Math.max(above, below);
        int sideMinimum = verticalSpace < dp(48) ? dp(96) : dp(144);
        if (columns > 1) {
            boolean up = above >= height || (below < height && above >= below);
            x = Math.round(originX - width * .5f);
            y = up ? handleArea.top - height : handleArea.bottom;
        } else if (verticalSpace < height && Math.max(left, right) >= Math.min(width, sideMinimum)) {
            width = Math.min(width, Math.max(left, right));
            height = Math.min(rowsHeight(width), viewport.height());
            x = left > right ? handleArea.left - width : handleArea.right;
            y = Math.round(originY - height * .5f);
        } else {
            boolean up = above >= height || (below < height && above >= below);
            int space = up ? above : below;
            // A viewport-sized bubble can leave only the header or composer for a scrolling menu.
            // Use that entire strip before allowing a single row to overlap the bubble edge.
            int available = space >= dp(48) ? space : up ? bubble.top - viewport.top : viewport.bottom - bubble.bottom;
            height = Math.min(height, Math.max(dp(48), available));
            y = up ? Math.max(viewport.top, handleArea.top - height)
                    : Math.min(viewport.bottom - height, handleArea.bottom);
            x = Math.round(originX - width * .5f);
        }
        x = Math.round(clamp(x, viewport.left, viewport.right - width));
        y = Math.round(clamp(y, viewport.top, viewport.bottom - height));
        end.set(x, y, x + width, y + height);
        if (surface.getWidth() != width || surface.getHeight() != height || surface.isLayoutRequested()) {
            surface.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
            surface.layout(0, 0, width, height);
        }
    }

    private void transform() {
        float t = progress, seed = dp(7);
        float cx = originX + (end.exactCenterX() - originX) * t;
        float cy = originY + (end.exactCenterY() - originY) * t;
        float halfW = seed + (end.width() * .5f - seed) * t;
        float halfH = seed + (end.height() * .5f - seed) * t;
        if (shape.left != cx - halfW || shape.top != cy - halfH || shape.right != cx + halfW || shape.bottom != cy + halfH) {
            shape.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH);
            float radius = seed + (dp(16) - seed) * t;
            clip.rewind();
            clip.addRoundRect(shape, radius, radius, Path.Direction.CW);
            invalidate();
        }
        float scale = .84f + .16f * t;
        surface.setScaleX(scale);
        surface.setScaleY(scale);
        surface.setTranslationX(cx - end.width() * scale * .5f);
        surface.setTranslationY(cy - end.height() * scale * .5f);
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        if (!positioned || closed) return;
        int save = canvas.save();
        canvas.clipPath(clip);
        super.dispatchDraw(canvas);
        canvas.restoreToCount(save);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            float x = event.getX(), y = event.getY();
            // BubbleSelection draws and hit-tests its handles inside the bubble. Returning false
            // on DOWN leaves the complete pointer stream, including drags outside it, with the page.
            boolean inside = positioned && shape.contains(x, y);
            if (bubble.contains((int) x, (int) y) && (columns == 1 || !inside)) return false;
            if (!inside) {
                post(this::close);
                return false;
            }
        }
        return super.dispatchTouchEvent(event);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(value, max));
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
