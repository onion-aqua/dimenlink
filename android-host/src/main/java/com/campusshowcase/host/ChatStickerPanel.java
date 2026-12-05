package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;

final class ChatStickerPanel extends FrameLayout {
    private static final String SERIES_ORDER = "series_order";
    private final GlassUi glass;
    private final SharedPreferences preferences;
    private final List<ChatStickers.Pack> packs;
    private final Consumer<ChatStickers.Sticker> send;
    private final LinearLayout grid, dock;
    private final ScrollView scroller;
    private final HorizontalScrollView series;
    private ChatStickers.Pack selected;
    private boolean sending;

    ChatStickerPanel(Context context, GlassUi glass, List<ChatStickers.Pack> packs, String owner,
                     Consumer<ChatStickers.Sticker> send) {
        super(context);
        this.glass = glass;
        preferences = context.getSharedPreferences("chat_stickers", Context.MODE_PRIVATE);
        this.packs = orderPacks(packs, preferences.getString(SERIES_ORDER, ""));
        this.send = send;
        var surface = glass.panel(24, 0xe8f7faf4);
        surface.setClickable(true);
        addView(surface, new LayoutParams(-1, -1));
        var body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(7), dp(6), dp(7), dp(6));
        surface.addView(body, new LayoutParams(-1, -1));

        scroller = new ScrollView(context) {
            @Override public boolean shouldDelayChildPressedState() { return false; }
        };
        scroller.setFillViewport(false);
        scroller.setVerticalScrollBarEnabled(false);
        grid = new LinearLayout(context);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPaddingRelative(dp(3), 0, dp(3), dp(5));
        scroller.addView(grid, new ScrollView.LayoutParams(-1, -2));
        body.addView(scroller, new LinearLayout.LayoutParams(-1, 0, 1));

        var controls = glass.control(0xc7ffffff);
        var controlsSlot = new LinearLayout.LayoutParams(-1, dp(60));
        controlsSlot.topMargin = dp(4);
        body.addView(controls, controlsSlot);
        series = new HorizontalScrollView(context);
        series.setHorizontalScrollBarEnabled(false);
        dock = new LinearLayout(context);
        dock.setGravity(Gravity.CENTER_VERTICAL);
        dock.setPaddingRelative(dp(4), 0, dp(4), 0);
        series.addView(dock, new HorizontalScrollView.LayoutParams(-2, -1));
        controls.addView(series, new LayoutParams(-1, -1));
        for (var pack : this.packs) {
            final var tab = new LinearLayout(context);
            tab.setOrientation(LinearLayout.VERTICAL);
            tab.setGravity(Gravity.CENTER);
            tab.setContentDescription(pack.name());
            tab.setFocusable(true);
            tab.setOnClickListener(v -> {
                if (pack.equals(selected)) return;
                select(pack);
                series.smoothScrollTo(tab.getLeft() - dp(4), 0);
            });
            tab.setOnLongClickListener(v -> {
                moveToFront(tab);
                return true;
            });
            var cover = new ImageView(context);
            cover.setScaleType(ImageView.ScaleType.FIT_CENTER);
            cover.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            ChatImages.loadSticker(cover, pack.stickers().get(0), 96, ignored -> {});
            tab.addView(cover, new LinearLayout.LayoutParams(dp(32), dp(32)));
            var name = caption(pack.name(), 10);
            name.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            tab.addView(name, new LinearLayout.LayoutParams(-1, -2));
            var slot = new LinearLayout.LayoutParams(dp(71), dp(52));
            slot.setMarginEnd(dp(8));
            dock.addView(tab, slot);
        }
        if (!this.packs.isEmpty()) select(this.packs.stream().filter(pack -> pack.id().equals(owner))
                .findFirst().orElse(this.packs.get(0)));
    }

    private static List<ChatStickers.Pack> orderPacks(List<ChatStickers.Pack> catalog, String savedOrder) {
        var remaining = new LinkedHashMap<String, ChatStickers.Pack>();
        for (var pack : catalog) remaining.put(pack.id(), pack);
        var order = new ArrayList<ChatStickers.Pack>(catalog.size());
        for (String id : savedOrder.split(",")) {
            var pack = remaining.remove(id);
            if (pack != null) order.add(pack);
        }
        var ai = remaining.remove(ChatStickers.AI);
        if (ai != null) order.add(ai);
        order.addAll(remaining.values());
        return order;
    }

    private void moveToFront(View tab) {
        int position = dock.indexOfChild(tab);
        if (position > 0) {
            var pack = packs.remove(position);
            packs.add(0, pack);
            dock.removeViewAt(position);
            dock.addView(tab, 0);
            var ids = new ArrayList<String>(packs.size());
            for (var item : packs) ids.add(item.id());
            preferences.edit().putString(SERIES_ORDER, String.join(",", ids)).apply();
        }
        series.post(() -> series.smoothScrollTo(0, 0));
    }

    private void select(ChatStickers.Pack pack) {
        if (pack.equals(selected)) return;
        selected = pack;
        for (int i = 0; i < packs.size(); i++) {
            View tab = dock.getChildAt(i);
            boolean active = packs.get(i).equals(pack);
            tab.setSelected(active);
            var fill = new GradientDrawable();
            fill.setCornerRadius(dp(16));
            fill.setColor(active ? (glass.dark ? 0x4d8daaf2 : 0x2b7390da) : 0);
            tab.setBackground(fill);
        }
        grid.removeAllViews();
        List<ChatStickers.Sticker> stickers = pack.stickers();
        for (int i = 0; i < stickers.size(); i += 4) {
            var row = new LinearLayout(getContext());
            row.setGravity(Gravity.CENTER_VERTICAL);
            grid.addView(row, new LinearLayout.LayoutParams(-1, -2));
            for (int j = i; j < i + 4; j++) {
                var slot = new LinearLayout.LayoutParams(0, dp(77), 1);
                slot.setMarginEnd(dp(4));
                if (j < stickers.size()) row.addView(tile(stickers.get(j)), slot);
                else row.addView(new View(getContext()), slot);
            }
        }
        scroller.scrollTo(0, 0);
    }

    private View tile(ChatStickers.Sticker sticker) {
        var cell = new LinearLayout(getContext());
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        String description = sticker.character().isEmpty() ? sticker.label() : sticker.character() + " · " + sticker.label();
        cell.setContentDescription(description);
        cell.setFocusable(true);
        var outline = new GradientDrawable();
        outline.setCornerRadius(dp(13));
        outline.setColor(glass.dark ? 0x2b72baff : 0x160088ff);
        outline.setStroke(dp(2), glass.dark ? 0xff72baff : 0xff0088ff);
        var states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, outline);
        states.addState(new int[]{}, new ColorDrawable(0x00000000));
        cell.setBackground(states);
        cell.setOnClickListener(v -> {
            if (!sending) send.accept(sticker);
        });
        cell.setOnLongClickListener(v -> true);
        cell.setHapticFeedbackEnabled(false);
        var image = new ImageView(getContext());
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        ChatImages.loadSticker(image, sticker, 160, ignored -> {});
        cell.addView(image, new LinearLayout.LayoutParams(-1, dp(57)));
        var label = caption(sticker.label(), 11);
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        cell.addView(label, new LinearLayout.LayoutParams(-1, -2));
        return cell;
    }

    void setSending(boolean working) { sending = working; }

    private TextView caption(String text, int size) {
        var label = new TextView(getContext());
        glass.text(label, size, 0xff264138);
        label.setText(text);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setGravity(Gravity.CENTER);
        label.setSingleLine();
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return label;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
