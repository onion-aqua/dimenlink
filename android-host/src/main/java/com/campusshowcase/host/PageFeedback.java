package com.campusshowcase.host;

import android.content.Context;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** In-flow feedback above the current page. The page and its controls stay interactive. */
final class PageFeedback extends LinearLayout {
    private final GlassUi glass;
    private final TextView status;
    private final FrameLayout result;
    private final Runnable hideStatus;

    PageFeedback(Context context, GlassUi glass) {
        super(context);
        this.glass = glass;
        setOrientation(VERTICAL);
        status = text("", 14);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(12), dp(4), dp(12), dp(4));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(status, -1, -2);
        result = glass.panel(16, 0xc8f4fff9);
        LayoutParams params = new LayoutParams(-1, -2);
        params.setMargins(dp(10), dp(3), dp(10), dp(3));
        addView(result, params);
        hideStatus = () -> status.setVisibility(GONE);
        clear();
    }

    void notice(String message) {
        removeCallbacks(hideStatus);
        status.setVisibility(VISIBLE);
        status.setText(message);
        int timeout = 4500;
        if (Build.VERSION.SDK_INT >= 29) timeout = getContext().getSystemService(AccessibilityManager.class)
                .getRecommendedTimeoutMillis(timeout, AccessibilityManager.FLAG_CONTENT_TEXT);
        postDelayed(hideStatus, timeout);
    }

    void present(String title, String message, String action, Runnable apply, String close, Runnable dismiss) {
        result.removeAllViews();
        LinearLayout body = new LinearLayout(getContext());
        body.setOrientation(VERTICAL);
        body.setPadding(dp(12), 0, dp(8), dp(6));
        LinearLayout bar = new LinearLayout(getContext());
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(text(title, 15), new LayoutParams(0, -2, 1));
        if (action != null) bar.addView(button(action, apply));
        bar.addView(button(close, dismiss));
        body.addView(bar);
        ScrollView scroll = new ScrollView(getContext()) {
            @Override protected void onMeasure(int width, int height) {
                int cap = Math.min(dp(168), MeasureSpec.getSize(height) / 3);
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST));
            }
        };
        TextView detail = text(message, 15);
        detail.setTextIsSelectable(true);
        scroll.addView(detail);
        body.addView(scroll, -1, -2);
        result.addView(body);
        result.setVisibility(VISIBLE);
        result.announceForAccessibility(title);
    }

    void clearResult() {
        result.setVisibility(GONE);
        result.removeAllViews();
    }

    boolean hasResult() { return result.getVisibility() == VISIBLE; }

    void clear() {
        removeCallbacks(hideStatus);
        hideStatus.run();
        clearResult();
    }

    private Button button(String title, Runnable action) {
        Button button = new Button(getContext(), null, android.R.attr.borderlessButtonStyle);
        button.setAllCaps(false);
        button.setText(title);
        glass.text(button, 14, 0xff185638);
        button.setMinWidth(dp(48));
        button.setMinHeight(dp(48));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private TextView text(String value, int size) {
        TextView view = new TextView(getContext());
        glass.text(view, size, 0xff173d34);
        view.setText(value);
        return view;
    }

    private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }
}
