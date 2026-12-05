/*
 * Toggle and slider motion adapted from AndroidLiquidGlass 2.0.0-alpha03.
 * Copyright 2025 Kyant. Licensed under the Apache License, Version 2.0.
 * https://www.apache.org/licenses/LICENSE-2.0
 */
package com.campusshowcase.host;

import android.animation.ValueAnimator;
import android.app.ActivityManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.SeekBar;
import android.widget.Switch;

/** Native controls with the AndroidLiquidGlass alpha03 toggle and slider thumb. */
final class LiquidControls {
    private LiquidControls() {}

    static Switch toggle(Context context, GlassUi glass) {
        return glass.experimentalGlass() ? new Toggle(context, glass) : new Switch(context);
    }

    static CompoundButton check(Context context, GlassUi glass) {
        return glass.experimentalGlass() ? new Toggle(context, glass) : new CheckBox(context);
    }

    static SeekBar slider(Context context, GlassUi glass, ColorStateList ink) {
        if (glass.experimentalGlass()) return new Slider(context, glass);
        SeekBar bar = new SeekBar(context);
        bar.setProgressTintList(ink);
        bar.setThumbTintList(ink);
        bar.setProgressBackgroundTintList(ColorStateList.valueOf((ink.getDefaultColor() & 0xffffff) | 0x66000000));
        return bar;
    }

    private static int dp(View view, float value) {
        return Math.round(view.getResources().getDisplayMetrics().density * value);
    }

    private static float clamp(float value, float low, float high) {
        return Math.max(low, Math.min(value, high));
    }

    private static GradientDrawable spacer(View owner, int width, int height) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(Color.TRANSPARENT);
        shape.setSize(dp(owner, width), dp(owner, height));
        return shape;
    }

    private static final class Toggle extends Switch {
        final Thumb thumb;
        final int slop;
        float startY, lastX, fraction, startX;
        boolean tracking, dragging;
        int pointerId;

        Toggle(Context context, GlassUi glass) {
            super(context);
            setShowText(false);
            setTrackTintList(null);
            setThumbTintList(null);
            setTrackDrawable(spacer(this, 64, 28));
            setThumbDrawable(spacer(this, 32, 24));
            setSwitchMinWidth(dp(this, 64));
            setSwitchPadding(dp(this, 12));
            setMinHeight(dp(this, 48));
            setPaddingRelative(getPaddingStart(), getPaddingTop(), dp(this, 12), getPaddingBottom());
            slop = ViewConfiguration.get(context).getScaledTouchSlop();
            thumb = new Thumb(this, glass, true);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            thumb.track.set(getTrackDrawable().getBounds());
            thumb.draw(canvas, tracking && dragging ? fraction : isChecked() ? 1f : 0f);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN && isEnabled()) {
                Rect bounds = getTrackDrawable().getBounds();
                startX = lastX = event.getX();
                startY = event.getY();
                tracking = startX >= bounds.left - slop && startX <= bounds.right + slop;
                if (tracking) {
                    pointerId = event.getPointerId(0);
                    fraction = isChecked() ? 1f : 0f;
                    dragging = false;
                    drawableHotspotChanged(startX, startY);
                    setPressed(true);
                }
            }
            if (!tracking) return super.onTouchEvent(event);
            int index = event.findPointerIndex(pointerId);
            if (action == MotionEvent.ACTION_CANCEL || index < 0 || !isEnabled()) {
                endTouch();
                return true;
            }
            float x = event.getX(index);
            if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
                float dx = Math.abs(x - startX), dy = Math.abs(event.getY(index) - startY);
                if (!dragging && dy > slop && dy > dx) {
                    endTouch();
                    return true;
                }
                if (!dragging && dx > slop) {
                    dragging = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (dragging) {
                    float delta = (x - lastX) / (20f * thumb.density);
                    fraction = clamp(fraction + (getLayoutDirection() == LAYOUT_DIRECTION_RTL ? -delta : delta), 0f, 1f);
                    lastX = x;
                    invalidate();
                }
            }
            if (action == MotionEvent.ACTION_POINTER_UP && event.getActionIndex() == index) {
                int next = index == 0 ? 1 : 0;
                pointerId = event.getPointerId(next);
                startX = lastX = event.getX(next);
                startY = event.getY(next);
            }
            if (action == MotionEvent.ACTION_UP) {
                if (dragging) setChecked(fraction >= .5f);
                else performClick();
                endTouch();
            }
            return true;
        }

        private void endTouch() {
            tracking = dragging = false;
            setPressed(false);
            invalidate();
        }
    }

    private static final class Slider extends SeekBar {
        final Thumb thumb;
        float grabOffset;

        Slider(Context context, GlassUi glass) {
            super(context);
            setThumb(null);
            setThumbOffset(0);
            setProgressDrawable(new ColorDrawable(Color.TRANSPARENT));
            setSplitTrack(false);
            int inset = dp(this, 28);
            setPadding(inset, 0, inset, 0);
            setMinimumHeight(dp(this, 48));
            thumb = new Thumb(this, glass, false);
        }

        private float fraction() {
            return (getProgress() - getMin()) / (float) Math.max(1, getMax() - getMin());
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cy = getHeight() * .5f, radius = 3f * thumb.density;
            thumb.track.set(getPaddingLeft(), cy - radius, getWidth() - getPaddingRight(), cy + radius);
            thumb.draw(canvas, fraction());
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                thumb.touching = isEnabled();
                invalidate();
                float visual = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? 1f - fraction() : fraction();
                float valueX = thumb.track.left + visual * thumb.track.width();
                grabOffset = thumb.bounds.contains(event.getX(), event.getY()) ? valueX - event.getX() : 0f;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                thumb.touching = false;
                invalidate();
            }
            // The native seek bar delivers fromUser, keyboard and accessibility range actions.
            if (grabOffset == 0f) return super.onTouchEvent(event);
            MotionEvent shifted = MotionEvent.obtain(event);
            shifted.offsetLocation(grabOffset, 0f);
            boolean handled = super.onTouchEvent(shifted);
            shifted.recycle();
            return handled;
        }
    }

    private static final class Spring {
        final float stiffness, friction;
        float value, speed;

        Spring(float initial, float stiffness, float dampingRatio) {
            value = initial;
            this.stiffness = stiffness;
            friction = 2f * dampingRatio * (float) Math.sqrt(stiffness);
        }

        void step(float target, float dt) {
            speed += (stiffness * (target - value) - friction * speed) * dt;
            value += speed * dt;
        }

        boolean moving(float target) {
            if (Math.abs(value - target) > .001f || Math.abs(speed) > .02f) return true;
            value = target;
            speed = 0f;
            return false;
        }
    }

    private static final class Thumb {
        final View owner;
        final boolean toggle, dark;
        final float density;
        final int trackColor, accent;
        final Drawable material;
        final RectF track = new RectF(), bounds = new RectF();
        final Path clip = new Path();
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Spring position = new Spring(0, 1000, 1), velocity = new Spring(0, 300, .5f);
        final Spring pressure = new Spring(0, 1000, 1);
        final Spring scaleX = new Spring(1, 250, .6f), scaleY = new Spring(1, 250, .7f);
        long lastFrame;
        float lastTarget;
        boolean engaged, touching;
        Lens lens;

        Thumb(View owner, GlassUi glass, boolean toggle) {
            this.owner = owner;
            this.toggle = toggle;
            dark = glass.dark;
            density = owner.getResources().getDisplayMetrics().density;
            trackColor = glass.dark ? 0x5c787880 : 0x33787878;
            accent = toggle ? (glass.dark ? 0xff30d158 : 0xff34c759) : (glass.dark ? 0xff0091ff : 0xff0088ff);
            material = glass.controlDrawable(owner, 0x20ffffff);
        }

        void advance(float target) {
            long now = SystemClock.uptimeMillis();
            boolean pressed = owner.isEnabled() && (touching || owner.isPressed());
            if (lastFrame == 0 || !ValueAnimator.areAnimatorsEnabled()) {
                position.value = target;
                position.speed = 0;
                velocity.value = velocity.speed = 0;
                pressure.value = pressed ? 1f : 0f;
                scaleX.value = scaleY.value = pressed ? 1.5f : 1f;
                pressure.speed = scaleX.speed = scaleY.speed = 0;
                engaged = pressed;
            } else {
                if (pressed || target != lastTarget) engaged = true;
                else if (Math.abs(position.value - target) < .025f) engaged = false;
                float down = engaged ? 1f : 0f, size = 1f + .5f * down;
                float dt = Math.min(now - lastFrame, 64) * .001f;
                int steps = Math.max(1, (int) Math.ceil(dt * 240));
                for (int i = 0; i < steps; ++i) {
                    float h = dt / steps;
                    position.step(target, h);
                    velocity.step(position.speed, h);
                    pressure.step(down, h);
                    scaleX.step(size, h);
                    scaleY.step(size, h);
                }
                boolean moving = position.moving(target) | velocity.moving(0) | pressure.moving(down)
                        | scaleX.moving(size) | scaleY.moving(size);
                if (moving || (engaged && !pressed)) owner.postInvalidateOnAnimation();
            }
            lastFrame = now;
            lastTarget = target;
        }

        void draw(Canvas canvas, float target) {
            advance(target);
            if (track.isEmpty()) return;
            boolean rtl = owner.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            float value = clamp(position.value, 0, 1), visual = rtl ? 1f - value : value;
            float cx = toggle ? track.left + (22f + 20f * visual) * density
                    : track.left + clamp(track.width() * visual, 10f * density, track.width() - 10f * density);
            float speed = velocity.value / (toggle ? 50f : 10f);
            float sx = scaleX.value / (1f - clamp(speed * .75f, -.2f, .2f));
            float sy = scaleY.value * (1f - clamp(speed * .25f, -.2f, .2f));
            // Use the same final bounds for drawing, hit testing and the live backdrop sample.
            float margin = Math.min(4f * density, owner.getWidth() * .05f);
            float left = toggle ? Math.max(margin, track.left - 6f * density) : margin;
            float right = toggle ? Math.min(owner.getWidth() - margin, track.right + 6f * density)
                    : owner.getWidth() - margin;
            float shadow = Math.min(6f * density, owner.getHeight() * .125f);
            float hw = Math.min(20f * density * sx, (right - left) * .5f);
            float hh = Math.min(12f * density * sy, owner.getHeight() * .5f - shadow);
            if (hw <= 0 || hh <= 0) return;
            cx = clamp(cx, left + hw, right - hw);
            float cy = clamp(track.centerY(), shadow + hh, owner.getHeight() - shadow - hh);
            bounds.set(cx - hw, cy - hh, cx + hw, cy + hh);
            drawTrack(canvas, value, rtl);
            int save = canvas.save();
            float radius = bounds.height() * .5f, p = clamp(pressure.value, 0, 1);
            paint.setColor(0x0d000000);
            paint.setShadowLayer(4f * density, 0, 2f * density, 0x0d000000);
            canvas.drawRoundRect(bounds, radius, radius, paint);
            paint.clearShadowLayer();
            if (p > .001f) {
                clip.rewind();
                clip.addRoundRect(bounds, radius, radius, Path.Direction.CW);
                canvas.clipPath(clip);
                material.setBounds(Math.round(bounds.left), Math.round(bounds.top),
                        Math.round(bounds.right), Math.round(bounds.bottom));
                if (canvas.isHardwareAccelerated() && Build.VERSION.SDK_INT >= 33) {
                    if (lens == null) lens = new Lens(owner.getContext());
                    lens.draw(canvas, this, value, rtl, p);
                } else {
                    drawContents(canvas, value, rtl, p);
                }
            }
            paint.setColor(Color.argb(Math.round((1f - p) * 255), 255, 255, 255));
            canvas.drawRoundRect(bounds, radius, radius, paint);
            canvas.restoreToCount(save);
        }

        void drawContents(Canvas canvas, float value, boolean rtl, float p) {
            material.draw(canvas);
            int save = canvas.save();
            float end = toggle ? .75f : 1f;
            canvas.scale(2f / 3f + (end - 2f / 3f) * p, end * p, bounds.centerX(), bounds.centerY());
            drawTrack(canvas, value, rtl);
            canvas.restoreToCount(save);
        }

        void drawTrack(Canvas canvas, float value, boolean rtl) {
            float r = track.height() * .5f;
            paint.setColor(toggle ? toggleColor(value) : trackColor);
            canvas.drawRoundRect(track, r, r, paint);
            if (!toggle) {
                float filled = value * track.width();
                paint.setColor(accent);
                canvas.drawRoundRect(rtl ? track.right - filled : track.left, track.top,
                        rtl ? track.right : track.left + filled, track.bottom, r, r, paint);
            }
        }

        // Compose Color.lerp interpolates the unpremultiplied track and accent in Oklab.
        private int toggleColor(float t) {
            if (t <= 0f) return trackColor;
            if (t >= 1f) return accent;
            float l = dark ? .575336f + .180215f*t : .572683f + .157641f*t;
            float a = dark ? .003348f - .177965f*t : -.163837f*t;
            float b = dark ? -.011665f + .125134f*t : .104601f*t;
            double x = Math.pow(l + .39633778*a + .21580376*b, 3);
            double y = Math.pow(l - .10556135*a - .06385417*b, 3);
            double z = Math.pow(l - .08948418*a - 1.29148555*b, 3);
            int alpha = Color.alpha(trackColor);
            return Color.argb(Math.round(alpha + (255 - alpha)*t),
                    srgb(4.07674166*x - 3.30771159*y + .23096993*z),
                    srgb(-1.268438*x + 2.6097574*y - .3413194*z),
                    srgb(-.00419609*x - .70341861*y + 1.7076147*z));
        }

        private static int srgb(double linear) {
            double channel = linear <= .0031308 ? 12.92*linear : 1.055*Math.pow(linear, 1.0/2.4) - .055;
            return Math.round(clamp((float) channel, 0, 1) * 255);
        }
    }

    /** Alpha03's circular refraction profile and seven dispersion samples for a capsule. */
    @android.annotation.TargetApi(33)
    private static final class Lens {
        final RuntimeShader shader;
        final RuntimeShader edge = new RuntimeShader(BackdropShaders.SDF + """
                uniform float2 halfSize;
                uniform float density, press;
                half4 main(float2 xy) {
                    float2 pos = xy - halfSize;
                    float radius = halfSize.y;
                    float depth = -sdRoundedRect(pos, halfSize, radius);
                    float softness = 4.0 * density * press;
                    float shifted = sdRoundedRect(pos - float2(0, softness), halfSize, radius);
                    float shadow = smoothstep(-softness, softness, shifted) * 0.15 * press;
                    float rim = (1.0 - smoothstep(density/6.0, density/2.0, depth)) * press;
                    float facing = rim > 0.0
                        ? dot(gradSdRoundedRect(pos, halfSize, radius), float2(0.707107)) : 0.0;
                    float shine = rim * abs(facing);
                    return half4(half3(shine * step(0.0, facing)), shine + (1.0-shine)*shadow);
                }
                """);
        final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RenderNode node = new RenderNode("Liquid control thumb");
        float lastPressure = -1f;

        Lens(Context context) {
            boolean disperse = !context.getSystemService(ActivityManager.class).isLowRamDevice();
            shader = new RuntimeShader(disperse ? BackdropShaders.DISPERSION : BackdropShaders.LENS);
            if (disperse) shader.setFloatUniform("chromaticAberration", 1f);
            shader.setFloatUniform("offset", 0f, 0f);
            shader.setFloatUniform("depthEffect", 0f);
        }

        void draw(Canvas canvas, Thumb thumb, float value, boolean rtl, float p) {
            Rect bounds = thumb.material.getBounds();
            int w = bounds.width(), h = bounds.height();
            boolean resized = node.setPosition(0, 0, w, h);
            Canvas layer = node.beginRecording(w, h);
            layer.translate(-bounds.left, -bounds.top);
            thumb.drawContents(layer, value, rtl, p);
            node.endRecording();
            float radius = h * .5f;
            if (p != lastPressure || resized) {
                float d = thumb.density;
                shader.setFloatUniform("size", (float) w, (float) h);
                shader.setFloatUniform("cornerRadii", radius, radius, radius, radius);
                shader.setFloatUniform("refractionHeight", (thumb.toggle ? 5f : 10f) * d * p);
                shader.setFloatUniform("refractionAmount", -(thumb.toggle ? 10f : 14f) * d * p);
                RenderEffect refraction = RenderEffect.createRuntimeShaderEffect(shader, "content");
                float blur = 8f * d * (1f - p);
                node.setRenderEffect(blur > .01f ? RenderEffect.createChainEffect(refraction,
                        RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP)) : refraction);
                edge.setFloatUniform("halfSize", w * .5f, h * .5f);
                edge.setFloatUniform("density", d);
                edge.setFloatUniform("press", p);
                edgePaint.setShader(edge);
                lastPressure = p;
            }
            int save = canvas.save();
            canvas.translate(bounds.left, bounds.top);
            canvas.drawRenderNode(node);
            canvas.drawRoundRect(0, 0, w, h, radius, radius, edgePaint);
            canvas.restoreToCount(save);
        }
    }
}
