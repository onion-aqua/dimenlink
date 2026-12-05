package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Typeface;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import org.json.JSONObject;

final class CharacterStateHistoryPage extends SecondaryPage {
    interface Loader { void load(String filter, int offset, Conversation.Value<JSONObject> result); }

    private static final int INK = 0xff163b35, MUTED = 0xff45635b;
    private final GlassUi glass;
    private final Loader loader;
    private final LinearLayout entries;
    private String filter = "";

    CharacterStateHistoryPage(Context context, GlassUi glass, Runnable back, Loader loader) {
        super(context, glass, context.getString(R.string.state_ui_history), back);
        this.glass = glass;
        this.loader = loader;
        var dimensions = CharacterState.dimensions(context);
        View filterButton = action(context.getString(R.string.state_ui_all), () -> {});
        TextView selected = (TextView) ((android.widget.FrameLayout) filterButton).getChildAt(0);
        filterButton.setOnClickListener(anchor -> {
            var menu = new android.widget.PopupMenu(context, anchor);
            menu.getMenu().add(0, 0, 0, R.string.state_ui_all);
            for (int i = 0; i < dimensions.size(); i++)
                menu.getMenu().add(0, i + 1, i + 1, CharacterStateText.name(context, dimensions.get(i)));
            menu.setOnMenuItemClickListener(item -> {
                selected.setText(item.getTitle());
                filter = item.getItemId() == 0 ? "" : dimensions.get(item.getItemId() - 1).key();
                request(0);
                return true;
            });
            menu.show();
        });
        entries = new LinearLayout(context);
        entries.setOrientation(VERTICAL);
        body.addView(entries);
        request(0);
    }

    private void request(int offset) {
        String requestedFilter = filter;
        if (offset == 0) entries.removeAllViews();
        TextView loading = caption(getContext().getString(R.string.shell_loading), 14, MUTED);
        entries.addView(loading);
        loader.load(filter, offset, snapshot -> {
            if (!requestedFilter.equals(filter) || loading.getParent() != entries) return;
            entries.removeView(loading);
            var items = snapshot == null ? null : snapshot.optJSONArray("items");
            if (items == null || items.length() == 0) {
                entries.addView(caption(getContext().getString(items == null
                        ? R.string.state_ui_history_unavailable : R.string.state_ui_none), 14, MUTED));
                return;
            }
            for (int i = 0; i < items.length(); i++) {
                JSONObject change = items.optJSONObject(i);
                if (change != null) addChange(change);
            }
            int next = snapshot.optInt("next_offset", -1);
            if (next >= 0) {
                TextView more = caption(getContext().getString(R.string.state_ui_more), 15, INK);
                more.setMinHeight(dp(48));
                more.setOnClickListener(view -> { entries.removeView(more); request(next); });
                entries.addView(more);
            }
        });
    }

    private void addChange(JSONObject row) {
        var tile = glass.panel(20, 0xa2ffffff);
        var column = new LinearLayout(getContext());
        column.setOrientation(VERTICAL);
        column.setPadding(dp(14), dp(10), dp(14), dp(10));
        String dimension = CharacterState.dimensions(getContext()).stream()
                .filter(item -> item.key().equals(row.optString("dimension")))
                .map(item -> CharacterStateText.name(getContext(), item)).findFirst().orElse("");
        TextView title = caption(dimension + "  " + changeText(row), 16, INK);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        column.addView(title);
        column.addView(caption(time(row.optString("created_at")), 13, MUTED));
        column.addView(caption(row.optString("reason"), 14, INK));
        if (!row.optString("message").isEmpty()) {
            var excerpt = caption(getContext().getString(R.string.state_ui_message, row.optString("message")), 13, MUTED);
            excerpt.setMaxLines(3);
            excerpt.setEllipsize(android.text.TextUtils.TruncateAt.END);
            column.addView(excerpt);
        }
        tile.addView(column);
        var slot = new LinearLayout.LayoutParams(-1, -2);
        slot.bottomMargin = dp(8);
        entries.addView(tile, slot);
    }

    static String changeText(JSONObject change) {
        return change.optInt("previous_value") + " → " + change.optInt("current_value");
    }

    private static String time(String time) {
        try {
            return Instant.parse(time).atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        } catch (java.time.format.DateTimeParseException error) { return time; }
    }

    private TextView caption(String value, int size, int color) {
        var view = new TextView(getContext());
        view.setText(value);
        glass.text(view, size, color);
        view.setPadding(0, dp(4), 0, dp(4));
        return view;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
