package com.campusshowcase.host;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.PathInterpolator;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

final class CharacterOptionsMenu extends FrameLayout {
    private static final int INK = 0xff163c32;
    private final View anchor;
    private final FrameLayout page, panel;
    private final LinearLayout rows;
    private final GlassUi glass;
    private final Runnable remove;
    private final int pageAccessibility, pageFocusability;
    private boolean opened, closing;
    private int menuWidth;

    CharacterOptionsMenu(View anchor, FrameLayout page, GlassUi glass, GlassScene scene, Runnable remove) {
        super(anchor.getContext());
        this.anchor = anchor;
        this.page = page;
        this.glass = glass;
        this.remove = remove;
        pageAccessibility = page.getImportantForAccessibility();
        pageFocusability = page.getDescendantFocusability();
        setClickable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);

        View outside = new View(getContext());
        outside.setBackgroundColor(glass.dark ? 0x28000000 : 0x16000000);
        outside.setContentDescription(getContext().getString(R.string.host_ui_close_menu));
        outside.setFocusable(true);
        outside.setOnClickListener(v -> dismiss());
        addView(outside, new LayoutParams(MATCH_PARENT, MATCH_PARENT));

        // The live lens is a sibling of the recorded page so it can refract the portrait and text beneath it.
        int tint = 0xbcf6fff9;
        panel = scene != null
                ? scene.lens(glass.surfaceColor(tint, .8f), 22) : glass.panel(22, tint);
        menuWidth = dp(196);
        panel.setElevation(dp(6));
        panel.setClickable(true);
        panel.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (Build.VERSION.SDK_INT >= 28) setAccessibilityPaneTitle(getContext().getString(R.string.host_ui_more_options));

        Rect target = new Rect();
        anchor.getDrawingRect(target);
        page.offsetDescendantRectToMyCoords(anchor, target);
        boolean rtl = anchor.getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int edge = rtl ? target.left : page.getWidth() - target.right;
        LayoutParams slot = new LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP | Gravity.END);
        slot.setMargins(edge, target.bottom + dp(4), edge, dp(8));
        addView(panel, slot);

        ScrollView scroll = new ScrollView(getContext());
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackgroundColor(glass.surfaceColor(0x99f6fff9, .8f));
        rows = new LinearLayout(getContext());
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(dp(6), dp(6), dp(6), dp(6));
        scroll.addView(rows, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        panel.addView(scroll, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
    }

    void action(String icon, String title, boolean opensPage, Runnable action) {
        Button row = new Button(getContext(), null, android.R.attr.borderlessButtonStyle);
        row.setText(title);
        row.setAllCaps(false);
        row.setStateListAnimator(null);
        row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        glass.text(row, 16, INK);
        row.setOnClickListener(v -> {
            if (closing) return;
            closing = true;
            remove.run();
            action.run();
        });
        addRow(row, icon, opensPage);
    }

    void toggle(String icon, String title, boolean checked, CompoundButton.OnCheckedChangeListener listener) {
        Switch control = LiquidControls.toggle(getContext(), glass);
        control.setText(title);
        control.setMinHeight(dp(48));
        control.setSwitchPadding(dp(6));
        control.setChecked(checked);
        control.setOnCheckedChangeListener(listener);
        glass.text(control, 16, INK);
        addRow(control, icon, false);
    }

    private void addRow(Button control, String icon, boolean opensPage) {
        FrameLayout row = new FrameLayout(getContext());
        int highlight = glass.dark ? 0x30ffffff : 0x241b704d;
        ColorStateList fill = new ColorStateList(new int[][] {
                {android.R.attr.state_pressed}, {android.R.attr.state_focused},
                {android.R.attr.state_selected}, {android.R.attr.state_checked}, {}
        }, new int[] {highlight, highlight, highlight, highlight, Color.TRANSPARENT});
        control.setBackground(new RippleDrawable(ColorStateList.valueOf(highlight),
                rowShape(fill), rowShape(ColorStateList.valueOf(Color.WHITE))));
        control.setPaddingRelative(dp(42), dp(5), dp(opensPage ? 32 : 8), dp(5));
        control.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
        menuWidth = Math.max(menuWidth, control.getMeasuredWidth() + rows.getPaddingLeft() + rows.getPaddingRight());
        row.addView(control, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        LayoutParams leading = new LayoutParams(dp(21), dp(21), Gravity.START | Gravity.CENTER_VERTICAL);
        leading.setMarginStart(dp(13));
        row.addView(glass.glyph(icon, INK), leading);
        if (opensPage) {
            LayoutParams trailing = new LayoutParams(dp(15), dp(15), Gravity.END | Gravity.CENTER_VERTICAL);
            trailing.setMarginEnd(dp(12));
            row.addView(glass.glyph("chevron", 0xff52695f), trailing);
        }
        rows.addView(row, MATCH_PARENT, WRAP_CONTENT);
    }

    private GradientDrawable rowShape(ColorStateList fill) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(GlassUi.PILL));
        return shape;
    }

    void divider() {
        View line = new View(getContext());
        line.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        line.setBackgroundColor(glass.dark ? 0x45ffffff : 0x40546b60);
        LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(MATCH_PARENT, 1);
        space.setMargins(dp(12), dp(3), dp(12), dp(3));
        rows.addView(line, space);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        page.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        page.setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        LayoutParams slot = (LayoutParams) panel.getLayoutParams();
        slot.width = Math.min(menuWidth, MeasureSpec.getSize(widthSpec) - slot.leftMargin - slot.rightMargin);
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        float halfAnchor = anchor.getWidth() * .5f;
        panel.setPivotX(getLayoutDirection() == LAYOUT_DIRECTION_RTL ? halfAnchor : panel.getWidth() - halfAnchor);
        panel.setPivotY(-dp(4) - anchor.getHeight() * .5f);
        if (opened || closing) return;
        opened = true;
        panel.setScaleX(.20f);
        panel.setScaleY(.12f);
        panel.setAlpha(0f);
        panel.animate().scaleX(1).scaleY(1).alpha(1).setDuration(230)
                .setInterpolator(new PathInterpolator(.18f, .85f, .22f, 1f)).start();
        if (!isInTouchMode()) rows.getChildAt(0).requestFocus();
    }

    void dismiss() {
        if (closing) return;
        closing = true;
        if (!opened) { remove.run(); return; }
        panel.animate().cancel();
        panel.animate().scaleX(.20f).scaleY(.12f).alpha(0f).setDuration(140)
                .setInterpolator(new PathInterpolator(.4f, 0f, .8f, .4f)).withEndAction(remove).start();
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        return closing || super.onInterceptTouchEvent(event);
    }

    @Override protected void onDetachedFromWindow() {
        closing = true;
        panel.animate().cancel();
        page.setImportantForAccessibility(pageAccessibility);
        page.setDescendantFocusability(pageFocusability);
        if (!isInTouchMode()) anchor.requestFocus();
        super.onDetachedFromWindow();
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
