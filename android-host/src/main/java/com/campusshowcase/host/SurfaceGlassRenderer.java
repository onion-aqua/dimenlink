package com.campusshowcase.host;

import android.annotation.TargetApi;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;

/** Single-pass wallpaper transmission and rounded lens for large content surfaces. */
@TargetApi(33)
final class SurfaceGlassRenderer extends WallpaperMaterial {
    private static final String SOURCE = BackdropShaders.SDF + """
            uniform shader clearImage, softImage;
            uniform float2 halfSize, softScale, lightRange;
            uniform float3 mapX, mapY;
            uniform float radius, band, tintWeight, lightStrength, blurMix, exposure, liveBlurRadius, coverage;
            layout(color) uniform half4 tint;

            half4 main(float2 pixel) {
                float2 p = pixel - halfSize;
                float depth = max(0.0, -sdRoundedRect(p, halfSize, radius));
                float2 samplePoint = pixel;
                float rim = 0.0;
                if (depth < band) {
                    float2 n = gradSdRoundedRect(p, halfSize, min(radius * 1.5, min(halfSize.x, halfSize.y)));
                    float t = 1.0 - depth / band;
                    float displacement = band * (1.0 - sqrt(max(0.0, 1.0 - t*t)));
                    samplePoint -= displacement * n;
                    rim = (1.0 - smoothstep(0.45, 1.45, depth)) * abs(dot(n, float2(0.7071, 0.7071)));
                }
                float3 local = float3(samplePoint, 1.0);
                float2 uv = float2(dot(mapX, local), dot(mapY, local));
                half3 bg = clearImage.eval(uv).rgb;
                if (liveBlurRadius > 0.0) {
                    float2 dx = float2(mapX.x, mapY.x) * liveBlurRadius;
                    float2 dy = float2(mapX.y, mapY.y) * liveBlurRadius;
                    bg = bg * 0.36 + 0.16 * (clearImage.eval(uv + dx).rgb + clearImage.eval(uv - dx).rgb
                            + clearImage.eval(uv + dy).rgb + clearImage.eval(uv - dy).rgb);
                } else {
                    bg = mix(bg, softImage.eval(uv * softScale).rgb, blurMix);
                }
                bg *= exposure;
                half3 face = mix(bg, tint.rgb, tintWeight);
                float brightness = dot(face, float3(0.213, 0.715, 0.072));
                if (brightness < lightRange.x)
                    face = mix(face, half3(1), (lightRange.x - brightness) / (1.0 - brightness));
                else if (brightness > lightRange.y)
                    face *= lightRange.y / brightness;
                return half4(min(half3(1), face + rim * lightStrength) * coverage, coverage);
            }
            """;
    private final RuntimeShader shader = new RuntimeShader(SOURCE);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix inverse = new Matrix();
    private final float[] matrix = new float[9];
    private final float bevel;
    private final float liveBlurRadius;
    private final boolean dark;
    private GlassScenery bound;

    static float tintWeight(int tint, boolean dark) {
        return (dark ? .75f : .57f) * Color.alpha(tint) / 255f;
    }

    void setTintWeight(float opacity) {
        shader.setFloatUniform("tintWeight", opacity);
    }

    SurfaceGlassRenderer(float density, int tint, boolean dark, float blurMix, boolean replaceBackdrop) {
        this.dark = dark;
        bevel = 12f * density;
        liveBlurRadius = 16f * density * blurMix;
        paint.setShader(shader);
        shader.setColorUniform("tint", tint | 0xff000000);
        shader.setFloatUniform("tintWeight", tintWeight(tint, dark));
        shader.setFloatUniform("lightStrength", dark ? .28f : .48f);
        shader.setFloatUniform("blurMix", blurMix);
        // Conversation rows already transmit the wallpaper through the sampled image.
        shader.setFloatUniform("coverage", replaceBackdrop ? 1f : .96f);
    }

    @Override void resize(float width, float height, float radius) {
        shader.setFloatUniform("halfSize", width / 2f, height / 2f);
        shader.setFloatUniform("radius", radius);
        shader.setFloatUniform("band", Math.min(bevel, Math.min(width, height) / 2f));
    }

    @Override void backdrop(GlassScenery scene, Matrix imageToLocal, float exposure) {
        if (scene != bound) {
            scene.bindTextures(shader);
            // PixelCopy strips share one texture. Sample around each pixel to soften their live backdrop.
            boolean strip = scene.clear == scene.frosted && scene.clear.getWidth() > 1;
            shader.setFloatUniform("liveBlurRadius", strip ? liveBlurRadius : 0f);
            shader.setFloatUniform("lightRange", strip && !dark ? .65f : 0f, strip && dark ? .39f : 1f);
            bound = scene;
        }
        imageToLocal.invert(inverse);
        inverse.getValues(matrix);
        shader.setFloatUniform("mapX", matrix[0], matrix[1], matrix[2]);
        shader.setFloatUniform("mapY", matrix[3], matrix[4], matrix[5]);
        shader.setFloatUniform("exposure", exposure);
    }

    @Override void draw(Canvas canvas, RectF bounds, float radius) {
        canvas.drawRoundRect(bounds, radius, radius, paint);
    }
}
