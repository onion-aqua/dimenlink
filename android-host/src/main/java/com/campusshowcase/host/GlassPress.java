package com.campusshowcase.host;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.util.StateSet;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;

/** LiquidButton feedback driven by the native pressed state and drawable hotspot. */
public final class GlassPress extends Drawable {
    private static final int[] PRESSED = {android.R.attr.state_enabled, android.R.attr.state_pressed};
    private final View face;
    private final boolean deformFace;
    private final float cornerLimitPx;
    private final float growth;
    private float radius;
    private final Paint light = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix hotspotMatrix = new Matrix();
    private final Matrix drawingMatrix = new Matrix();
    private final Path outline = new Path();
    private int outlineWidth = -1, outlineHeight = -1;
    private RadialGradient spot;
    private final ValueAnimator spring = ValueAnimator.ofFloat(0f, 1f);
    private boolean pressed;
    private int alpha = 255;
    private float hotspotX = Float.NaN, hotspotY, originX, originY;
    private float progress, initialProgress, dragX, dragY, releaseX, releaseY;

    /** Install on a Frame or TextButton. The layout and its native hit rectangle stay stationary. */
    public static void attach(View face) {
        face.setForeground(new GlassPress(face, true, Float.POSITIVE_INFINITY));
    }

    /** Add the moving highlight over a fixed glass surface in its own corner geometry. */
    static void attachSurface(View face, float cornerDp) {
        float cornerPx = cornerDp * face.getResources().getDisplayMetrics().density;
        face.setForeground(new GlassPress(face, false, cornerPx));
    }

    private GlassPress(View face, boolean deformFace, float cornerLimitPx) {
        this.face = face;
        this.deformFace = deformFace;
        this.cornerLimitPx = cornerLimitPx;
        float density = face.getResources().getDisplayMetrics().density;
        growth = 4f * density;
        light.setColor(Color.WHITE);
        light.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.ADD));
        spring.setDuration(850);
        // Unit step response for the reference spring (stiffness 300, damping ratio 0.5).
        spring.setInterpolator(fraction -> {
            if (fraction >= 1f) return 1f;
            double seconds = fraction * .85;
            double wave = Math.cos(15 * seconds) + Math.sin(15 * seconds) / Math.sqrt(3);
            return (float) (1 - Math.exp(-Math.sqrt(75) * seconds) * wave);
        });
        spring.addUpdateListener(animation -> {
            float t = animation.getAnimatedFraction();
            progress = initialProgress + ((pressed ? 1f : 0f) - initialProgress) * t;
            if (!pressed) {
                dragX = releaseX * (1f - t);
                dragY = releaseY * (1f - t);
            }
            invalidateSelf();
        });
    }

    @Override public boolean isStateful() { return true; }

    @Override protected boolean onStateChange(int[] state) {
        boolean down = StateSet.stateSetMatches(PRESSED, state);
        if (pressed == down) return false;
        spring.cancel();
        pressed = down;
        initialProgress = progress;
        if (down) {
            originX = Float.isNaN(hotspotX) ? face.getWidth() * .5f : hotspotX;
            originY = Float.isNaN(hotspotX) ? face.getHeight() * .5f : hotspotY;
            dragX = dragY = 0f;
        } else {
            releaseX = dragX;
            releaseY = dragY;
            hotspotX = Float.NaN;
        }
        spring.start();
        return true;
    }

    @Override public void setHotspot(float x, float y) {
        hotspotX = x;
        hotspotY = y;
        if (pressed) {
            dragX = x - originX;
            dragY = y - originY;
            invalidateSelf();
        }
    }

    private Matrix drawingMatrix() {
        float width = face.getWidth(), height = face.getHeight();
        float longest = Math.max(1f, Math.max(width, height));
        // Reserve at most 2 dp per end at rest. Even a spring overshoot fits the original face.
        float inset = Math.max(0f, Math.min(1.4f, 1f - .82f * progress));
        float scale = 1f - Math.min(.12f, growth / longest) * inset;
        float distance = (float) Math.hypot(dragX, dragY);
        float reach = Math.max(distance, Math.max(1f, Math.min(width, height) * .5f));
        // A uniform scale about a point inside the oval keeps the transformed outline inside it.
        float pivotX = width * (.5f + .45f * dragX / reach);
        float pivotY = height * (.5f + .45f * dragY / reach);
        drawingMatrix.setScale(scale, scale, pivotX, pivotY);
        return drawingMatrix;
    }

    static void mapToBackdrop(View view, Matrix toWindow) {
        if (view.getForeground() instanceof GlassPress press && press.deformFace)
            toWindow.preConcat(press.drawingMatrix());
    }

    private static int beginFace(View view, Canvas canvas) {
        int save = canvas.getSaveCount();
        if (view.getForeground() instanceof GlassPress press && press.deformFace) {
            canvas.save();
            canvas.concat(press.drawingMatrix());
            int w = view.getWidth(), h = view.getHeight();
            if (w != press.outlineWidth || h != press.outlineHeight) {
                press.outlineWidth = w;
                press.outlineHeight = h;
                press.outline.rewind();
                float corner = Math.min(w, h) * .5f;
                press.outline.addRoundRect(0, 0, w, h, corner, corner, Path.Direction.CW);
            }
            canvas.clipPath(press.outline);
        }
        return save;
    }

    static class Frame extends FrameLayout {
        Frame(Context context) { super(context); }

        @Override public void draw(Canvas canvas) {
            int save = beginFace(this, canvas);
            super.draw(canvas);
            canvas.restoreToCount(save);
        }
    }

    static final class TextButton extends Button {
        TextButton(Context context) { super(context); }

        @Override public void draw(Canvas canvas) {
            int save = beginFace(this, canvas);
            super.draw(canvas);
            canvas.restoreToCount(save);
        }
    }

    @Override protected void onBoundsChange(Rect bounds) {
        float halfShortSide = .5f * Math.min(bounds.width(), bounds.height());
        radius = Math.min(cornerLimitPx, halfShortSide);
        float reach = 3f * halfShortSide;
        if (reach <= 0f) return;
        spot = new RadialGradient(0, 0, reach,
                new int[]{Color.WHITE, Color.WHITE, 0xd7ffffff, 0x80ffffff, 0x28ffffff, 0x00ffffff},
                new float[]{0f, .5f, .625f, .75f, .875f, 1f}, Shader.TileMode.CLAMP);
    }

    @Override public void draw(Canvas canvas) {
        if (progress <= 0f || spot == null) return;
        Rect b = getBounds();
        float x = Math.max(b.left, Math.min(b.right, originX + dragX));
        float y = Math.max(b.top, Math.min(b.bottom, originY + dragY));
        light.setShader(null);
        light.setAlpha(Math.round(alpha * .08f * progress));
        canvas.drawRoundRect(b.left, b.top, b.right, b.bottom, radius, radius, light);
        hotspotMatrix.setTranslate(x, y);
        spot.setLocalMatrix(hotspotMatrix);
        light.setShader(spot);
        light.setAlpha(Math.round(alpha * .15f * progress));
        canvas.drawRoundRect(b.left, b.top, b.right, b.bottom, radius, radius, light);
    }

    @Override public void jumpToCurrentState() {
        spring.cancel();
        progress = pressed ? 1f : 0f;
        if (!pressed) dragX = dragY = 0f;
        invalidateSelf();
    }

    @Override public void setAlpha(int value) { alpha = value; invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { light.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
