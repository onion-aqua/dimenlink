package com.campusshowcase.host;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Rect;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;

/** Add backdrop() behind the content, and create its panels and buttons with the same GlassUi. */
public final class GlassUi {
    // Rounded rectangles clamp this radius to half their measured short side.
    static final int PILL = 10_000;
    static final int CLEAR_GLASS = 0x26f9fffc;
    static final int SKY_THEME_BACKGROUND = 0xffe4f2fd;
    private final Context context;
    private final AppTheme theme;
    private final PerformanceSettings performance;
    final boolean dark;
    private final int background;
    private boolean opticsEnabled;
    private GlassScene dockScene;
    private final ArrayList<UnityGlassBackdrop> unityBackdrops = new ArrayList<>(2);
    private final boolean lowMemory;
    private boolean clearPage;
    private float exposure;
    private ColorFilter wallpaperFilter;
    private final GlassScenery base;
    private final CompletableFuture<GlassScenery> scenery;
    private final ArrayList<Backdrop> backdrops = new ArrayList<>();

    public GlassUi(Context context) {
        this(context, AppTheme.load(context));
    }

    public GlassUi(Context context, AppTheme theme) {
        this.context = context;
        this.theme = theme;
        performance = PerformanceSettings.load(context);
        background = AppTheme.resolvedBackground(context, theme.background);
        dark = AppTheme.darkBackground(background);
        setBackgroundExposure(dark);
        opticsEnabled = theme.experimentalGlass && Build.VERSION.SDK_INT >= 33;
        lowMemory = opticsEnabled && (performance.glassDetail() == 0
                || context.getSystemService(ActivityManager.class).isLowRamDevice());
        base = GlassScenery.base(background, performance.glassDetail());
        scenery = GlassScenery.load(theme, base, background, performance.glassDetail());
    }

    public void text(TextView view, float baseSp, int fallbackColor) {
        view.setTextSize(baseSp * theme.scale);
        view.setTextColor(ink(fallbackColor));
        if (!theme.wallpaper.isEmpty() || theme.foreground != 0 || theme.background != 0) {
            if (textGlowEnabled()) readableInk(view);
            else clearTextGlow(view);
        } else {
            clearTextGlow(view);
        }
    }

    int ink(int fallback) {
        if ((fallback | 0xff000000) == Color.WHITE) return fallback;
        if (!dark && theme.foreground == 0) return fallback;
        int ink = theme.foreground != 0 ? theme.foreground : AppTheme.NIGHT_TEXT;
        float emphasis = dark && Color.luminance(fallback) > .085f ? .75f : 1f;
        return withAlpha(ink, emphasis * Color.alpha(fallback) / 255f);
    }

    int systemBar() { return background == 0 ? 0xffe4f1ed : background; }

    boolean textGlowEnabled() {
        return textGlowEnabled(theme.background);
    }

    static boolean textGlowEnabled(int background) {
        return background != SKY_THEME_BACKGROUND;
    }

    static void readableInk(TextView text) {
        int ink = text.getCurrentTextColor() | 0xff000000;
        float density = text.getResources().getDisplayMetrics().density;
        int contrast = Color.luminance(ink) > .21f ? 0xe8000000 : 0xe8ffffff;
        text.setShadowLayer(density * 1.4f, 0, 0, contrast);
    }

    static void clearTextGlow(TextView text) {
        text.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT);
    }

    int edge(int color) { return dark ? withAlpha(color, .32f) : color; }

    /** Apply the theme to a page's background wash while retaining its opacity. */
    public void color(View view, int fallbackColor) {
        view.setBackgroundColor(surfaceColor(fallbackColor, 1f));
    }

    int surfaceColor(int fallback, float strength) {
        if (dark) {
            int tone = android.graphics.Color.luminance(fallback) > .45f ? AppTheme.NIGHT_PANEL : 0xff363b46;
            return (tone & 0x00ffffff) | (fallback & 0xff000000);
        }
        if (theme.background == 0) return fallback;
        float weight = strength * Color.alpha(theme.background) / 255f;
        return Color.argb(Color.alpha(fallback),
                Math.round(Color.red(fallback) * (1 - weight) + Color.red(theme.background) * weight),
                Math.round(Color.green(fallback) * (1 - weight) + Color.green(theme.background) * weight),
                Math.round(Color.blue(fallback) * (1 - weight) + Color.blue(theme.background) * weight));
    }

    public View backdrop() {
        return new Backdrop();
    }

    void setClearPage(boolean value) {
        clearPage = value;
    }

    static int backgroundShade(boolean dark) {
        return Color.argb(255 - (dark ? 224 : 202), 0, 0, 0);
    }

    void setBackgroundExposure(boolean dark) {
        setBackgroundExposure(255 - Color.alpha(backgroundShade(dark)));
    }

    void setBackgroundExposure(int channel) {
        if (exposure == channel / 255f) return;
        exposure = channel / 255f;
        wallpaperFilter = new android.graphics.LightingColorFilter(Color.rgb(channel, channel, channel), 0);
        for (Backdrop backdrop : backdrops) backdrop.invalidate();
    }

    public FrameLayout panel(float radiusDp, int tintArgb) {
        if (fullGlass()) {
            FrameLayout panel = new FrameLayout(context);
            panel.setBackground(surfaceDrawable(panel, tintArgb, radiusDp));
            panel.setClipToOutline(true);
            return panel;
        }
        return new Panel(radiusDp, tintArgb, false);
    }

    FrameLayout inboxRow(float radiusDp) {
        if (!fullGlass()) return panel(radiusDp, CLEAR_GLASS);
        var row = new FrameLayout(context);
        int tint = surfaceColor(CLEAR_GLASS, .8f);
        row.setBackground(new MaterialDrawable(row, tint, radiusDp, true, false, -1, true));
        row.setClipToOutline(true);
        return row;
    }

    FrameLayout settingsPanel(float radiusDp, int tintArgb) {
        var panel = new FrameLayout(context);
        int tone = surfaceColor(tintArgb, .8f);
        float opacity = 1f - theme.settingsGlassTransparency;
        int tint = withAlpha(tone | 0xff000000, opacity);
        panel.setBackground(new MaterialDrawable(panel, tint, radiusDp, true, true, theme.settingsGlassBlur));
        panel.setClipToOutline(true);
        return panel;
    }

    FrameLayout control(int tintArgb) {
        return new Panel(PILL, tintArgb, true);
    }

    float materialOpacity(float baseOpacity) {
        if (baseOpacity == 0f) return 0f;
        float transparency = theme.settingsGlassTransparency;
        float baseline = AppTheme.SETTINGS_GLASS_DEFAULT_TRANSPARENCY;
        if (transparency < baseline) return 1f - (1f - baseOpacity) * transparency / baseline;
        return baseOpacity * (1f - transparency) / (1f - baseline);
    }

    float materialBlur(float baseBlur, float maxBlur) {
        float blur = theme.settingsGlassBlur;
        float baseline = AppTheme.SETTINGS_GLASS_DEFAULT_BLUR;
        if (blur <= baseline) return baseBlur * blur / baseline;
        return baseBlur + (maxBlur - baseBlur) * (blur - baseline) / (1f - baseline);
    }

    int materialTint(int tint) {
        return (tint & 0x00ffffff) | (Math.round(255 * materialOpacity(Color.alpha(tint) / 255f)) << 24);
    }

    Drawable controlDrawable(View owner, int tint) {
        return new MaterialDrawable(owner, tint, PILL, false, false, -1);
    }

    boolean fullGlass() { return opticsEnabled && theme.allGlassSurfaces; }

    Drawable surfaceDrawable(View owner, int tint, float radiusDp) {
        int color = Color.alpha(tint) == 255 ? tint : surfaceColor(tint, .8f);
        return new MaterialDrawable(owner, color, radiusDp, true, false, -1);
    }

    Drawable inputDrawable(View owner, int tint, float radiusDp) {
        return new MaterialDrawable(owner, surfaceColor(tint, .8f), radiusDp, true, true, -1);
    }

    UnityGlassBackdrop unityControls(View player, ViewGroup controls) {
        UnityGlassBackdrop backdrop = new UnityGlassBackdrop(player, controls, performance);
        unityBackdrops.add(backdrop);
        return backdrop;
    }

    GlassScene scene() {
        return Build.VERSION.SDK_INT >= 31 ? new GlassScene(context, this) : null;
    }

    private UnityGlassBackdrop unitySourceFor(View owner) {
        for (View v = owner; v != null; v = v.getParent() instanceof View parent ? parent : null) {
            for (int i = 0; i < unityBackdrops.size(); i++) {
                UnityGlassBackdrop strip = unityBackdrops.get(i);
                if (strip.controls == v) return strip;
            }
        }
        return null;
    }

    private final class MaterialDrawable extends Drawable implements View.OnAttachStateChangeListener,
            ViewTreeObserver.OnPreDrawListener {
        private final View owner;
        private final int tint;
        private final float radiusPx;
        private final Paint fallback = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint frost = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF face = new RectF();
        private final RectF border = new RectF();
        private final Matrix placement = new Matrix();
        private final BackdropTransform transform = new BackdropTransform();
        private WallpaperMaterial material;
        private final boolean surface, respectsSurfaceScope;
        private final boolean inboxRow;
        private final float settingsBlur;
        private GlassScenery lastScene;
        private float lastExposure;
        private int lastLeft, lastTop, sourceWidth, sourceHeight, alpha = 255;
        private float corner;

        MaterialDrawable(View owner, int tint, float radiusDp, boolean surface, boolean respectsSurfaceScope,
                         float settingsBlur) {
            this(owner, tint, radiusDp, surface, respectsSurfaceScope, settingsBlur, false);
        }

        MaterialDrawable(View owner, int tint, float radiusDp, boolean surface, boolean respectsSurfaceScope,
                         float settingsBlur, boolean inboxRow) {
            this.owner = owner;
            this.tint = tint;
            this.surface = surface;
            this.respectsSurfaceScope = respectsSurfaceScope;
            this.settingsBlur = settingsBlur;
            this.inboxRow = inboxRow;
            this.radiusPx = radiusDp * context.getResources().getDisplayMetrics().density;
            fallback.setColor(settingsBlur >= 0 ? tint : materialTint(tint));
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(1f);
            rim.setColor(matteRim());
            refreshWhenReady(owner);
            owner.addOnAttachStateChangeListener(this);
            if (owner.isAttachedToWindow()) onViewAttachedToWindow(owner);
        }

        @Override public void onViewAttachedToWindow(View v) {
            v.getViewTreeObserver().addOnPreDrawListener(this);
        }

        @Override public void onViewDetachedFromWindow(View v) {
            v.getViewTreeObserver().removeOnPreDrawListener(this);
        }

        @Override public boolean onPreDraw() {
            if (!owner.isShown()) return true;
            UnityGlassBackdrop strip = unitySourceFor(owner);
            if (strip != null) {
                if (strip.current() != lastScene) owner.invalidate();
            } else if (material != null || frost.getShader() != null) {
                View source = sourceFor(owner);
                if (source != null && updatePlacement(source, scenery.getNow(base))) owner.invalidate();
            }
            return true;
        }

        private boolean updatePlacement(View source, GlassScenery scene) {
            Rect b = getBounds();
            int w = source.getWidth(), h = source.getHeight();
            if (w == 0 || h == 0) return false;
            boolean moved = transform.update(source, owner);
            if ((opticsEnabled || frost.getShader() != null) && !moved
                    && lastScene == scene && lastExposure == exposure && lastLeft == b.left && lastTop == b.top
                    && sourceWidth == w && sourceHeight == h) return false;
            boolean changedScene = lastScene != scene || frost.getShader() == null;
            lastScene = scene;
            lastExposure = exposure;
            lastLeft = b.left;
            lastTop = b.top;
            sourceWidth = w;
            sourceHeight = h;
            scene.centerCrop(placement, w, h);
            placement.postConcat(transform.sourceToLocal);
            placement.postTranslate(-b.left, -b.top);
            if (opticsEnabled && material != null) {
                material.backdrop(scene, placement, exposure);
            } else {
                if (changedScene) frost.setShader(new BitmapShader(scene.frosted, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
                placement.preScale((float) scene.clear.getWidth() / scene.frosted.getWidth(),
                        (float) scene.clear.getHeight() / scene.frosted.getHeight());
                frost.getShader().setLocalMatrix(placement);
                frost.setColorFilter(wallpaperFilter);
            }
            return true;
        }

        @Override protected void onBoundsChange(Rect b) {
            face.set(0, 0, b.width(), b.height());
            border.set(face);
            border.inset(.5f, .5f);
            corner = Math.min(radiusPx, Math.min(face.width(), face.height()) / 2f);
            if (material != null) material.resize(face.width(), face.height(), corner);
        }

        @Override public void getOutline(Outline outline) {
            outline.setRoundRect(getBounds(), corner);
        }

        @Override public void draw(Canvas canvas) {
            if (face.isEmpty()) return;
            Rect b = getBounds();
            int save = canvas.save();
            canvas.translate(b.left, b.top);
            boolean liquid = surface ? fullGlass() : opticsEnabled;
            UnityGlassBackdrop strip = unitySourceFor(owner);
            GlassScenery live = strip != null ? strip.current() : null;
            View source = live != null ? strip.controls : sourceFor(owner);
            if (source == null && strip == null && (!liquid || respectsSurfaceScope)) source = dialogBackdropBounds();
            GlassScenery scene = live != null ? live : scenery.getNow(base);
            if (!liquid) {
                float strength = settingsBlur >= 0 ? 1f : theme.frostStrength();
                float opacity = settingsBlur >= 0 ? Color.alpha(tint) / 255f
                        : materialOpacity(Color.alpha(tint) / 255f) * strength;
                if (source != null && source.getWidth() > 0 && source.getHeight() > 0 && opacity < 1f) {
                    updatePlacement(source, scene);
                    float blur = settingsBlur >= 0 ? settingsBlur : materialBlur(165 / 255f * strength, 1f);
                    frost.setAlpha(Math.round(alpha * blur));
                    canvas.drawRoundRect(face, corner, corner, frost);
                }
                fallback.setAlpha(Math.round(alpha * opacity));
                canvas.drawRoundRect(face, corner, corner, fallback);
                rim.setAlpha(Color.alpha(matteRim()) * alpha / 255);
                float radius = Math.max(0, corner - .5f);
                canvas.drawRoundRect(border, radius, radius, rim);
                canvas.restoreToCount(save);
                return;
            }
            if (source == null || source.getWidth() == 0 || source.getHeight() == 0 || !canvas.isHardwareAccelerated()) {
                canvas.drawRoundRect(face, corner, corner, fallback);
            } else {
                if (material == null) {
                    float density = context.getResources().getDisplayMetrics().density;
                    float baseBlur = inboxRow ? .76f : clearPage ? .10f : .42f;
                    float blurMix = settingsBlur >= 0 ? settingsBlur : materialBlur(baseBlur, 1f);
                    material = surface ? new SurfaceGlassRenderer(density, tint, dark, blurMix, inboxRow)
                            : new LiquidGlassRenderer(density, tint, lowMemory, false, dark,
                                    owner instanceof android.widget.CompoundButton || owner instanceof android.widget.SeekBar);
                    if (material instanceof SurfaceGlassRenderer renderer) {
                        renderer.setTintWeight(settingsBlur >= 0 ? Color.alpha(tint) / 255f
                                : materialOpacity(SurfaceGlassRenderer.tintWeight(tint, dark)));
                    } else if (material instanceof LiquidGlassRenderer renderer) {
                        configureControlMaterial(renderer, tint, .48f);
                        if (live != null) renderer.setComposerContrast(dark,
                                materialOpacity(LiquidGlassRenderer.tintWeight(tint, dark)));
                    }
                    material.resize(face.width(), face.height(), corner);
                    lastScene = null;
                }
                updatePlacement(source, scene);
                if (alpha != 255) canvas.saveLayerAlpha(face, alpha);
                material.draw(canvas, face, corner);
            }
            canvas.restoreToCount(save);
        }

        @Override public void setAlpha(int value) {
            alpha = value;
            fallback.setAlpha(Color.alpha(settingsBlur >= 0 ? tint : materialTint(tint)) * value / 255);
            invalidateSelf();
        }
        @Override public void setColorFilter(ColorFilter filter) { fallback.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    boolean experimentalGlass() { return opticsEnabled; }

    private void configureControlMaterial(LiquidGlassRenderer renderer, int tint, float blur) {
        renderer.setTintWeight(materialOpacity(LiquidGlassRenderer.tintWeight(tint, dark)));
        renderer.setWallpaperBlur(materialBlur(blur, 1f));
    }

    int dockInset() { return dp(73); }

    FrameLayout dock(GlassScene scene) {
        if (scene != null) {
            try {
                FrameLayout dock = scene.clearDock(surfaceColor(CLEAR_GLASS, .8f), PILL);
                dockScene = scene;
                return dock;
            } catch (IllegalArgumentException unsupported) {
                opticsEnabled = false;
                Log.w("LiquidGlass", "Dock refraction is unavailable on this device", unsupported);
            }
        }
        return new Panel(PILL, CLEAR_GLASS, false);
    }

    FrameLayout selectedDockTab() {
        if (dockScene != null && opticsEnabled) {
            return dockScene.lens(Color.TRANSPARENT, PILL);
        }
        return opticsEnabled ? control(Color.TRANSPARENT)
                : new Panel(PILL, dark ? 0xa85d6475 : 0xa8f1faf4, false);
    }

    public View glyph(String key, int color) {
        return new GlassGlyph(context, key, ink(color));
    }

    public View icon(String key, String accessibleLabel, Runnable action) {
        return icon(key, accessibleLabel, action, false);
    }

    View navIcon(String key, String accessibleLabel, Runnable action) {
        return icon(null, key, accessibleLabel, action, true);
    }

    View navIcon(GlassScene backdrop, String key, String accessibleLabel, Runnable action) {
        return icon(backdrop, key, accessibleLabel, action, true);
    }

    private View icon(String key, String accessibleLabel, Runnable action, boolean navigation) {
        return icon(null, key, accessibleLabel, action, navigation);
    }

    private View icon(GlassScene backdrop, String key, String accessibleLabel, Runnable action, boolean navigation) {
        FrameLayout target = new FrameLayout(context) {
            @Override public CharSequence getAccessibilityClassName() {
                return Button.class.getName();
            }
        };
        int size = dp(48);
        target.setLayoutParams(new ViewGroup.LayoutParams(size, size));
        target.setMinimumWidth(size);
        target.setMinimumHeight(size);
        target.setContentDescription(accessibleLabel);
        target.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        target.setFocusable(true);
        if (action != null) target.setOnClickListener(view -> action.run());

        boolean send = "send".equals(key);
        boolean accent = "addFriend".equals(key);
        int tint = send ? 0xff259542 : accent ? 0xa2d7f4ce : 0x75f4fbfb;
        FrameLayout face;
        if (backdrop != null && opticsEnabled) {
            try {
                face = backdrop.lens(navigation ? 0xb6dae5e6 : tint, PILL);
            } catch (IllegalArgumentException unsupported) {
                face = control(navigation ? 0xb6dae5e6 : tint);
            }
        } else {
            face = control(navigation ? 0xb6dae5e6 : tint);
        }
        FrameLayout.LayoutParams inset = new FrameLayout.LayoutParams(-1, -1);
        int gap = dp(navigation ? 2 : 4);
        inset.setMargins(gap, gap, gap, gap);
        target.addView(face, inset);
        int ink = send ? Color.WHITE : accent ? 0xff246236 : 0xff293c40;
        int mark = dp("logo".equals(key) ? 32 : 22);
        face.addView(glyph(key, ink), new FrameLayout.LayoutParams(mark, mark, Gravity.CENTER));
        face.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        face.setDuplicateParentStateEnabled(true);
        if (opticsEnabled && action != null) GlassPress.attach(face);
        else face.setForeground(new RippleDrawable(ColorStateList.valueOf(0x38277959), null,
                new android.graphics.drawable.ColorDrawable(Color.WHITE)));
        return target;
    }

    private int dp(float value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    private final class Backdrop extends View {
        final Matrix imageMatrix = new Matrix();
        final Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);

        Backdrop() {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            backdrops.add(this);
            refreshWhenReady(this);
        }

        @Override protected void onDetachedFromWindow() {
            backdrops.remove(this);
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            GlassScenery scene = scenery.getNow(base);
            scene.centerCrop(imageMatrix, getWidth(), getHeight());
            filter.setColorFilter(wallpaperFilter);
            canvas.drawBitmap(scene.clear, imageMatrix, filter);
        }
    }

    private void refreshWhenReady(View view) {
        if (!scenery.isDone()) scenery.thenRun(view::postInvalidate);
    }

    private View sourceFor(View panel) {
        if (backdrops.size() == 1) {
            Backdrop source = backdrops.get(0);
            return source.getRootView() == panel.getRootView() ? source : null;
        }
        for (ViewParent parent = panel.getParent(); parent != null; parent = parent.getParent()) {
            for (Backdrop source : backdrops) {
                if (source.getParent() == parent) return source;
            }
        }
        return null;
    }

    // A standalone dialog has no sibling backdrop. Use its host content's screen coordinates.
    private View dialogBackdropBounds() {
        if (theme.wallpaper.isEmpty() && theme.background == 0) return null;
        Context owner = context;
        while (owner instanceof ContextWrapper && !(owner instanceof Activity)) {
            owner = ((ContextWrapper) owner).getBaseContext();
        }
        return owner instanceof Activity ? ((Activity) owner).findViewById(android.R.id.content) : null;
    }

    private int matteRim() {
        return dark ? 0x28ffffff : 0x66ffffff;
    }

    private final class Panel extends GlassPress.Frame implements ViewTreeObserver.OnPreDrawListener {
        private final int tint;
        private final boolean control;
        private final int frostAlpha;
        private final float radiusPx;
        private final Paint frost = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint wash = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint refraction = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint prism = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path lowerLip = new Path();
        private final RectF bounds = new RectF();
        private final RectF rimBounds = new RectF();
        private GlassScenery sampled;
        private float sampledExposure;
        private final Matrix sampleMatrix = new Matrix();
        private final BackdropTransform transform = new BackdropTransform();
        private View source, dialogBounds;
        private int sourceWidth, sourceHeight;
        private float corner;
        private LiquidGlassRenderer optics;

        Panel(float radiusDp, int tintArgb, boolean control) {
            super(context);
            this.control = control;
            tint = Color.alpha(tintArgb) == 255 ? tintArgb : surfaceColor(tintArgb, .80f);
            float density = context.getResources().getDisplayMetrics().density;
            radiusPx = Math.max(0, radiusDp) * density;
            frostAlpha = !control && (clearPage || tintArgb == CLEAR_GLASS) ? 136 : 255;
            refraction.setAlpha(105);
            rim.setStyle(Paint.Style.STROKE);
            rim.setStrokeWidth(1f);
            rim.setColor(matteRim());
            wash.setColor(materialTint(tint));
            if (dark && opticsEnabled) {
                glint.setAlpha(46);
                prism.setAlpha(54);
                rim.setAlpha(76);
            }
            setWillNotDraw(false);
            setClipToOutline(true);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), corner);
                }
            });
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            super.onSizeChanged(w, h, oldW, oldH);
            lowerLip.rewind();
            if (w == 0 || h == 0) return;
            corner = Math.min(radiusPx, Math.min(w, h) / 2f);
            if (optics != null) optics.resize(w, h, corner);
            bounds.set(0, 0, w, h);
            rimBounds.set(bounds);
            float inset = rim.getStrokeWidth() / 2;
            rimBounds.inset(inset, inset);
            invalidateOutline();
            if (!opticsEnabled || !control) return;
            int tone = materialTint(tint);
            wash.setShader(new LinearGradient(0, 0, w, h,
                    new int[] {tone, withAlpha(tone, .50f), withAlpha(tone, .78f)},
                    new float[] {0, .56f, 1}, Shader.TileMode.CLAMP));
            rim.setShader(new LinearGradient(0, 0, w, h,
                    new int[] {0xffffffff, 0xd9ffffff, 0x55d7eff6, 0x8de4f9ff, 0xf5ffffff},
                    new float[] {0, .23f, .53f, .77f, 1}, Shader.TileMode.CLAMP));
            // Grazing light forms a short, off-centre crest just inside the upper edge.
            float reach = Math.min(w * .51f, dp(125));
            float depth = Math.min(h * .34f, dp(15));
            RadialGradient crest = new RadialGradient(0, 0, 1,
                    new int[] {0xe6ffffff, 0x72ffffff, 0x00ffffff},
                    new float[] {0, .44f, 1}, Shader.TileMode.CLAMP);
            Matrix ellipse = new Matrix();
            ellipse.setScale(reach, depth);
            ellipse.postTranslate(Math.min(w * .21f, corner + reach * .19f), -depth * .17f);
            crest.setLocalMatrix(ellipse);
            glint.setShader(crest);

            // A tapered lens follows the turn of the lower rim, widening only at the bend.
            float r = corner;
            float tail = Math.min(w - r, Math.min(w * .34f, dp(85)));
            float lip = Math.min(r * .35f, dp(5));
            lowerLip.moveTo(w - r - tail, h);
            lowerLip.lineTo(w - r, h);
            lowerLip.arcTo(w - 2*r, h - 2*r, w, h, 90, -90, false);
            lowerLip.quadTo(w - lip, h - lip * 1.6f, w - r, h - lip);
            lowerLip.cubicTo(w - r - tail * .31f, h - lip * .8f,
                    w - r - tail * .73f, h, w - r - tail, h);
            lowerLip.close();
            prism.setShader(new LinearGradient(w - r - tail, h, w, h - r * .4f,
                    new int[] {0x00b8efe0, 0x54b9e7ff, 0xdfffffff, 0x9ed5ffde, 0x14ecfffb},
                    new float[] {0, .38f, .73f, .88f, 1}, Shader.TileMode.CLAMP));
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (backdrops.isEmpty()) dialogBounds = dialogBackdropBounds();
            refreshWhenReady(this);
            getViewTreeObserver().addOnPreDrawListener(this);
        }

        @Override protected void onDetachedFromWindow() {
            getViewTreeObserver().removeOnPreDrawListener(this);
            source = null;
            dialogBounds = null;
            super.onDetachedFromWindow();
        }

        @Override public boolean onPreDraw() {
            if (!isShown()) return true;
            View next = sourceFor(this);
            UnityGlassBackdrop strip = next == null ? unitySourceFor(this) : null;
            GlassScenery scene = strip == null ? scenery.getNow(base) : strip.current();
            if (strip != null) next = strip.controls;
            else if (next == null) next = dialogBounds;
            if (next == null || scene == null) {
                if (source != null) invalidate();
                source = null;
                return true;
            }
            boolean moved = transform.update(next, this);
            if (sampled != scene || source != next || moved || sampledExposure != exposure
                    || next.getWidth() != sourceWidth || next.getHeight() != sourceHeight) {
                source = next;
                sampledExposure = exposure;
                frost.setColorFilter(wallpaperFilter);
                if (control) refraction.setColorFilter(wallpaperFilter);
                sourceWidth = next.getWidth();
                sourceHeight = next.getHeight();
                if (sampled != scene) {
                    sampled = scene;
                    frost.setShader(new BitmapShader(scene.frosted, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
                    if (control && opticsEnabled)
                        refraction.setShader(new BitmapShader(scene.frosted, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
                }
                scene.centerCrop(sampleMatrix, sourceWidth, sourceHeight);
                sampleMatrix.postConcat(transform.sourceToLocal);
                if (control && opticsEnabled && next != dialogBounds
                        && isHardwareAccelerated() && sourceWidth > 0 && sourceHeight > 0) {
                    if (optics == null) {
                        try {
                            optics = new LiquidGlassRenderer(getResources().getDisplayMetrics().density, tint, lowMemory, false, dark);
                            configureControlMaterial(optics, tint, .48f);
                            if (strip != null) optics.setComposerContrast(dark,
                                    materialOpacity(LiquidGlassRenderer.tintWeight(tint, dark)));
                            optics.resize(getWidth(), getHeight(), corner);
                        } catch (IllegalArgumentException unsupported) {
                            opticsEnabled = false;
                            Log.w("LiquidGlass", "Optical material is unavailable on this device", unsupported);
                        }
                    }
                    if (optics != null) optics.backdrop(scene, sampleMatrix, exposure);
                }
                sampleMatrix.preScale((float) scene.clear.getWidth() / scene.frosted.getWidth(),
                        (float) scene.clear.getHeight() / scene.frosted.getHeight());
                frost.getShader().setLocalMatrix(sampleMatrix);
                if (control && opticsEnabled) {
                    sampleMatrix.postTranslate(-dp(5), dp(4));
                    refraction.getShader().setLocalMatrix(sampleMatrix);
                }
                invalidate();
            }
            return true;
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (usesOptics(canvas)) {
                optics.draw(canvas, bounds, corner);
                return;
            }
            boolean matte = !control || !opticsEnabled;
            float strength = matte ? theme.frostStrength() : 1f;
            frost.setAlpha(Math.round(255 * materialBlur(frostAlpha / 255f * strength, 1f)));
            if (matte) {
                wash.setShader(null);
                wash.setAlpha(Math.round(Color.alpha(materialTint(tint)) * strength));
            }
            if (source != null) canvas.drawRoundRect(bounds, corner, corner, frost);
            canvas.drawRoundRect(bounds, corner, corner, wash);
            if (!control || !opticsEnabled) return;
            canvas.drawRoundRect(bounds, corner, corner, glint);
            if (corner > 0) {
                if (source != null) canvas.drawPath(lowerLip, refraction);
                canvas.drawPath(lowerLip, prism);
            }
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            if (usesOptics(canvas)) return;
            if (!control || !opticsEnabled) {
                rim.setShader(null);
                rim.setColor(matteRim());
            }
            float radius = Math.max(0, corner - rim.getStrokeWidth() / 2);
            canvas.drawRoundRect(rimBounds, radius, radius, rim);
        }

        private boolean usesOptics(Canvas canvas) {
            return opticsEnabled && optics != null && source != null && source != dialogBounds
                    && canvas.isHardwareAccelerated();
        }
    }

    private static int withAlpha(int argb, float multiplier) {
        return (argb & 0x00ffffff) | (Math.round(Color.alpha(argb) * multiplier) << 24);
    }
}
