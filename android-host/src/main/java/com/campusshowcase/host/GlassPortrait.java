package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Path;
import android.widget.ImageView;

/** Exposes a narrow glass rim while keeping the portrait and its touch target at their original size. */
final class GlassPortrait extends ImageView {
    private final Path imageClip = new Path();

    GlassPortrait(Context context, GlassUi glass, int tint) {
        super(context);
        setBackground(glass.surfaceDrawable(this, tint, 80));
        setClipToOutline(true);
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        float inset = 2 * getResources().getDisplayMetrics().density;
        imageClip.rewind();
        imageClip.addOval(inset, inset, w - inset, h - inset, Path.Direction.CW);
    }

    @Override protected void onDraw(Canvas canvas) {
        int save = canvas.save();
        canvas.clipPath(imageClip);
        super.onDraw(canvas);
        canvas.restoreToCount(save);
    }
}
