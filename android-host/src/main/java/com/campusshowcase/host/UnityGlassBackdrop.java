package com.campusshowcase.host;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;

/** Samples only the strip behind Unity's native controls, before Android overlays are composed. */
final class UnityGlassBackdrop implements Choreographer.FrameCallback {
    final ViewGroup controls;
    private final View player;
    private final int sampleDivisor;
    private final GlassSampleCadence cadence;
    private final Choreographer frames = Choreographer.getInstance();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final int[] rowXY = new int[2], surfaceXY = new int[2];
    private final Rect region = new Rect();
    private SurfaceView surface;
    private boolean active, copying;
    private GlassScenery visible, spare;

    UnityGlassBackdrop(View player, ViewGroup controls, PerformanceSettings performance) {
        this.player = player;
        this.controls = controls;
        sampleDivisor = 4 - performance.glassDetail();
        cadence = new GlassSampleCadence(performance.glassCadence());
    }

    GlassScenery current() { return visible; }

    void start() {
        if (active) return;
        active = true;
        if (!copying) frames.postFrameCallback(this);
    }

    void stop() {
        active = false;
        frames.removeFrameCallback(this);
    }

    @Override public void doFrame(long frameTimeNanos) {
        if (!active || copying) return;
        if (!cadence.due(frameTimeNanos)) {
            frames.postFrameCallback(this);
            return;
        }
        if (surface == null || !surface.isAttachedToWindow()) surface = findSurface(player);
        int w = controls.getWidth(), h = controls.getHeight();
        if (surface == null || !controls.isShown() || w == 0 || h == 0 || surface.getWidth() == 0
                || surface.getHeight() == 0 || !surface.getHolder().getSurface().isValid()) {
            frames.postFrameCallbackDelayed(this, 220);
            return;
        }
        controls.getLocationInWindow(rowXY);
        surface.getLocationInWindow(surfaceXY);
        Rect buffer = surface.getHolder().getSurfaceFrame();
        float sx = (float) buffer.width() / surface.getWidth(), sy = (float) buffer.height() / surface.getHeight();
        int x = rowXY[0] - surfaceXY[0], y = rowXY[1] - surfaceXY[1];
        region.set(Math.round(x * sx), Math.round(y * sy), Math.round((x + w) * sx), Math.round((y + h) * sy));
        if (!buffer.contains(region) || region.isEmpty()) {
            frames.postFrameCallbackDelayed(this, 220);
            return;
        }
        int tw = Math.max(1, w / sampleDivisor), th = Math.max(1, h / sampleDivisor);
        if (spare == null || spare.clear.getWidth() != tw || spare.clear.getHeight() != th) {
            spare = GlassScenery.surfaceStrip(Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888));
        }
        GlassScenery next = spare;
        copying = true;
        try {
            PixelCopy.request(surface, region, next.clear, result -> {
                copying = false;
                if (active && result == PixelCopy.SUCCESS) {
                    spare = visible;
                    visible = next;
                    controls.invalidate();
                    for (int i = 0; i < controls.getChildCount(); i++) controls.getChildAt(i).invalidate();
                }
                if (active) {
                    if (result == PixelCopy.SUCCESS) frames.postFrameCallback(this);
                    else frames.postFrameCallbackDelayed(this, 220);
                }
            }, main);
        } catch (IllegalArgumentException unavailable) {
            copying = false;
            frames.postFrameCallbackDelayed(this, 220);
        }
    }

    private static SurfaceView findSurface(View view) {
        if (view instanceof SurfaceView surface) return surface;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                SurfaceView match = findSurface(group.getChildAt(i));
                if (match != null) return match;
            }
        }
        return null;
    }
}
