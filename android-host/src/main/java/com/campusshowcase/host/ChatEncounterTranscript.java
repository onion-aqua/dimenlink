package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

final class ChatEncounterTranscript extends LinearLayout {
    private final GlassUi glass;
    private final String contactName;
    private boolean loaded, loading;

    ChatEncounterTranscript(Context context, GlassUi glass, String contactName) {
        super(context);
        this.glass = glass;
        this.contactName = contactName;
        setOrientation(VERTICAL);
        setPadding(0, dp(6), 0, 0);
        setVisibility(GONE);
    }

    boolean toggle(B6Client client, String branch, String card) {
        if (getVisibility() == VISIBLE) {
            setVisibility(GONE);
            return false;
        }
        setVisibility(VISIBLE);
        if (loaded || loading) {
            revealStart();
            return true;
        }
        if (client == null || branch.isEmpty() || card.isEmpty()) {
            showNotice(R.string.shell_memory_source_unavailable);
            return true;
        }
        showNotice(R.string.shell_memory_loading_original);
        loading = true;
        new Thread(() -> {
            JSONArray rows = null;
            try {
                String path = "/v1/branches/" + Uri.encode(branch) + "/encounters/" + Uri.encode(card);
                rows = client.json(path, null).getJSONArray("rows");
            } catch (Exception error) {
                android.util.Log.w("CampusChat", "Unable to read the saved encounter", error);
            }
            JSONArray result = rows;
            new Handler(Looper.getMainLooper()).post(() -> {
                loading = false;
                if (!isAttachedToWindow()) return;
                if (result == null) showNotice(R.string.shell_memory_source_unavailable);
                else {
                    loaded = true;
                    removeAllViews();
                    for (int i = 0; i < result.length(); i++) addLine(result.optJSONObject(i));
                    if (getChildCount() == 0) showNotice(R.string.world_encounter_no_lines);
                }
                if (getVisibility() == VISIBLE) revealStart();
            });
        }, "chat-encounter-transcript").start();
        return true;
    }

    private void addLine(JSONObject line) {
        if (line == null) return;
        boolean self = "player_input".equals(line.optString("type"));
        String speaker = self ? getContext().getString(R.string.chat_ui_me) : line.optString("speakerName");
        if (speaker.isBlank()) speaker = contactName;
        var body = new LinearLayout(getContext());
        body.setOrientation(VERTICAL);
        body.setPadding(dp(12), dp(7), dp(12), dp(8));
        body.addView(label(speaker, 11, 0xff45635b));
        body.addView(label(line.optString("text"), 15, 0xff163b35));
        var bubble = glass.panel(17, self ? 0xc2c5f5bc : 0xaaffffff);
        bubble.addView(body, new FrameLayout.LayoutParams(-2, -2));
        var layout = new LayoutParams(-2, -2);
        layout.gravity = self ? Gravity.END : Gravity.START;
        if (self) layout.setMarginStart(dp(26));
        else layout.setMarginEnd(dp(26));
        layout.bottomMargin = dp(5);
        addView(bubble, layout);
    }

    private void showNotice(int resource) {
        removeAllViews();
        var notice = label(getContext().getString(resource), 13, 0xff45635b);
        notice.setGravity(Gravity.CENTER);
        notice.setPadding(0, dp(6), 0, dp(6));
        addView(notice, new LayoutParams(-1, -2));
    }

    private void revealStart() {
        HostMotion.beforeDraw(this, () -> {
            if (getVisibility() == VISIBLE) requestRectangleOnScreen(
                    new Rect(0, 0, getWidth(), Math.min(dp(92), getHeight())), false);
        });
    }

    private TextView label(String value, int size, int color) {
        var text = new TextView(getContext());
        glass.text(text, size, color);
        text.setText(value);
        return text;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
