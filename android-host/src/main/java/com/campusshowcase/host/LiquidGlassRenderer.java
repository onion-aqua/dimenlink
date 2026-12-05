package com.campusshowcase.host;

import android.annotation.TargetApi;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;

/** Native View adapter for Kyant's backdrop lens and directional highlight shaders. */
@TargetApi(33)
final class LiquidGlassRenderer extends WallpaperMaterial {
    private static final String WALLPAPER = """
            uniform shader clearImage, softImage;
            uniform float3 mapX, mapY;
            uniform float2 softScale;
            uniform float exposure, blurMix;
            half4 main(float2 p) {
                float3 point = float3(p, 1.0);
                float2 uv = float2(dot(mapX, point), dot(mapY, point));
                half4 c = mix(clearImage.eval(uv), softImage.eval(uv * softScale), blurMix);
                return half4(c.rgb * exposure, c.a);
            }
            """;
    private static final String FINISH = BackdropShaders.SDF + """
            uniform shader lensImage, highlight;
            uniform float2 halfSize;
            uniform float2 lightRange;
            uniform float corner, tintAmount, reflection, brightnessLift, plainHighlight, rimWidth;
            layout(color) uniform half4 tint;
            half4 main(float2 p) {
                half3 transmitted = lensImage.eval(p).rgb;
                float y = dot(transmitted, float3(0.213, 0.715, 0.072));
                half3 vibrant = clamp(mix(float3(y), transmitted, 1.5) + brightnessLift, 0.0, 1.0);
                half3 face = mix(vibrant, tint.rgb, tintAmount);
                float brightness = dot(face, float3(0.213, 0.715, 0.072));
                if (brightness < lightRange.x)
                    face = mix(face, half3(1.0), (lightRange.x - brightness) / (1.0 - brightness));
                else if (brightness > lightRange.y)
                    face *= lightRange.y / brightness;
                float depth = -sdRoundedRect(p - halfSize, halfSize, corner);
                if (depth < 1.45 * rimWidth) {
                    float rim = 1.0 - smoothstep(0.45, 1.45, depth / rimWidth);
                    half3 edge = mix(highlight.eval(p).rgb, half3(1.0), plainHighlight);
                    face = min(half3(1.0), face + edge * (rim * reflection));
                }
                return half4(face * 0.96, 0.96);
            }
            """;
    private final RuntimeShader wallpaper, lens, highlight = new RuntimeShader(BackdropShaders.HIGHLIGHT);
    private final RuntimeShader finish = new RuntimeShader(FINISH);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix inverse = new Matrix();
    private final float[] values = new float[9];
    private final float density;
    private final boolean live;
    private float refractionAmount = 24f;
    private GlassScenery bound;

    LiquidGlassRenderer(float density, int tint, boolean lowMemory, boolean live, boolean dark) {
        this(density, tint, lowMemory, live, dark, false);
    }

    LiquidGlassRenderer(float density, int tint, boolean lowMemory, boolean live, boolean dark, boolean dispersion) {
        this.density = density;
        this.live = live;
        boolean disperse = dispersion && !lowMemory;
        lens = new RuntimeShader(disperse ? BackdropShaders.DISPERSION : BackdropShaders.LENS);
        if (disperse) lens.setFloatUniform("chromaticAberration", 1f);
        wallpaper = live ? null : new RuntimeShader(WALLPAPER);
        lens.setFloatUniform("offset", 0f, 0f);
        lens.setFloatUniform("depthEffect", 0f);
        highlight.setColorUniform("color", Color.WHITE);
        highlight.setFloatUniform("angle", (float) Math.PI / 4f);
        highlight.setFloatUniform("falloff", 1f);
        finish.setColorUniform("tint", tint | 0xff000000);
        setTintWeight(tintWeight(tint, dark));
        if (!live) setWallpaperBlur(.48f);
        finish.setFloatUniform("lightRange", 0f, 1f);
        finish.setFloatUniform("reflection", dark ? .29f : .50f);
        finish.setFloatUniform("brightnessLift", 0f);
        finish.setFloatUniform("plainHighlight", 0f);
        finish.setFloatUniform("rimWidth", 1f);
        paint.setShader(finish);
    }

    void useDialogOptics(boolean dark) {
        refractionAmount = 48f;
        lens.setFloatUniform("depthEffect", 1f);
        finish.setFloatUniform("brightnessLift", dark ? 0f : .20f);
        finish.setFloatUniform("plainHighlight", 1f);
        finish.setFloatUniform("reflection", .38f);
        finish.setFloatUniform("rimWidth", .5f * density);
    }

    void resize(float w, float h, float radius) {
        float height = Math.max(.01f, Math.min((live ? 24f : 12f) * density, Math.min(w, h) * .5f));
        lens.setFloatUniform("size", w, h);
        lens.setFloatUniform("cornerRadii", radius, radius, radius, radius);
        lens.setFloatUniform("refractionHeight", height);
        lens.setFloatUniform("refractionAmount", -Math.min(refractionAmount * density, Math.min(w,h) * .5f));
        highlight.setFloatUniform("size", w, h);
        highlight.setFloatUniform("cornerRadii", radius, radius, radius, radius);
        finish.setFloatUniform("halfSize", w * .5f, h * .5f);
        finish.setFloatUniform("corner", radius);
        finish.setInputShader("highlight", highlight);
        if (!live && bound != null) finish.setInputShader("lensImage", lens);
    }

    void backdrop(GlassScenery scene, Matrix imageToPanel, float exposure) {
        if (bound != scene) {
            bound = scene;
            scene.bindTextures(wallpaper);
        }
        imageToPanel.invert(inverse);
        inverse.getValues(values);
        wallpaper.setFloatUniform("mapX", values[0], values[1], values[2]);
        wallpaper.setFloatUniform("mapY", values[3], values[4], values[5]);
        wallpaper.setFloatUniform("exposure", exposure);
        lens.setInputShader("content", wallpaper);
        finish.setInputShader("lensImage", lens);
    }

    static float tintWeight(int tint, boolean dark) {
        float strength = Color.alpha(tint) == 255 ? .84f : dark ? .72f : .45f;
        return strength * Color.alpha(tint) / 255f;
    }

    void setTintWeight(float opacity) {
        finish.setFloatUniform("tintAmount", opacity);
    }

    void setWallpaperBlur(float blur) {
        wallpaper.setFloatUniform("blurMix", blur);
    }

    void setComposerContrast(boolean dark, float tintWeight) {
        finish.setFloatUniform("tintAmount", tintWeight);
        finish.setFloatUniform("lightRange", dark ? 0f : .65f, dark ? .39f : 1f);
    }

    RenderEffect liveEffect(float density, float blurDp) {
        RenderEffect refraction = RenderEffect.createRuntimeShaderEffect(lens, "content");
        float blurPx = blurDp * density;
        if (blurPx > 0) {
            RenderEffect blur = RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP);
            refraction = RenderEffect.createChainEffect(refraction, blur);
        }
        return RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(finish, "lensImage"), refraction);
    }

    void draw(Canvas canvas, RectF bounds, float radius) {
        canvas.drawRoundRect(bounds, radius, radius, paint);
    }
}
