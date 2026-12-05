package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

final class CharacterStatePanel extends FrameLayout {
    private static final int INK = 0xff163b35, MUTED = 0xff45635b, ACCENT = 0xff288167;
    private static final int HISTORY_LIGHT = 0xff7d36aa, HISTORY_DARK = 0xffe5b5ff;

    interface Actions {
        void dimension(CharacterState.Dimension dimension, int value, JSONObject change);
        void history();
    }

    private final GlassUi glass;
    private final Actions actions;
    private final List<CharacterState.Dimension> dimensions;
    private final TextView feedback, history;
    private final LinearLayout legend;
    private final Radar radar;
    private float[] baseline;

    CharacterStatePanel(Context context, GlassUi glass, Actions actions) {
        super(context);
        this.glass = glass;
        this.actions = actions;
        dimensions = CharacterState.dimensions(context);
        var surface = glass.panel(22, 0xadf9fffc);
        var content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(15), dp(12), dp(10));
        content.addView(label(getContext().getString(R.string.state_ui_title), 18, INK, true));
        feedback = label(getContext().getString(R.string.state_ui_loading), 13, MUTED, false);
        feedback.setPadding(0, dp(3), 0, dp(6));
        content.addView(feedback);
        radar = new Radar();
        content.addView(radar, new LinearLayout.LayoutParams(-1, -2));
        legend = new LinearLayout(context);
        legend.setOrientation(LinearLayout.HORIZONTAL);
        legend.setPadding(dp(4), 0, dp(4), dp(4));
        legend.addView(legendItem(context.getString(R.string.state_ui_radar_current), currentColor(), false),
                new LinearLayout.LayoutParams(0, -2, 1f));
        legend.addView(legendItem(context.getString(R.string.state_ui_radar_previous),
                historyColor(), true), new LinearLayout.LayoutParams(0, -2, 1f));
        legend.setVisibility(GONE);
        content.addView(legend, new LinearLayout.LayoutParams(-1, -2));
        history = label(getContext().getString(R.string.state_ui_history), 15, INK, true);
        history.setMinHeight(dp(48));
        history.setGravity(Gravity.CENTER_VERTICAL);
        history.setForeground(pressFeedback());
        history.setFocusable(true);
        history.setOnClickListener(view -> actions.history());
        content.addView(history, new LinearLayout.LayoutParams(-1, -2));
        radar.setVisibility(GONE);
        history.setVisibility(GONE);
        surface.addView(content, new LayoutParams(-1, -2));
        addView(surface, new LayoutParams(-1, -2));
    }

    void bind(JSONObject snapshot) {
        JSONObject values = snapshot == null ? null : snapshot.optJSONObject("values");
        if (values == null) {
            feedback.setText(R.string.state_ui_unavailable);
            radar.setVisibility(GONE);
            legend.setVisibility(GONE);
            history.setVisibility(GONE);
            return;
        }
        feedback.setText(R.string.state_ui_stress_hint);
        baseline = readBaseline(snapshot.optJSONArray("checkpoints"));
        legend.setVisibility(baseline == null ? GONE : VISIBLE);
        radar.bind(values, snapshot.optJSONObject("recent"));
        radar.setVisibility(VISIBLE);
        history.setVisibility(VISIBLE);
    }

    private float[] readBaseline(JSONArray rows) {
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || row.optInt("round") != CharacterState.CHECKPOINT_ROUND) continue;
            JSONObject values = row.optJSONObject("values");
            if (values == null) return null;
            float[] scores = new float[dimensions.size()];
            for (int axis = 0; axis < scores.length; axis++)
                scores[axis] = values.optInt(dimensions.get(axis).key()) / 100f;
            return scores;
        }
        return null;
    }

    private TextView legendItem(String text, int color, boolean dashed) {
        var item = label(text, 12, INK, !dashed);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(0, dp(4), dp(6), dp(4));
        var swatch = new GradientDrawable();
        swatch.setShape(GradientDrawable.LINE);
        swatch.setStroke(dp(2), color, dashed ? dp(5) : 0, dashed ? dp(3) : 0);
        swatch.setBounds(0, 0, dp(24), dp(10));
        item.setCompoundDrawablesRelative(swatch, null, null, null);
        item.setCompoundDrawablePadding(dp(6));
        return item;
    }

    private int currentColor() { return glass.dark ? 0xff93f3ca : ACCENT; }

    private int historyColor() { return glass.dark ? HISTORY_DARK : HISTORY_LIGHT; }

    private android.graphics.drawable.RippleDrawable pressFeedback() {
        return new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(glass.dark ? 0x22ffffff : 0x20288167),
                null, new android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE));
    }

    private TextView label(String value, int size, int color, boolean bold) {
        var text = new TextView(getContext());
        text.setText(value);
        glass.text(text, size, color);
        if (bold) text.setTypeface(text.getTypeface(), Typeface.BOLD);
        return text;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private final class Radar extends ViewGroup {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final DashPathEffect historyDash = new DashPathEffect(new float[]{dp(5), dp(3)}, 0);
        private final float[] scores = new float[6];
        private float centerY, radius;

        Radar() {
            super(CharacterStatePanel.this.getContext());
            setWillNotDraw(false);
            for (int i = 0; i < dimensions.size(); i++) {
                TextView vertex = label("", 13, INK, false);
                vertex.setGravity(Gravity.CENTER);
                vertex.setMinHeight(dp(48));
                vertex.setFocusable(true);
                vertex.setForeground(pressFeedback());
                addView(vertex);
            }
        }

        void bind(JSONObject values, JSONObject recent) {
            for (int i = 0; i < dimensions.size(); i++) {
                var dimension = dimensions.get(i);
                int value = values.optInt(dimension.key(), dimension.initial());
                scores[i] = value / 100f;
                var vertex = (TextView) getChildAt(i);
                String dimensionName = CharacterStateText.name(getContext(), dimension);
                String level = CharacterStateText.level(getContext(), dimension, value);
                String title = dimensionName + " " + value;
                var caption = new SpannableString(title + "\n" + level);
                caption.setSpan(new StyleSpan(Typeface.BOLD), 0, title.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                caption.setSpan(new ForegroundColorSpan(glass.ink(MUTED)), title.length() + 1, caption.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                vertex.setText(caption);
                vertex.setContentDescription(getContext().getString(R.string.state_ui_score, dimensionName, value, level));
                vertex.setOnClickListener(view -> actions.dimension(dimension, value,
                        recent == null ? null : recent.optJSONObject(dimension.key())));
            }
            invalidate();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            for (int i = 0; i < getChildCount(); i++) {
                int labelWidth = Math.round(width * (i % 3 == 0 ? .40f : .30f));
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(labelWidth, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED);
            }
            radius = Math.min(dp(148), width * .39f);
            int gap = dp(4);
            float upper = Math.max(radius + getChildAt(0).getMeasuredHeight(),
                    radius / 2 + Math.max(getChildAt(1).getMeasuredHeight(), getChildAt(5).getMeasuredHeight()));
            float lower = Math.max(radius + getChildAt(3).getMeasuredHeight(),
                    radius / 2 + Math.max(getChildAt(2).getMeasuredHeight(), getChildAt(4).getMeasuredHeight()));
            centerY = upper + gap;
            setMeasuredDimension(width, Math.round(centerY + lower + gap));
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            for (int i = 0; i < getChildCount(); i++) {
                var child = getChildAt(i);
                int width = child.getMeasuredWidth(), height = child.getMeasuredHeight();
                int x = i % 3 == 0 ? (getWidth() - width) / 2 : i < 3 ? getWidth() - width : 0;
                int y = Math.round(at(centerY, radius, i, false));
                y += i == 0 || i == 1 || i == 5 ? -height - dp(4) : dp(4);
                child.layout(x, y, x + width, y + height);
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float x = getWidth() / 2f;
            paint.setStrokeWidth(1);
            paint.setColor(glass.dark ? 0x56ffffff : 0x50435f56);
            paint.setStyle(Paint.Style.STROKE);
            for (int ring = 1; ring <= 4; ring++) {
                polygon(x, radius * ring / 4f, null);
                canvas.drawPath(path, paint);
            }
            for (int i = 0; i < scores.length; i++)
                canvas.drawLine(x, centerY, at(x, radius, i, true), at(centerY, radius, i, false), paint);
            polygon(x, radius, scores);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(glass.dark ? 0x5b93f3ca : 0x53288167);
            canvas.drawPath(path, paint);
            paint.setStyle(Paint.Style.STROKE);
            if (baseline != null) {
                polygon(x, radius, baseline);
                paint.setPathEffect(historyDash);
                paint.setStrokeWidth(dp(2.5f));
                paint.setColor(historyColor());
                canvas.drawPath(path, paint);
                paint.setPathEffect(null);
            }
            polygon(x, radius, scores);
            paint.setStrokeWidth(dp(2));
            paint.setColor(currentColor());
            canvas.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
            for (int i = 0; i < scores.length; i++) {
                float position = radius * scores[i];
                canvas.drawCircle(at(x, position, i, true), at(centerY, position, i, false), dp(2.5f), paint);
            }
        }

        private void polygon(float x, float radius, float[] values) {
            path.reset();
            for (int i = 0; i < scores.length; i++) {
                float position = values == null ? radius : radius * values[i];
                float px = at(x, position, i, true), py = at(centerY, position, i, false);
                if (i == 0) path.moveTo(px, py);
                else path.lineTo(px, py);
            }
            path.close();
        }

        private float at(float center, float radius, int axis, boolean horizontal) {
            double angle = Math.PI * axis / 3 - Math.PI / 2;
            return center + radius * (float) (horizontal ? Math.cos(angle) : Math.sin(angle));
        }
    }
}
