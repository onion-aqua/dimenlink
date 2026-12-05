package com.campusshowcase.host;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

class SecondaryPage extends LinearLayout {
    private final GlassUi glass;
    final LinearLayout body;
    final FrameLayout stage;
    final View viewport;
    private ModelLoadingView loading;

    SecondaryPage(Context context, GlassUi glass, String title, Runnable back) {
        super(context);
        this.glass = glass;
        setOrientation(VERTICAL);
        setPadding(dp(12), dp(6), dp(12), dp(4));
        addView(new DetailHeader(context, glass, title, "", back, null), new LayoutParams(-1, -2));
        ScrollView scroll = ElasticViewport.vertical(context);
        scroll.setVerticalScrollBarEnabled(false);
        body = new LinearLayout(context);
        body.setPadding(0, dp(12), 0, dp(8));
        body.setOrientation(VERTICAL);
        scroll.addView(body);
        viewport = ElasticViewport.wrap(scroll);
        stage = new FrameLayout(context);
        stage.addView(viewport, new FrameLayout.LayoutParams(-1, -1));
        addView(stage, new LayoutParams(-1, 0, 1));
    }

    void startLoading(int label) {
        if (loading != null) return;
        loading = new ModelLoadingView(getContext(), glass, label);
        viewport.setVisibility(GONE);
        stage.addView(loading, new FrameLayout.LayoutParams(-1, -1));
    }

    void updateLoading(int label) {
        if (loading != null) loading.setStatus(getContext().getString(label));
    }

    void finishLoading() {
        var waiting = loading;
        if (waiting == null) return;
        loading = null;
        viewport.setVisibility(VISIBLE);
        waiting.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        waiting.finish(() -> stage.removeView(waiting));
    }

    View action(String title, Runnable callback) {
        FrameLayout tile = glass.panel(GlassUi.PILL, 0xa2ffffff);
        TextView label = new TextView(getContext());
        label.setText(title);
        label.setPadding(dp(16), dp(11), dp(40), dp(11));
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setMinHeight(dp(54));
        glass.text(label, 16, 0xff163b35);
        tile.addView(label, new FrameLayout.LayoutParams(-1, -2));
        FrameLayout.LayoutParams disclosure = new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.END | Gravity.CENTER_VERTICAL);
        disclosure.setMarginEnd(dp(14));
        tile.addView(glass.glyph("chevron", 0xff48645a), disclosure);
        tile.setOnClickListener(view -> callback.run());
        HostMotion.press(tile);
        tile.setFocusable(true);
        LayoutParams slot = new LayoutParams(-1, -2);
        slot.bottomMargin = dp(8);
        body.addView(tile, slot);
        return tile;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
