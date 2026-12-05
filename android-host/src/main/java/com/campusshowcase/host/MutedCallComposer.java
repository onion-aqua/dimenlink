package com.campusshowcase.host;

import android.annotation.TargetApi;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import java.util.function.Consumer;

final class MutedCallComposer extends LinearLayout {
    private final EditText input;
    private final View voice;
    private final boolean dark, liquidSurface, liquidControls;
    private final int ink, matteTint, fallbackTint;
    private final RectF face = new RectF();
    private final Paint tone = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final SceneStrip sceneStrip;
    private UnityGlassBackdrop sceneSource;
    private int sendKey = KeyEvent.KEYCODE_UNKNOWN;

    MutedCallComposer(Context context, GlassUi glass, boolean dark,
                      Runnable pickFile, Runnable dictate, Consumer<String> send) {
        super(context);
        this.dark = dark;
        liquidSurface = glass.fullGlass();
        liquidControls = glass.experimentalGlass();
        ink = dark ? 0xfff4f6fb : 0xff182432;
        matteTint = glass.materialTint(dark ? 0xbf121212 : 0xbffafafa);
        fallbackTint = glass.materialTint(dark ? 0xd9121212 : 0xd9fafafa);
        sceneStrip = Build.VERSION.SDK_INT >= 31 ? new SceneStrip(glass) : null;

        setWillNotDraw(false);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, getWidth(), getHeight(), cornerRadius());
            }
        });
        setClipToOutline(true);
        setGravity(Gravity.CENTER_VERTICAL);
        setPaddingRelative(dp(4), dp(4), dp(4), dp(4));
        setFocusableInTouchMode(true);

        addView(button("document", R.string.call_input_file, pickFile, false), buttonSlot());
        voice = button("mic", R.string.call_input_voice, dictate, false);
        addView(voice, buttonSlot());

        input = new EditText(context);
        input.setBackgroundTintList(null);
        int fieldTint = dark ? 0x1cffffff : 0x10182432;
        var fieldSurface = new StateListDrawable();
        var focused = pill(fieldTint);
        focused.setStroke(1, dark ? 0xff9bceff : 0xff086fbd);
        fieldSurface.addState(new int[]{android.R.attr.state_focused}, focused);
        fieldSurface.addState(new int[0], pill(fieldTint));
        input.setBackground(fieldSurface);
        input.setPaddingRelative(dp(12), 0, dp(12), 0);
        glass.text(input, 16, ink);
        input.setTextColor(ink);
        input.setHintTextColor(dark ? 0xffd1dae6 : 0xff415162);
        input.setHint(R.string.chat_ui_input);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setMinimumHeight(AppTheme.touchSize(context));
        var field = new LayoutParams(0, -2, 1);
        field.setMarginStart(dp(8));
        addView(input, field);

        Runnable submit = () -> {
            String text = input.getText().toString().trim();
            if (text.isEmpty()) return;
            send.accept(text);
            input.setText("");
            hideKeyboard();
        };
        // Desktop IMEs can commit a carriage return as text after the user accepts a candidate.
        InputFilter enterAsText = (source, start, end, draft, from, to) -> {
            if (end == start || end - start > 2 || !input.hasFocus()) return null;
            CharSequence inserted = source.subSequence(start, end);
            if (!("\r".contentEquals(inserted) || "\n".contentEquals(inserted) || "\r\n".contentEquals(inserted)))
                return null;
            if (BaseInputConnection.getComposingSpanStart(input.getText()) < 0 && draft.length() > 0)
                input.post(() -> { if (input.isAttachedToWindow() && input.hasFocus()) submit.run(); });
            return "";
        };
        input.setFilters(new InputFilter[]{enterAsText, new InputFilter.LengthFilter(4000)});
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEND || event != null) return false;
            submit.run();
            return true;
        });
        input.setOnKeyListener((view, key, event) -> {
            if (key != KeyEvent.KEYCODE_ENTER && key != KeyEvent.KEYCODE_NUMPAD_ENTER) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    boolean composing = BaseInputConnection.getComposingSpanStart(input.getText()) >= 0;
                    sendKey = !composing && event.hasNoModifiers() ? key : KeyEvent.KEYCODE_UNKNOWN;
                }
                return sendKey == key;
            }
            if (event.getAction() != KeyEvent.ACTION_UP || sendKey != key) return false;
            sendKey = KeyEvent.KEYCODE_UNKNOWN;
            if (!event.isCanceled()) submit.run();
            return true;
        });
        addView(button("send", R.string.chat_ui_send, submit, true), buttonSlot());
    }

    void bindScene(View player) {
        if (sceneStrip != null) sceneSource = new UnityGlassBackdrop(player, this, PerformanceSettings.load(getContext()));
    }

    void setSceneSampling(boolean enabled) {
        if (sceneSource == null) return;
        if (enabled) sceneSource.start();
        else sceneSource.stop();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        face.set(0, 0, w, h);
        if (sceneStrip != null && w > 0 && h > 0)
            sceneStrip.resize(w, h, cornerRadius());
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        GlassScenery scene = sceneSource == null ? null : sceneSource.current();
        boolean sampled = scene != null && canvas.isHardwareAccelerated() && !face.isEmpty();
        if (sampled) sceneStrip.draw(canvas, scene);
        if (!sampled || !liquidSurface) {
            tone.setColor(sampled ? matteTint : fallbackTint);
            canvas.drawRoundRect(face, cornerRadius(), cornerRadius(), tone);
        }
    }

    private float cornerRadius() {
        return Math.min(getWidth(), getHeight()) / 2f;
    }

    boolean dispatchComposedText(KeyEvent event) {
        return input.hasFocus() && event.getAction() == KeyEvent.ACTION_MULTIPLE
                && event.getCharacters() != null && input.dispatchKeyEvent(event);
    }

    void hideKeyboard() {
        if (!input.hasFocus()) return;
        getContext().getSystemService(InputMethodManager.class)
                .hideSoftInputFromWindow(input.getWindowToken(), 0);
        input.clearFocus();
        requestFocus();
    }

    void dictation(boolean active, String text) {
        voice.setSelected(active);
        voice.setContentDescription(getContext().getString(active ? R.string.call_input_voice_stop : R.string.call_input_voice));
        if (text.isBlank()) return;
        var draft = input.getText();
        if (draft.length() > 0 && !Character.isWhitespace(draft.charAt(draft.length() - 1))) draft.append(' ');
        draft.append(text);
        input.setSelection(draft.length());
    }

    private View button(String glyph, int description, Runnable action, boolean primary) {
        var button = new GlassPress.Frame(getContext());
        var shape = new StateListDrawable();
        int accent = dark ? 0xff8bc6ff : 0xff006ac5;
        var selected = pill(dark ? 0x4077b8ff : 0x33006ac5);
        selected.setStroke(1, accent);
        shape.addState(new int[]{android.R.attr.state_selected}, selected);
        shape.addState(new int[0], pill(primary ? accent : dark ? 0x1affffff : 0x12182432));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(dark ? 0x3dffffff : 0x28182432), shape, null));
        if (liquidControls) GlassPress.attach(button);
        int iconColor = ink;
        if (primary) iconColor = dark ? 0xff11263c : Color.WHITE;
        var icon = new GlassGlyph(getContext(), glyph, iconColor);
        icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        button.addView(icon, new FrameLayout.LayoutParams(dp(21), dp(21), Gravity.CENTER));
        button.setContentDescription(getContext().getString(description));
        button.setFocusable(true);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private GradientDrawable pill(int color) {
        var shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(AppTheme.touchSize(getContext()) / 2f);
        return shape;
    }

    private LayoutParams buttonSlot() {
        int touch = AppTheme.touchSize(getContext());
        var params = new LayoutParams(touch, touch);
        if (getChildCount() > 0) params.setMarginStart(dp(8));
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @TargetApi(31)
    private final class SceneStrip {
        private final RenderNode strip = new RenderNode("Call composer backdrop");
        private final Paint sample = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final LiquidGlassRenderer lens;
        private final float blurDp;

        SceneStrip(GlassUi glass) {
            blurDp = liquidSurface ? glass.materialBlur(8, 16) : glass.materialBlur(12, 24);
            if (liquidSurface) {
                float density = getResources().getDisplayMetrics().density;
                int tint = dark ? 0x66121212 : 0x66fafafa;
                lens = new LiquidGlassRenderer(density, tint, false, true, dark);
                lens.setComposerContrast(dark, glass.materialOpacity(.40f));
            } else lens = null;
        }

        void resize(int width, int height, float radius) {
            float density = getResources().getDisplayMetrics().density;
            strip.setPosition(0, 0, width, height);
            if (lens != null) {
                lens.resize(width, height, radius);
                strip.setRenderEffect(lens.liveEffect(density, blurDp));
            } else {
                float blurPx = blurDp * density;
                strip.setRenderEffect(blurPx > 0 ? RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP) : null);
            }
        }

        void draw(Canvas canvas, GlassScenery scene) {
            Canvas recording = strip.beginRecording();
            recording.drawBitmap(scene.clear, null, face, sample);
            strip.endRecording();
            canvas.drawRenderNode(strip);
        }
    }
}
