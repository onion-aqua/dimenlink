package com.campusshowcase.host;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.List;
import java.util.concurrent.Future;

final class ModelLoadingView extends FrameLayout {
    private static final int FADE_MS = 360;
    private static final int VIDEO_ACCENT = 0xff8cebdc;
    private final boolean video;
    private final boolean dark;
    private final String channel;
    private final GlassScene loadingScene;
    private final Decorations decorations;
    private final FrameLayout safeContent;
    private final FrameLayout overlayContent;
    private final ModelLoadingComicView comic;
    private final FrameLayout meter;
    private final TextView status;
    private final ProgressBar progress;
    private Future<?> artworkLoad;
    private boolean finishing;

    ModelLoadingView(Context context, GlassUi glass, int label) {
        this(context, glass, label, false);
    }

    private ModelLoadingView(Context context, GlassUi glass, int label, boolean hasPreview) {
        super(context);
        video = label == R.string.model_loading_video;
        dark = glass.dark;
        channel = getResources().getResourceEntryName(label);
        if (video) setBackground(wash(0xff121c31, 0xff203147, 0xff142832));
        else if (!hasPreview) setBackground(wash(dark ? 0xff282d3c : 0xfffff6e8,
                dark ? 0xff202530 : 0xfffffdf8, dark ? 0xff222d39 : 0xffedf8f4));

        loadingScene = glass.scene();
        ViewGroup content = loadingScene == null ? this : loadingScene;
        if (loadingScene != null) addView(loadingScene, new LayoutParams(-1, -1));
        overlayContent = new FrameLayout(context);
        addView(overlayContent, new LayoutParams(-1, -1));

        decorations = new Decorations(context);
        content.addView(decorations, new LayoutParams(-1, -1));
        safeContent = new FrameLayout(context);
        content.addView(safeContent, new LayoutParams(-1, -1));

        comic = new ModelLoadingComicView(context);
        var comicSlot = new LayoutParams(-1, -1);
        comicSlot.setMargins(dp(16), dp(12), dp(16), dp(68));
        safeContent.addView(comic, comicSlot);

        int meterTint = video ? 0xe534465c : dark ? 0xeb2c3848 : 0xeefffdf9;
        meter = loadingScene != null && glass.fullGlass()
                ? GlassScene.worldPanel(context, glass, loadingScene, meterTint, 17)
                : glass.panel(17, meterTint);
        var meterSlot = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        meterSlot.setMargins(dp(16), 0, dp(16), dp(16));
        overlayContent.addView(meter, meterSlot);

        var meterContent = new LinearLayout(context);
        meterContent.setOrientation(LinearLayout.VERTICAL);
        meterContent.setPadding(dp(12), dp(7), dp(12), dp(9));
        meter.addView(meterContent, new LayoutParams(-1, -2));

        var meterLabel = new LinearLayout(context);
        meterLabel.setGravity(Gravity.CENTER);
        meterContent.addView(meterLabel, new LinearLayout.LayoutParams(-1, -2));
        if (video) {
            var mark = new FrameLayout(context);
            mark.addView(new Indicator(context, true, VIDEO_ACCENT), new LayoutParams(-1, -1));
            mark.addView(glass.glyph("video", Color.WHITE), new LayoutParams(dp(13), dp(13), Gravity.CENTER));
            mark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            var markSlot = new LinearLayout.LayoutParams(dp(26), dp(26));
            markSlot.setMarginEnd(dp(7));
            meterLabel.addView(mark, markSlot);
        }

        status = new TextView(context);
        glass.text(status, 14, video ? Color.WHITE : 0xff233337);
        if (video) status.setTextColor(0xfff3f8ff);
        status.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        status.setGravity(Gravity.CENTER);
        status.setText(label);
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        meterLabel.addView(status, new LinearLayout.LayoutParams(-2, -2));

        progress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setIndeterminate(true);
        progress.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setProgressColor(video ? VIDEO_ACCENT : dark ? 0xffacf2e1 : 0xff316d70);
        var trackSlot = new LinearLayout.LayoutParams(-1, dp(6));
        trackSlot.topMargin = dp(5);
        meterContent.addView(progress, trackSlot);
    }

    ModelLoadingView(Context context, GlassUi glass, boolean video, boolean hasPreview) {
        this(context, glass, video ? R.string.model_loading_video : R.string.wardrobe_loading, hasPreview);
    }

    GlassScene scene() {
        return loadingScene;
    }

    void addNavigation(View navigation) {
        overlayContent.addView(navigation, new FrameLayout.LayoutParams(-1, -1));
    }

    void removeNavigation(View navigation) {
        if (navigation != null && navigation.getParent() instanceof ViewGroup parent) parent.removeView(navigation);
    }

    void setDownloadProgress(int percent) {
        progress.setIndeterminate(false);
        progress.setProgress(percent);
    }

    void setStatus(CharSequence text) {
        status.setText(text);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        requestApplyInsets();
        if (!finishing) artworkLoad = ModelLoadingArt.load(getContext(), channel, this::showArtwork);
    }

    @Override public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        applySafeInsets(insets);
        return insets;
    }

    void applySafeInsets(WindowInsets insets) {
        int left;
        int top;
        int right;
        int bottom;
        if (Build.VERSION.SDK_INT >= 30) {
            var safe = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            left = safe.left;
            top = safe.top;
            right = safe.right;
            bottom = safe.bottom;
        } else {
            left = insets.getStableInsetLeft();
            top = insets.getStableInsetTop();
            right = insets.getStableInsetRight();
            bottom = insets.getStableInsetBottom();
            if (Build.VERSION.SDK_INT >= 28) {
                var cutout = insets.getDisplayCutout();
                if (cutout != null) {
                    left = Math.max(left, cutout.getSafeInsetLeft());
                    top = Math.max(top, cutout.getSafeInsetTop());
                    right = Math.max(right, cutout.getSafeInsetRight());
                    bottom = Math.max(bottom, cutout.getSafeInsetBottom());
                }
            }
        }
        safeContent.setPadding(left, top, right, bottom);
        overlayContent.setPadding(left, top, right, bottom);
    }

    @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int available = width - overlayContent.getPaddingLeft() - overlayContent.getPaddingRight() - dp(32);
        var slot = (LayoutParams) meter.getLayoutParams();
        int desired = Math.min(available, Math.max(dp(160), Math.round(width * .52f)));
        slot.width = desired > 0 ? desired : LayoutParams.WRAP_CONTENT;
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }

    private void showArtwork(ModelLoadingArt.Artwork art) {
        if (finishing || !isAttachedToWindow()) return;
        if (!video) {
            var edge = art.edge();
            int paper = dark ? 0xff202530 : 0xfffffdf8;
            float amount = dark ? .88f : .73f;
            setBackground(wash(mix(edge.base(), paper, amount), paper, mix(edge.accent(), paper, amount)));
            setProgressColor(dark ? mix(edge.base(), Color.WHITE, .36f) : mix(edge.base(), edge.dark(), .56f));
        }
        decorations.setArtwork(art);
        comic.showArtwork(art);
        Log.d("ModelLoadingView", "displayed channel=" + channel + " comic=" + art.comicId() + " edges=" + art.edge().id());
    }

    void finish(Runnable afterFade) {
        if (finishing) return;
        finishing = true;
        if (artworkLoad != null) artworkLoad.cancel(true);
        progress.setIndeterminate(false);
        progress.setProgress(progress.getMax());
        boolean fade = comic.hasArtwork() && ValueAnimator.areAnimatorsEnabled() && isAttachedToWindow();
        comic.hold();
        Runnable complete = () -> {
            comic.clearArtwork();
            Log.d("ModelLoadingView", "finished channel=" + channel + " fadeMs=" + (fade ? FADE_MS : 0));
            afterFade.run();
        };
        if (fade) {
            comic.animate().alpha(0f).setDuration(FADE_MS)
                    .setInterpolator(new PathInterpolator(.22f, .61f, .36f, 1f)).withEndAction(complete).start();
        } else complete.run();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        return !finishing && super.dispatchTouchEvent(event);
    }

    @Override protected void onDetachedFromWindow() {
        if (artworkLoad != null) artworkLoad.cancel(true);
        artworkLoad = null;
        comic.animate().cancel();
        comic.clearArtwork();
        decorations.setArtwork(null);
        super.onDetachedFromWindow();
    }

    private void setProgressColor(int color) {
        var tint = ColorStateList.valueOf(color);
        progress.setIndeterminateTintList(tint);
        progress.setProgressTintList(tint);
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(0x33000000 | (color & 0xffffff)));
    }

    private static GradientDrawable wash(int first, int middle, int last) {
        return new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{first, middle, last});
    }

    private static int mix(int first, int last, float amount) {
        return Color.rgb(Math.round(Color.red(first) * (1 - amount) + Color.red(last) * amount),
                Math.round(Color.green(first) * (1 - amount) + Color.green(last) * amount),
                Math.round(Color.blue(first) * (1 - amount) + Color.blue(last) * amount));
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private final class Decorations extends View {
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect viewport = new Rect();
        private final Rect destination = new Rect();
        private Bitmap atlas;
        private List<ModelLoadingArt.Sprite> sprites;

        Decorations(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setArtwork(ModelLoadingArt.Artwork art) {
            atlas = art == null ? null : art.atlas();
            sprites = art == null ? null : art.sprites();
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (atlas == null) return;
            viewport.set(0, 0, getWidth(), getHeight());
            int shortSide = Math.min(getWidth(), getHeight());
            int corner = Math.max(dp(104), Math.min(Math.round(shortSide * .34f), dp(150)));
            for (var sprite : sprites) {
                int width = sprite.corner() ? corner : dp(sprite.widthDp());
                int height = sprite.corner() ? corner : dp(sprite.heightDp());
                Gravity.apply(sprite.gravity(), width, height, viewport, destination);
                canvas.drawBitmap(atlas, sprite.source(), destination, paint);
            }
        }
    }

    static final class Indicator extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean video;
        private final int accent;
        private final ValueAnimator motion = ValueAnimator.ofFloat(0f, 1f);
        private float phase = .16f;

        Indicator(Context context, boolean video, int accent) {
            super(context);
            this.video = video;
            this.accent = accent;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            motion.setDuration(video ? 1600 : 1150);
            motion.setInterpolator(new LinearInterpolator());
            motion.setRepeatCount(ValueAnimator.INFINITE);
            motion.addUpdateListener(animation -> {
                phase = (float) animation.getAnimatedValue();
                invalidate();
            });
        }

        @Override public void onVisibilityAggregated(boolean visible) {
            super.onVisibilityAggregated(visible);
            if (visible && ValueAnimator.areAnimatorsEnabled()) {
                if (!motion.isStarted()) motion.start();
            } else motion.cancel();
        }

        @Override protected void onDetachedFromWindow() {
            motion.cancel();
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.save();
            canvas.translate(getWidth() / 2f, getHeight() / 2f);
            float scale = video ? Math.min(getWidth(), getHeight()) / 80f : getWidth() / 29f;
            canvas.scale(scale, scale);
            if (video) drawVideoSignal(canvas);
            else drawDots(canvas);
            canvas.restore();
        }

        private void drawVideoSignal(Canvas canvas) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(1.3f);
            paint.setColor(0x446fcacb);
            canvas.drawCircle(0, 0, 36f, paint);
            canvas.drawCircle(0, 0, 29f, paint);
            float heading = -90f + phase * 360f;
            paint.setStrokeWidth(2.8f);
            paint.setColor(0xff8cebdc);
            canvas.drawArc(-36f, -36f, 36f, 36f, heading, 113f, false, paint);
            paint.setStrokeWidth(2f);
            paint.setColor(0xff9ebcf8);
            canvas.drawArc(-29f, -29f, 29f, 29f, 130f - heading, 69f, false, paint);
        }

        private void drawDots(Canvas canvas) {
            paint.setStyle(Paint.Style.FILL);
            for (int index = 0; index < 3; index++) {
                float wave = .5f + .5f * (float) Math.cos((phase - index / 3f) * 2 * Math.PI);
                paint.setColor(accent);
                paint.setAlpha(Math.round(87 + 168 * wave));
                canvas.drawCircle((index - 1) * 10f, 0f, 2.25f + .7f * wave, paint);
            }
        }
    }
}
