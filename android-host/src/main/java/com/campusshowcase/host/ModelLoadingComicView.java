package com.campusshowcase.host;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.PathInterpolator;

import java.util.ArrayList;
import java.util.List;

final class ModelLoadingComicView extends View {
    private static final PathInterpolator EASE_IN = new PathInterpolator(.42f, 0f, 1f, 1f);
    private static final PathInterpolator EASE_OUT = new PathInterpolator(0f, 0f, .58f, 1f);
    private static final PathInterpolator EASE_IN_OUT = new PathInterpolator(.42f, 0f, .58f, 1f);
    private static final PathInterpolator POP = new PathInterpolator(.34f, 1.56f, .64f, 1f);
    private static final PathInterpolator PUNCH = new PathInterpolator(.22f, 1f, .36f, 1f);
    private static final ColorMatrixColorFilter FREEZE;

    static {
        var colors = new ColorMatrix();
        colors.setSaturation(.7f);
        FREEZE = new ColorMatrixColorFilter(colors);
    }

    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint paper = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint effect = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint captionPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path particle = new Path();
    private Bitmap bitmap;
    private List<ModelLoadingArt.Panel> cues = List.of();
    private List<PanelLayout> panels = List.of();
    private long startTime, heldTime;
    private int duration;
    private boolean animated;

    private record PanelLayout(ModelLoadingArt.Panel cue, RectF card, RectF picture, RectF image,
                               Path outline, StaticLayout caption) {}

    ModelLoadingComicView(Context context) {
        super(context);
        paper.setColor(0xfffffaf3);
        captionPaint.setColor(0xff362b34);
        captionPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        effect.setStrokeCap(Paint.Cap.ROUND);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void showArtwork(ModelLoadingArt.Artwork art) {
        bitmap = art.comic();
        cues = art.panels();
        startTime = SystemClock.uptimeMillis();
        heldTime = 0;
        animated = ValueAnimator.areAnimatorsEnabled();
        duration = 0;
        for (var cue : cues) duration = Math.max(duration, cue.startMs() + cue.durationMs());
        setAlpha(1f);
        setContentDescription(art.description());
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        layoutPanels();
    }

    boolean hasArtwork() { return bitmap != null; }

    void hold() { heldTime = SystemClock.uptimeMillis(); }

    void clearArtwork() {
        bitmap = null;
        cues = List.of();
        panels = List.of();
        setContentDescription(null);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        invalidate();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        layoutPanels();
    }

    private void layoutPanels() {
        if (cues.isEmpty() || getWidth() <= dp(28) || getHeight() <= 0) return;
        float gap = dp(8);
        float panelWidth = Math.min(dp(260), (getWidth() - gap) / 2f);
        int captionWidth = Math.max(1, Math.round(panelWidth - dp(12)));
        captionPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13,
                getResources().getDisplayMetrics()));

        var captions = new ArrayList<StaticLayout>(cues.size());
        float captionHeight = dp(40);
        for (var cue : cues) {
            String text = cue.caption();
            StaticLayout caption = StaticLayout.Builder.obtain(text, 0, text.length(), captionPaint, captionWidth)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build();
            captions.add(caption);
            captionHeight = Math.max(captionHeight, caption.getHeight() + dp(8));
        }

        var source = cues.get(0).source();
        float naturalHeight = panelWidth * source.height() / source.width();
        float artHeight = Math.max(0, Math.min(naturalHeight, (getHeight() - gap) / 2f - captionHeight));
        float rowHeight = artHeight + captionHeight;
        float left = (getWidth() - panelWidth * 2 - gap) / 2f;
        float top = Math.max(0, (getHeight() - rowHeight * 2 - gap) / 2f);
        var layouts = new ArrayList<PanelLayout>(cues.size());
        for (int index = 0; index < cues.size(); index++) {
            float x = left + (index % 2) * (panelWidth + gap);
            float y = top + (index / 2) * (rowHeight + gap);
            var card = new RectF(x, y, x + panelWidth, y + rowHeight);
            var picture = new RectF(x, y, card.right, y + artHeight);
            float imageTop = y + (artHeight - naturalHeight) / 2f;
            var image = new RectF(x, imageTop, card.right, imageTop + naturalHeight);
            var outline = new Path();
            outline.addRoundRect(card, dp(8), dp(8), Path.Direction.CW);
            layouts.add(new PanelLayout(cues.get(index), card, picture, image, outline, captions.get(index)));
        }
        panels = layouts;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (bitmap == null) return;
        long now = heldTime == 0 ? SystemClock.uptimeMillis() : heldTime;
        long elapsed = animated ? now - startTime : duration;
        for (int index = 0; index < panels.size(); index++) {
            PanelLayout panel = panels.get(index);
            long age = elapsed - panel.cue().startMs();
            if (age < 0) continue;
            float progress = Math.min(1f, (float) age / panel.cue().durationMs());
            drawPanel(canvas, panel, index % 2 == 0, progress);
        }
        if (elapsed < duration && heldTime == 0 && isShown()) postInvalidateOnAnimation();
    }

    private void drawPanel(Canvas canvas, PanelLayout panel, boolean left, float progress) {
        var motion = panel.cue().motion();
        float fraction = eased(panel.cue().easing(), progress);
        float envelope = 1f - progress;
        float dx = 0f, dy = 0f, scale = 1f, zoom = 1f;
        float opacity = Math.min(1f, progress * 5f);
        switch (motion) {
            case POP_IN -> scale = .88f + .12f * fraction;
            case BOUNCE -> dy = -dp(7) * Math.abs((float) Math.sin(2 * Math.PI * progress)) * envelope;
            case SHAKE -> dx = dp(4) * (float) Math.sin(8 * Math.PI * progress) * envelope;
            case SPEEDLINE -> dx = (left ? -1 : 1) * dp(8) * (1f - fraction);
            case FLOAT_ZZZ -> dy = -dp(5) * pulse(fraction);
            case ZOOM_PUNCH -> zoom = 1f + .08f * (1f - fraction);
            case SLIDE_IN -> dx = (left ? -1 : 1) * dp(24) * (1f - fraction);
            case FADE_SOFT -> opacity = fraction;
            default -> { }
        }
        if (opacity <= 0f) return;

        RectF card = panel.card();
        RectF picture = panel.picture();
        int frame = canvas.save();
        canvas.translate(dx, dy);
        canvas.scale(scale, scale, card.centerX(), card.centerY());
        if (opacity < 1f) canvas.saveLayerAlpha(card, Math.round(255 * opacity));
        canvas.clipPath(panel.outline());
        canvas.drawRect(card, paper);

        int pictureFrame = canvas.save();
        canvas.clipRect(picture);
        canvas.scale(zoom, zoom, picture.centerX(), picture.centerY());
        if (motion == ModelLoadingArt.Motion.FREEZE_FRAME && fraction == 0f) bitmapPaint.setColorFilter(FREEZE);
        canvas.drawBitmap(bitmap, panel.cue().source(), panel.image(), bitmapPaint);
        bitmapPaint.setColorFilter(null);
        if (progress < 1f) drawEffect(canvas, picture, motion, fraction);
        canvas.restoreToCount(pictureFrame);

        var caption = panel.caption();
        canvas.translate(card.centerX() - caption.getWidth() * .5f,
                (picture.bottom + card.bottom - caption.getHeight()) * .5f);
        caption.draw(canvas);
        canvas.restoreToCount(frame);
    }

    private void drawEffect(Canvas canvas, RectF picture, ModelLoadingArt.Motion motion, float fraction) {
        float strength = pulse(fraction);
        float x = picture.right - dp(21), y = picture.top + dp(22);
        effect.setStyle(Paint.Style.FILL);
        switch (motion) {
            case SPARKLE -> {
                effect.setColor(0xffffefa3);
                effect.setAlpha(Math.round(strength * 240));
                effect.setStrokeWidth(dp(2));
                drawSpark(canvas, x, y, dp(9) * strength);
                drawSpark(canvas, picture.left + dp(17), y + dp(15), dp(6) * strength);
                drawSpark(canvas, picture.right - dp(12), picture.bottom - dp(26), dp(5) * strength);
            }
            case HEART_POP -> {
                effect.setColor(0xffff80b3);
                effect.setAlpha(Math.round(strength * 245));
                drawParticle(canvas, x - dp(5) * fraction, y - dp(11) * fraction, dp(8), true);
                drawParticle(canvas, x + dp(10), y + dp(6) - dp(8) * fraction, dp(5), true);
            }
            case SWEAT_DROP -> {
                effect.setColor(0xff75cdeb);
                effect.setAlpha(Math.round(strength * 235));
                drawParticle(canvas, x, y + dp(18) * fraction, dp(6), false);
            }
            case SPEEDLINE -> {
                effect.setColor(0xfffff5e8);
                effect.setAlpha(Math.round(strength * 195));
                effect.setStrokeWidth(dp(2));
                for (int line = 0; line < 4; line++) {
                    float row = picture.top + dp(9 + line * 8);
                    canvas.drawLine(picture.left, row, picture.left + dp(27 - line * 3), row + dp(4), effect);
                    canvas.drawLine(picture.right, picture.bottom - (row - picture.top),
                            picture.right - dp(27 - line * 3), picture.bottom - (row - picture.top) - dp(4), effect);
                }
            }
            default -> { }
        }
    }

    private void drawSpark(Canvas canvas, float x, float y, float size) {
        canvas.drawLine(x - size, y, x + size, y, effect);
        canvas.drawLine(x, y - size, x, y + size, effect);
    }

    private void drawParticle(Canvas canvas, float x, float y, float size, boolean heart) {
        particle.reset();
        if (heart) {
            particle.moveTo(0f, .72f);
            particle.cubicTo(-1.25f, -.08f, -.75f, -1.12f, 0f, -.54f);
            particle.cubicTo(.75f, -1.12f, 1.25f, -.08f, 0f, .72f);
        } else {
            particle.moveTo(0f, -.95f);
            particle.cubicTo(-1.45f, .65f, -.58f, .98f, 0f, .98f);
            particle.cubicTo(.65f, .98f, 1.14f, .39f, 0f, -.95f);
        }
        particle.close();
        int transformed = canvas.save();
        canvas.translate(x, y);
        canvas.scale(size, size);
        canvas.drawPath(particle, effect);
        canvas.restoreToCount(transformed);
    }

    private static float pulse(float fraction) { return (float) Math.sin(Math.PI * fraction); }

    private static float eased(String easing, float fraction) {
        return switch (easing) {
            case "ease-in" -> EASE_IN.getInterpolation(fraction);
            case "ease-out" -> EASE_OUT.getInterpolation(fraction);
            case "ease-in-out" -> EASE_IN_OUT.getInterpolation(fraction);
            case "cubic-bezier(0.34, 1.56, 0.64, 1)" -> POP.getInterpolation(fraction);
            case "cubic-bezier(0.22, 1, 0.36, 1)" -> PUNCH.getInterpolation(fraction);
            case "steps(2)" -> (float) Math.floor(fraction * 2f) / 2f;
            default -> fraction;
        };
    }

    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
}
