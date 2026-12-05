package com.campusshowcase.host;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

class SettingsSubpage extends SecondaryPage {
    private static final int CARD_TINT = 0xa2ffffff;
    private static final int GROUP_INSET = 5;
    private final GlassUi glass;
    private FrameLayout lastCard, lastGroup;
    private LinearLayout groupedCards;

    SettingsSubpage(Context context, GlassUi glass, String title, Runnable back) {
        super(context, glass, title, back);
        this.glass = glass;
    }

    FrameLayout settingCard() {
        return glass.settingsPanel(17, CARD_TINT);
    }

    FrameLayout addSettingCard(LinearLayout parent, View content) {
        FrameLayout card = settingCard();
        card.addView(content, new FrameLayout.LayoutParams(-1, -2));
        if (parent != body) {
            parent.addView(card, cardSlot());
            return card;
        }

        View previous = body.getChildAt(body.getChildCount() - 1);
        if (lastGroup != null && previous == lastGroup) {
            appendGroupedCard(card);
        } else if (lastCard != null && previous == lastCard) {
            body.removeView(lastCard);
            lastGroup = glass.settingsPanel(22, CARD_TINT);
            int inset = dp(GROUP_INSET);
            lastGroup.setPadding(inset, inset, inset, inset);
            groupedCards = new LinearLayout(getContext());
            groupedCards.setOrientation(VERTICAL);
            lastGroup.addView(groupedCards, new FrameLayout.LayoutParams(-1, -2));
            groupedCards.addView(lastCard, new LayoutParams(-1, -2));
            appendGroupedCard(card);
            body.addView(lastGroup, cardSlot());
            lastCard = null;
        } else {
            body.addView(card, cardSlot());
            lastCard = card;
            lastGroup = null;
            groupedCards = null;
        }
        return card;
    }

    private void appendGroupedCard(FrameLayout card) {
        LayoutParams slot = new LayoutParams(-1, -2);
        slot.topMargin = dp(GROUP_INSET);
        groupedCards.addView(card, slot);
    }

    private LayoutParams cardSlot() {
        LayoutParams slot = new LayoutParams(-1, -2);
        slot.bottomMargin = dp(8);
        return slot;
    }

    void styleSettingToggle(CompoundButton toggle) {
        toggle.setMinHeight(AppTheme.touchSize(getContext()));
        toggle.setPaddingRelative(dp(14), dp(4), dp(14), dp(4));
        glass.text(toggle, 15, 0xff163b35);
    }

    @Override View action(String title, Runnable callback) {
        TextView label = new TextView(getContext());
        label.setText(title);
        label.setPaddingRelative(dp(14), dp(8), dp(36), dp(8));
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setMinHeight(AppTheme.touchSize(getContext()));
        glass.text(label, 15, 0xff163b35);
        FrameLayout card = addSettingCard(body, label);
        FrameLayout.LayoutParams disclosure = new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.END | Gravity.CENTER_VERTICAL);
        disclosure.setMarginEnd(dp(14));
        card.addView(glass.glyph("chevron", 0xff48645a), disclosure);
        card.setFocusable(true);
        card.setOnClickListener(view -> callback.run());
        if (glass.fullGlass()) GlassPress.attach(card);
        else HostMotion.press(card);
        return card;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
