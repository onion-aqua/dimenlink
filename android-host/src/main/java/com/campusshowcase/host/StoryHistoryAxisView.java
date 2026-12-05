package com.campusshowcase.host;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.HashSet;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** An edge rail and its selected exchange share the scene with the actor and reply controls. */
final class StoryHistoryAxisView extends FrameLayout {
    private final GlassUi glass;
    private final SharedPreferences favorites;
    private final Rail rail;
    private final ScrollView bubbles;
    private final LinearLayout messages;
    private final HashSet<String> receipts = new HashSet<>();
    private JSONArray rows = new JSONArray();
    private List<StoryHistoryRows.Conversation> turns = List.of();
    private String encounter = "", scope = "";
    private int selected = -1, reading = -1, reservedBottom;
    private final Runnable dismissHover = this::dismiss;

    StoryHistoryAxisView(Context context, GlassUi glass) {
        super(context);
        this.glass = glass;
        favorites = context.getSharedPreferences("story_history_favorites", Context.MODE_PRIVATE);
        rail = new Rail(context);
        addView(rail, new LayoutParams(dp(48), dp(48)));
        bubbles = new ScrollView(context);
        bubbles.setVerticalScrollBarEnabled(false);
        bubbles.setOverScrollMode(OVER_SCROLL_NEVER);
        messages = new LinearLayout(context);
        messages.setOrientation(LinearLayout.VERTICAL);
        bubbles.addView(messages, new ScrollView.LayoutParams(-1, -2));
        addView(bubbles, new LayoutParams(-2, -2));
        bubbles.setVisibility(GONE);
        setVisibility(GONE);
    }

    ScrollView bubbleView() { return bubbles; }

    void setSession(String id, String world, String actor) {
        if (id.equals(encounter)) return;
        dismiss();
        encounter = id;
        scope = "encounter." + world + "." + actor + "." + id + ".";
        rows = new JSONArray();
        turns = List.of();
        receipts.clear();
        selected = -1;
        rail.first = 0;
        rail.focus(-1);
        setVisibility(GONE);
    }

    String sessionId() { return encounter; }
    int receivedCount() { return rows.length(); }

    void append(String id, String key, JSONObject row) {
        if (encounter.isEmpty() || !encounter.equals(id) || row == null || !receipts.add(key)) return;
        rows.put(row);
        var previous = turns;
        turns = StoryHistoryRows.group(rows);
        if (turns.isEmpty()) return;
        if (reading < 0) {
            selected = turns.size() - 1;
            rail.focus(selected);
        } else if (reading < turns.size() && !turns.get(reading).equals(previous.get(reading))) {
            display(reading, true);
        }
        setVisibility(VISIBLE);
        requestLayout();
        rail.invalidate();
    }

    void setReservedBottom(int pixels) {
        if (reservedBottom == pixels) return;
        reservedBottom = pixels;
        requestLayout();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
        setMeasuredDimension(width, height);
        int top = getPaddingTop() + dp(64);
        int bottom = lowerEdge(height);
        int available = Math.max(0, bottom - top);
        int railHeight = Math.min(available, dp(48) + Math.max(0, turns.size() - 1) * dp(20));
        rail.measure(exact(dp(48)), exact(railHeight));
        int bubbleWidth = Math.max(0, Math.min(dp(290), width - getPaddingLeft() - getPaddingRight() - dp(70)));
        bubbles.measure(exact(bubbleWidth), MeasureSpec.makeMeasureSpec(Math.min(dp(320), available), MeasureSpec.AT_MOST));
    }

    private int lowerEdge(int height) {
        return height - Math.max(getPaddingBottom() + dp(14), reservedBottom);
    }

    private static int exact(int value) { return MeasureSpec.makeMeasureSpec(value, MeasureSpec.EXACTLY); }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int x = getPaddingLeft() + dp(4), yMin = getPaddingTop() + dp(64), yMax = lowerEdge(getHeight());
        int height = rail.getMeasuredHeight();
        int y = yMin + Math.round(Math.max(0, yMax - yMin - height) * .48f);
        rail.layout(x, y, x + rail.getMeasuredWidth(), y + height);
        rail.ensureVisible(selected);
        int bubbleX = x + rail.getMeasuredWidth() + dp(3);
        int bubbleHeight = bubbles.getMeasuredHeight();
        int anchor = y + Math.round(rail.yAt(selected));
        int bubbleY = Math.max(yMin, Math.min(yMax - bubbleHeight, anchor - dp(24)));
        bubbles.layout(bubbleX, bubbleY, bubbleX + bubbles.getMeasuredWidth(), bubbleY + bubbleHeight);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (reading >= 0 && event.getActionMasked() == MotionEvent.ACTION_DOWN
                && !inside(rail, event) && !inside(bubbles, event)) dismiss();
        return super.dispatchTouchEvent(event);
    }

    private static boolean inside(View view, MotionEvent event) {
        return event.getX() >= view.getLeft() && event.getX() < view.getRight()
                && event.getY() >= view.getTop() && event.getY() < view.getBottom();
    }

    @Override public boolean dispatchHoverEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT) {
            removeCallbacks(dismissHover);
            postDelayed(dismissHover, 240);
        } else if (inside(bubbles, event) || inside(rail, event)) removeCallbacks(dismissHover);
        else if (reading >= 0) { removeCallbacks(dismissHover); postDelayed(dismissHover, 240); }
        return super.dispatchHoverEvent(event);
    }

    boolean dismiss() {
        removeCallbacks(dismissHover);
        if (reading < 0) return false;
        reading = -1;
        bubbles.setVisibility(GONE);
        return true;
    }

    private void display(int index, boolean update) {
        if (index < 0 || index >= turns.size()) return;
        removeCallbacks(dismissHover);
        if (reading == index && !update) return;
        int oldScroll = update ? bubbles.getScrollY() : 0;
        reading = selected = index;
        var turn = turns.get(index);
        messages.removeAllViews();
        if (!turn.question().isEmpty())
            addBubble(getContext().getString(R.string.encounter_history_you), turn.question(), true);
        for (var reply : turn.replies()) addBubble(speakerName(reply.speaker()), reply.text(), false);
        if (bubbles.getVisibility() != VISIBLE) {
            bubbles.setAlpha(0f);
            bubbles.setTranslationX(-dp(4));
            bubbles.setVisibility(VISIBLE);
            bubbles.animate().alpha(1f).translationX(0).setDuration(140).start();
        }
        bubbles.scrollTo(0, oldScroll);
        requestLayout();
        rail.invalidate();
    }

    private String speakerName(String speaker) {
        var contact = ModelContacts.find(speaker);
        return contact != null ? contact.name
                : speaker.isBlank() ? getContext().getString(R.string.encounter_history_character) : speaker;
    }

    private void addBubble(String speaker, String text, boolean player) {
        boolean first = messages.getChildCount() == 0;
        int tint = glass.dark ? (player ? 0xda3a5067 : 0xdb292f3b) : (player ? 0xe1dbeefa : 0xe5f4f6fa);
        var bubble = glass.panel(20, tint);
        var place = new LinearLayout.LayoutParams(-1, -2);
        place.setMargins(player ? dp(16) : 0, first ? 0 : dp(6), player ? 0 : dp(16), 0);
        messages.addView(bubble, place);
        var stack = new LinearLayout(getContext());
        stack.setOrientation(LinearLayout.VERTICAL);
        stack.setPadding(dp(14), dp(10), dp(14), dp(12));
        bubble.addView(stack, new LayoutParams(-1, -2));
        var name = label(12, glass.dark ? 0xffc8d5e3 : 0xff40596b);
        name.setText(speaker);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        name.setPadding(0, 0, first ? dp(34) : 0, dp(3));
        stack.addView(name);
        var message = label(15, glass.dark ? 0xfff9fbff : 0xff15252f);
        message.setText(text);
        message.setMaxLines(3);
        message.setEllipsize(TextUtils.TruncateAt.END);
        if (first) message.setPadding(0, 0, dp(30), 0);
        stack.addView(message);
        bubble.setOnClickListener(v -> {
            boolean clipped = message.getMaxLines() == 3;
            message.setMaxLines(clipped ? Integer.MAX_VALUE : 3);
            message.setEllipsize(clipped ? null : TextUtils.TruncateAt.END);
        });
        if (first) {
            var star = label(22, glass.dark ? Color.WHITE : 0xff213746);
            star.setGravity(Gravity.CENTER);
            var target = new FrameLayout(getContext());
            var face = glass.control(glass.dark ? 0x7d505d6b : 0x85edf5fb);
            face.addView(star, new LayoutParams(-1, -1));
            target.addView(face, new LayoutParams(dp(32), dp(32), Gravity.CENTER));
            target.setFocusable(true);
            star.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            String key = scope + turns.get(reading).turn();
            setFavorite(target, star, favorites.getBoolean(key, false));
            target.setOnClickListener(v -> {
                boolean marked = !favorites.getBoolean(key, false);
                favorites.edit().putBoolean(key, marked).apply();
                setFavorite(target, star, marked);
                rail.invalidate();
            });
            bubble.addView(target, new LayoutParams(dp(48), dp(48), Gravity.TOP | Gravity.RIGHT));
        }
    }

    private void setFavorite(View target, TextView star, boolean marked) {
        star.setText(marked ? "★" : "☆");
        target.setSelected(marked);
        target.setContentDescription(getContext().getString(marked ? R.string.encounter_history_unfavorite
                : R.string.encounter_history_favorite));
    }

    private TextView label(int size, int color) {
        var label = new TextView(getContext());
        glass.text(label, size, color);
        GlassUi.clearTextGlow(label);
        label.setTextColor(color);
        return label;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private final class Rail extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final ValueAnimator animation = new ValueAnimator();
        private int first, edgeStep;
        private float focus = -1, target = -1;
        private final Runnable followEdge = new Runnable() {
            @Override public void run() {
                if (edgeStep == 0) return;
                int next = Math.max(0, Math.min(turns.size() - 1, selected + edgeStep));
                if (selected == next) return;
                choose(next);
                postDelayed(this, 100);
            }
        };

        Rail(Context context) {
            super(context);
            setClickable(true);
            setFocusable(true);
            setContentDescription(context.getString(R.string.encounter_history_timeline));
            paint.setStrokeCap(Paint.Cap.ROUND);
            animation.setDuration(120);
            animation.addUpdateListener(value -> {
                focus = (float) value.getAnimatedValue();
                invalidate();
            });
        }

        float yAt(int index) { return getHeight() / 2f + (index - first - (visibleCount() - 1) / 2f) * dp(20); }
        private int visibleCount() {
            return Math.max(1, Math.min(turns.size(), 1 + Math.max(0, getHeight() - dp(36)) / dp(20)));
        }

        void ensureVisible(int index) {
            int count = visibleCount();
            first = Math.max(0, Math.min(first, Math.max(0, turns.size() - count)));
            if (index < first) first = Math.max(0, index);
            else if (index >= first + count) first = index - count + 1;
        }

        void focus(float next) {
            if (target == next) return;
            animation.cancel();
            target = next;
            if (focus < 0 || next < 0 || !ValueAnimator.areAnimatorsEnabled()) {
                focus = next;
                invalidate();
            } else {
                animation.setFloatValues(focus, next);
                animation.start();
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            int end = Math.min(turns.size(), first + visibleCount());
            for (int i = first; i < end; i++) {
                float distance = i - focus;
                float gain = (float) Math.exp(-distance * distance / 3.2f);
                boolean marked = favorites.getBoolean(scope + turns.get(i).turn(), false);
                float length = dp(9 + 18 * gain + (marked ? 3 : 0));
                float y = yAt(i), x = dp(10);
                paint.setColor(0x94000000);
                paint.setStrokeWidth(dp(3 + 2 * gain));
                canvas.drawLine(x, y, x + length, y, paint);
                paint.setStrokeWidth(dp(1 + 2 * gain));
                paint.setColor(Color.argb(Math.round(115 + 140 * gain), 244, 247, 255));
                canvas.drawLine(x, y, x + length, y, paint);
            }
        }

        private void choose(int index) {
            ensureVisible(index);
            focus(index);
            display(index, false);
        }

        private void point(float y, boolean drag) {
            if (turns.isEmpty()) return;
            float position = Math.max(first, Math.min(first + visibleCount() - 1,
                    first + (y - yAt(first)) / dp(20)));
            display(Math.round(position), false);
            focus(position);
            int edge = !drag ? 0 : y < dp(16) ? -1 : y > getHeight() - dp(16) ? 1 : 0;
            if (edge != edgeStep) {
                stopEdge();
                edgeStep = edge;
                if (edge != 0) postDelayed(followEdge, 250);
            }
        }

        private void stopEdge() {
            removeCallbacks(followEdge);
            edgeStep = 0;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> point(event.getY(), true);
                case MotionEvent.ACTION_UP -> { stopEdge(); performClick(); }
                case MotionEvent.ACTION_CANCEL -> stopEdge();
                default -> { return false; }
            }
            return true;
        }
        @Override public boolean performClick() {
            super.performClick();
            if (selected >= 0) choose(selected);
            return true;
        }
        @Override public boolean onHoverEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT) {
                removeCallbacks(dismissHover);
                postDelayed(dismissHover, 240);
            } else point(event.getY(), false);
            return true;
        }
        @Override public boolean onKeyDown(int code, KeyEvent event) {
            if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_UP)
                return step(code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
            return super.onKeyDown(code, event);
        }
        private boolean step(int direction) {
            int next = selected + direction;
            if (next < 0 || next >= turns.size()) return false;
            choose(next);
            return true;
        }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setScrollable(turns.size() > 1);
            if (selected > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
            if (selected + 1 < turns.size()) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        }
        @Override public boolean performAccessibilityAction(int action, Bundle args) {
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return step(1);
            if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return step(-1);
            return super.performAccessibilityAction(action, args);
        }
        @Override protected void onDetachedFromWindow() {
            stopEdge();
            animation.cancel();
            super.onDetachedFromWindow();
        }
    }
}
