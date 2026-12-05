package com.campusshowcase.host;

import android.annotation.TargetApi;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import java.util.ArrayList;

/** The backdrop and its floating surfaces share one live display list. */
@TargetApi(31)
final class GlassScene extends FrameLayout {
    private final RenderNode page = new RenderNode("Glass backdrop");
    private final ArrayList<Lens> lenses = new ArrayList<>(2);

    private final GlassUi glass;
    private final GlassScene underlay;

    GlassScene(Context context, GlassUi glass) {
        this(context, glass, null);
    }

    GlassScene(Context context, GlassUi glass, GlassScene underlay) {
        super(context);
        this.glass = glass;
        this.underlay = underlay;
    }

    FrameLayout lens(int tint, float radius) {
        return new Lens(tint, radius, glass.dark, glass.materialTint(tint), true,
                glass.materialOpacity(LiquidGlassRenderer.tintWeight(tint, glass.dark)),
                glass.materialBlur(8f, 24f));
    }

    FrameLayout lens(int tint, float radius, boolean dark, float blur) {
        return new Lens(tint, radius, dark, tint, true, Color.alpha(tint) / 255f,
                8f * blur / AppTheme.SETTINGS_GLASS_DEFAULT_BLUR);
    }

    FrameLayout clearDock(int tint, float radius) {
        return new Lens(tint, radius, glass.dark, glass.materialTint(tint), true,
                glass.materialOpacity(SurfaceGlassRenderer.tintWeight(tint, glass.dark)),
                glass.materialBlur(8f, 24f));
    }

    static FrameLayout worldControl(Context context, GlassUi glass, GlassScene backdrop, int tint, float radius) {
        return worldSurface(context, glass, backdrop, tint, radius, glass.experimentalGlass(), 7f);
    }

    static FrameLayout worldPanel(Context context, GlassUi glass, GlassScene backdrop, int tint, float radius) {
        return worldSurface(context, glass, backdrop, tint, radius, glass.fullGlass(), 16f);
    }

    static FrameLayout dialogPanel(Context context, GlassUi glass, GlassScene backdrop) {
        int tint = glass.dark ? 0x66121212 : 0x99fafafa;
        if (backdrop != null) {
            var panel = backdrop.new Lens(tint, 48, glass.dark, tint, glass.fullGlass(),
                    Color.alpha(tint) / 255f, glass.dark ? 8f : 16f);
            if (panel.material != null) panel.material.useDialogOptics(glass.dark);
            return panel;
        }
        return glass.panel(48, glass.dark ? 0xe6121212 : 0xebfafafa);
    }

    private static FrameLayout worldSurface(Context context, GlassUi glass, GlassScene backdrop,
                                            int tint, float radius, boolean liquid, float blur) {
        if (backdrop != null) {
            int tone = glass.materialTint(tint);
            float opacity = glass.materialOpacity(Color.alpha(tint) * .68f / 255f);
            return backdrop.new Lens(tint, radius, glass.dark, tone, liquid, opacity,
                    glass.materialBlur(blur, 24f));
        }
        var surface = new FrameLayout(context);
        surface.setBackground(worldTint(context, glass, tint, radius));
        surface.setClipToOutline(true);
        return surface;
    }

    static GradientDrawable worldTint(Context context, GlassUi glass, int tint, float radius) {
        var shape = new GradientDrawable();
        shape.setCornerRadius(radius * context.getResources().getDisplayMetrics().density);
        shape.setColor(glass.materialTint(tint));
        return shape;
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        if (!canvas.isHardwareAccelerated()) {
            super.dispatchDraw(canvas);
            return;
        }
        page.setPosition(0, 0, getWidth(), getHeight());
        Canvas recording = page.beginRecording();
        try {
            super.dispatchDraw(recording);
        } finally {
            page.endRecording();
        }
        canvas.drawRenderNode(page);
    }

    @Override public void onDescendantInvalidated(View child, View target) {
        super.onDescendantInvalidated(child, target);
        for (int i = 0; i < lenses.size(); i++) {
            Lens lens = lenses.get(i);
            if (lens.isShown()) lens.invalidate();
        }
    }

    @Override protected void onDetachedFromWindow() {
        page.discardDisplayList();
        super.onDetachedFromWindow();
    }

    private final class Lens extends GlassPress.Frame implements ViewTreeObserver.OnPreDrawListener {
        private final RenderNode strip = new RenderNode("Glass surface backdrop");
        private final float density = getResources().getDisplayMetrics().density;
        private final LiquidGlassRenderer material;
        private final float radius;
        private final int tint;
        private final float blur;
        private final BackdropTransform transform = new BackdropTransform();
        private final BackdropTransform underlayTransform = underlay == null ? null : new BackdropTransform();

        Lens(int tint, float radiusDp, boolean dark, int fallbackTint, boolean liquid, float opacity, float blur) {
            super(GlassScene.this.getContext());
            this.tint = fallbackTint;
            this.blur = blur;
            radius = radiusDp * density;
            material = liquid ? new LiquidGlassRenderer(density, tint, false, true, dark) : null;
            if (material != null) material.setTintWeight(opacity);
            setWillNotDraw(false);
            setClipToOutline(true);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline outline) {
                    outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(),
                            Math.min(radius, Math.min(v.getWidth(), v.getHeight()) * .5f));
                }
            });
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            super.onSizeChanged(w, h, oldW, oldH);
            if (w == 0 || h == 0) return;
            strip.setPosition(0, 0, w, h);
            if (material != null) {
                material.resize(w, h, Math.min(radius, Math.min(w, h) / 2f));
                strip.setRenderEffect(material.liveEffect(density, blur));
            } else if (blur > 0f) {
                float blurPx = blur * density;
                strip.setRenderEffect(RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP));
            }
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            lenses.add(this);
            if (underlay != null) underlay.lenses.add(this);
            getViewTreeObserver().addOnPreDrawListener(this);
        }

        @Override public boolean onPreDraw() {
            if (!isShown()) return true;
            boolean moved = transform.update(GlassScene.this, this);
            if (underlay != null) moved |= underlayTransform.update(underlay, this);
            if (moved) invalidate();
            return true;
        }

        @Override protected void onDraw(Canvas canvas) {
            if (!canvas.isHardwareAccelerated() || !GlassScene.this.isShown() || !page.hasDisplayList()) {
                canvas.drawColor(tint);
                return;
            }
            Canvas recording = strip.beginRecording();
            if (underlay != null && underlay.isShown() && underlay.page.hasDisplayList()) {
                int restore = recording.save();
                recording.concat(underlayTransform.sourceToLocal);
                recording.drawRenderNode(underlay.page);
                recording.restoreToCount(restore);
            }
            recording.concat(transform.sourceToLocal);
            recording.drawRenderNode(page);
            strip.endRecording();
            canvas.drawRenderNode(strip);
            if (material == null) canvas.drawColor(tint);
        }

        @Override protected void onDetachedFromWindow() {
            lenses.remove(this);
            if (underlay != null) underlay.lenses.remove(this);
            getViewTreeObserver().removeOnPreDrawListener(this);
            strip.discardDisplayList();
            super.onDetachedFromWindow();
        }
    }
}
