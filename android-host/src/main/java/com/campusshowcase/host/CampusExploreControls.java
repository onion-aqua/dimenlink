package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

final class CampusExploreControls extends FrameLayout {
    private static final int INK = 0xff242d34;
    private static final int TINT = 0xe3f5f0e7;
    private final GlassUi glass;
    private final LinearLayout header;
    private final TextView status;
    private final View greet, wardrobe;
    private final int greeting;
    private final boolean livingWorld;
    private boolean ready, near;
    private final Runnable clearGreeting = this::updateStatus;

    CampusExploreControls(Context context, GlassUi glass, String place, int time, int greeting, Runnable exit,
                          Runnable greet, Runnable wardrobe, boolean livingWorld) {
        super(context);
        this.glass = glass;
        this.greeting = greeting;
        this.livingWorld = livingWorld;

        header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        var back = glass.navIcon("back", context.getString(R.string.explore_return_map), exit);
        header.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        var title = glass.panel(20, TINT);
        var titleContent = new LinearLayout(context);
        titleContent.setOrientation(LinearLayout.VERTICAL);
        titleContent.setGravity(Gravity.CENTER);
        titleContent.setPaddingRelative(dp(13), dp(7), dp(13), dp(7));
        var name = label(16, true);
        name.setText(place);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        titleContent.addView(name);
        if (time != 0) {
            var period = label(12, false);
            period.setText(time);
            titleContent.addView(period);
        }
        title.addView(titleContent, new LayoutParams(-2, -2, Gravity.CENTER));
        var titleArea = new FrameLayout(context);
        titleArea.addView(title, new LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL));
        var nameSlot = new LinearLayout.LayoutParams(0, -2, 1);
        nameSlot.setMarginStart(dp(10));
        header.addView(titleArea, nameSlot);
        var headerSlot = new LayoutParams(-1, -2, Gravity.TOP);
        headerSlot.setMargins(dp(14), dp(8), dp(14), 0);
        addView(header, headerSlot);

        var footer = new LinearLayout(context);
        if (livingWorld) footer.setVisibility(GONE);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setGravity(Gravity.END);
        var caption = glass.panel(16, TINT);
        status = label(14, false);
        status.setMaxWidth(dp(180));
        status.setPaddingRelative(dp(13), dp(6), dp(13), dp(6));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        caption.addView(status, new LayoutParams(-2, -2, Gravity.CENTER));
        footer.addView(caption, new LinearLayout.LayoutParams(-2, -2));

        var actions = row();
        this.greet = control(context.getString(R.string.explore_greet), R.string.explore_greet, greet);
        this.wardrobe = wardrobe == null ? null
                : control(context.getString(R.string.explore_try_outfit), R.string.explore_try_outfit, wardrobe);
        addButton(actions, this.greet, -2);
        if (this.wardrobe != null) addButton(actions, this.wardrobe, -2);
        addRow(footer, actions);

        var footerSlot = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
        footerSlot.setMargins(0, 0, dp(14), dp(14));
        addView(footer, footerSlot);
        updateControls();
    }

    LinearLayout navigation() { return header; }

    void setLandscape(boolean landscape) {
        header.setGravity(landscape ? Gravity.END | Gravity.CENTER_VERTICAL : Gravity.CENTER_VERTICAL);
    }

    void addOrientationAction(View action) {
        int touch = AppTheme.touchSize(getContext());
        var back = (LinearLayout.LayoutParams) header.getChildAt(0).getLayoutParams();
        back.width = back.height = touch;
        var slot = new LinearLayout.LayoutParams(touch, touch);
        slot.setMarginStart(dp(8));
        header.addView(action, 1, slot);
    }

    void addEncounterAction(View action) {
        var slot = new LinearLayout.LayoutParams(-2, dp(48));
        slot.setMarginStart(dp(8));
        header.addView(action, slot);
    }

    void setRoomReady() {
        ready = true;
        updateControls();
    }

    void setNear(boolean near) {
        if (this.near == near) return;
        this.near = near;
        updateControls();
    }

    void showGreeting() {
        status.setText(greeting);
        removeCallbacks(clearGreeting);
        postDelayed(clearGreeting, 4500);
    }

    private void updateControls() {
        greet.setVisibility(ready && near ? VISIBLE : GONE);
        if (wardrobe != null) wardrobe.setVisibility(ready && near ? VISIBLE : GONE);
        removeCallbacks(clearGreeting);
        if (!livingWorld) updateStatus();
    }

    private void updateStatus() {
        int message = near
                ? (wardrobe == null ? R.string.explore_classroom_near : R.string.explore_near_character)
                : R.string.explore_find_character;
        ((View) status.getParent()).setVisibility(ready ? VISIBLE : GONE);
        if (ready) status.setText(message);
    }

    private View control(String text, int description, Runnable click) {
        var button = glass.control(TINT);
        var caption = label(16, true);
        caption.setText(text);
        caption.setPaddingRelative(dp(10), 0, dp(10), 0);
        caption.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        button.addView(caption, new LayoutParams(-2, -1, Gravity.CENTER));
        button.setContentDescription(getContext().getString(description));
        button.setMinimumWidth(dp(48));
        button.setFocusable(true);
        button.setOnClickListener(view -> click.run());
        return button;
    }

    private LinearLayout row() {
        var row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER);
        return row;
    }

    private TextView label(int size, boolean bold) {
        var label = new TextView(getContext());
        glass.text(label, size, INK);
        label.setGravity(Gravity.CENTER);
        if (bold) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return label;
    }

    private void addRow(LinearLayout footer, LinearLayout row) {
        var slot = new LinearLayout.LayoutParams(-2, -2);
        slot.topMargin = dp(8);
        footer.addView(row, slot);
    }

    private void addButton(LinearLayout row, View view, int width) {
        var slot = new LinearLayout.LayoutParams(width, dp(48));
        if (row.getChildCount() > 0) slot.setMarginStart(dp(8));
        row.addView(view, slot);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(clearGreeting);
        super.onDetachedFromWindow();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
