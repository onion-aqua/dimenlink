package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.Locale;
import java.util.function.Consumer;

final class CampusSceneTimeline extends LinearLayout {
    private static final int LAST_MINUTE = CampusSceneTime.MINUTES_PER_DAY - 1;
    private final TextView clock;
    private final SeekBar slider;
    private boolean tracking, manual;

    CampusSceneTimeline(Context context, GlassUi glass, Consumer<Integer> select) {
        super(context);
        setGravity(Gravity.CENTER_VERTICAL);
        setPaddingRelative(dp(9), 0, dp(10), 0);

        int touch = AppTheme.touchSize(context);
        clock = new TextView(context);
        glass.text(clock, 13, 0xff163b35);
        clock.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        clock.setFontFeatureSettings("tnum");
        clock.setSingleLine(true);
        clock.setGravity(Gravity.CENTER);
        clock.setMinWidth(dp(61));
        clock.setPaddingRelative(dp(3), 0, dp(3), 0);
        clock.setOnClickListener(v -> select.accept(null));
        addView(clock, new LayoutParams(-2, touch));

        slider = new Rail(context, glass);
        slider.setLayoutDirection(LAYOUT_DIRECTION_LTR);
        slider.setMax(LAST_MINUTE);
        slider.setKeyProgressIncrement(5);
        slider.setContentDescription(context.getString(R.string.campus_scene_time));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser) return;
                display(progress);
                if (!tracking) select.accept(progress);
            }

            @Override public void onStartTrackingTouch(SeekBar bar) { tracking = true; }

            @Override public void onStopTrackingTouch(SeekBar bar) {
                tracking = false;
                select.accept(bar.getProgress());
            }
        });
        addView(slider, new LayoutParams(0, touch, 1));
    }

    void bind(int minute, boolean manual) {
        if (tracking) return;
        this.manual = manual;
        slider.setProgress(minute);
        clock.setClickable(manual);
        clock.setFocusable(manual);
        display(minute);
    }

    private void display(int minute) {
        String time = timeLabel(minute);
        String label = getContext().getString(R.string.campus_map_clock_value, time);
        clock.setText(manual ? time + " ↺" : time);
        clock.setContentDescription(manual ? getContext().getString(R.string.campus_scene_time_live) : label);
        if (Build.VERSION.SDK_INT >= 30) slider.setStateDescription(time);
        slider.invalidate();
    }

    private String timeLabel(int minute) {
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        return String.format(locale, "%02d:%02d", minute / 60, minute % 60);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final class Rail extends SeekBar {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();
        private final int ink;

        Rail(Context context, GlassUi glass) {
            super(context);
            ink = glass.dark ? 0xffe5f4e7 : 0xff2e5e49;
            setBackground(null);
            setProgressDrawable(new ColorDrawable(Color.TRANSPARENT));
            setThumb(new ColorDrawable(Color.TRANSPARENT));
            setThumbOffset(0);
            setPadding(dp(8), 0, dp(8), 0);
        }

        @Override protected synchronized void onDraw(Canvas canvas) {
            float start = getPaddingLeft(), end = getWidth() - getPaddingRight();
            float y = getHeight() / 2f + dp(4);
            float head = start + (end - start) * getProgress() / LAST_MINUTE;
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(dp(2));
            paint.setColor((ink & 0x00ffffff) | 0x65000000);
            canvas.drawLine(start, y, end, y, paint);
            paint.setColor(ink);
            canvas.drawLine(start, y, head, y, paint);
            paint.setColor(0xfffcfdf1);
            canvas.drawCircle(head, y, dp(4.5f), paint);
            paint.setColor(ink);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            canvas.drawCircle(head, y, dp(4.5f), paint);
            paint.setStyle(Paint.Style.FILL);
            drawSun(canvas, start + (end - start) * CampusSceneTime.SUNRISE_MINUTE / LAST_MINUTE, y, true);
            drawSun(canvas, start + (end - start) * CampusSceneTime.SUNSET_MINUTE / LAST_MINUTE, y, false);
        }

        private void drawSun(Canvas canvas, float x, float line, boolean rising) {
            float center = line - dp(14);
            paint.setColor(rising ? 0xff8d631d : 0xff92512f);
            paint.setStrokeWidth(dp(1));
            canvas.drawLine(x - dp(5), center + dp(2), x + dp(5), center + dp(2), paint);
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawArc(x - dp(3), center - dp(3), x + dp(3), center + dp(3), 180, 180, false, paint);
            paint.setStyle(Paint.Style.FILL);
            float tip = line - dp(3);
            arrow.rewind();
            arrow.moveTo(x - dp(2.5f), tip - dp(3));
            arrow.lineTo(x + dp(2.5f), tip - dp(3));
            arrow.lineTo(x, tip);
            arrow.close();
            canvas.drawPath(arrow, paint);
        }

        @Override public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            if (Build.VERSION.SDK_INT >= 26) {
                var context = getContext();
                info.setHintText(context.getString(R.string.campus_scene_time_sunrise, timeLabel(CampusSceneTime.SUNRISE_MINUTE))
                        + " · " + context.getString(R.string.campus_scene_time_sunset, timeLabel(CampusSceneTime.SUNSET_MINUTE)));
            }
        }
    }
}
