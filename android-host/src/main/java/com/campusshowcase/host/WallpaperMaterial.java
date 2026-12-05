package com.campusshowcase.host;

import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.RectF;

abstract class WallpaperMaterial {
    abstract void resize(float width, float height, float radius);
    abstract void backdrop(GlassScenery scene, Matrix imageToLocal, float exposure);
    abstract void draw(Canvas canvas, RectF bounds, float radius);
}
