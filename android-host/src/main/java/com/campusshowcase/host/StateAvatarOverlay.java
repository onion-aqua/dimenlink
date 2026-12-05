package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ImageDecoder;
import android.graphics.Movie;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Animatable;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Locale;
import org.json.JSONArray;

final class StateAvatarOverlay extends LinearLayout {
    private static final long DISPLAY_MILLIS = 5000;
    private final ArrayList<Animatable> animations = new ArrayList<>();
    private final Runnable hide = this::clear;

    StateAvatarOverlay(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setGravity(android.view.Gravity.CENTER);
        setVisibility(GONE);
    }

    void show(JSONArray changes) {
        clear();
        var definitions = CharacterState.dimensions(getContext());
        var badges = new ArrayList<View>();
        StringBuilder caption = new StringBuilder();
        for (int i = 0; i < changes.length(); i++) {
            var change = changes.optJSONObject(i);
            if (change == null || change.optInt("applied_delta") == 0) continue;
            for (var dimension : definitions) {
                if (!dimension.key().equals(change.optString("dimension"))) continue;
                boolean up = change.optInt("applied_delta") > 0;
                View badge = badge(up ? dimension.up() : dimension.down());
                if (badge != null) badges.add(badge);
                if (caption.length() > 0) caption.append(", ");
                caption.append(getContext().getString(up ? R.string.shell_state_increase : R.string.shell_state_decrease,
                        CharacterStateText.name(getContext(), dimension)));
                break;
            }
        }
        if (badges.isEmpty()) return;
        int columns = badges.size() <= 1 ? 1 : badges.size() <= 4 ? 2 : 3;
        int size = Math.round(44f / columns * getResources().getDisplayMetrics().density);
        for (int i = 0; i < badges.size(); i += columns) {
            var line = new LinearLayout(getContext());
            line.setGravity(android.view.Gravity.CENTER);
            for (int j = i; j < i + columns && j < badges.size(); j++)
                line.addView(badges.get(j), new LayoutParams(size, size));
            addView(line, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        }
        setVisibility(VISIBLE);
        announceForAccessibility(caption);
        for (var animation : animations) animation.start();
        postDelayed(hide, DISPLAY_MILLIS);
    }

    private View badge(int number) {
        String asset = String.format(Locale.ROOT, "character-status/%02d.gif", number);
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                var image = new ImageView(getContext());
                var source = ImageDecoder.createSource(getContext().getAssets(), asset);
                var drawable = ImageDecoder.decodeDrawable(source, (decoder, info, input) -> decoder.setTargetSize(128, 128));
                if (drawable instanceof AnimatedImageDrawable animation) {
                    animation.setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
                    animations.add(animation);
                }
                image.setScaleType(ImageView.ScaleType.FIT_CENTER);
                image.setImageDrawable(drawable);
                return image;
            }
            try (var input = getContext().getAssets().open(asset)) {
                Movie movie = Movie.decodeStream(input);
                return movie == null ? null : new LegacyGif(getContext(), movie);
            }
        } catch (IOException error) {
            android.util.Log.w("CharacterState", "Unable to display state icon " + number);
            return null;
        }
    }

    private void clear() {
        removeCallbacks(hide);
        for (var animation : animations) animation.stop();
        animations.clear();
        removeAllViews();
        setVisibility(GONE);
    }

    @Override protected void onDetachedFromWindow() {
        clear();
        super.onDetachedFromWindow();
    }

    private static final class LegacyGif extends View {
        private final Movie movie;
        private final long started = SystemClock.uptimeMillis();

        LegacyGif(Context context, Movie movie) {
            super(context);
            this.movie = movie;
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }

        @Override protected void onDraw(Canvas canvas) {
            movie.setTime((int) ((SystemClock.uptimeMillis() - started) % Math.max(1, movie.duration())));
            canvas.save();
            canvas.scale((float) getWidth() / movie.width(), (float) getHeight() / movie.height());
            movie.draw(canvas, 0, 0);
            canvas.restore();
            postInvalidateOnAnimation();
        }
    }
}
