package com.campusshowcase.host;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;

final class StoryGlassDialog {
    static Dialog create(Context context, GlassUi glass, View body) {
        var backdrop = glass.backdrop();
        var layered = new FrameLayout(context) {
            @Override protected void onMeasure(int width, int height) {
                super.onMeasure(width, height);
                backdrop.measure(MeasureSpec.makeMeasureSpec(getMeasuredWidth(), MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(getMeasuredHeight(), MeasureSpec.EXACTLY));
            }
        };
        var clip = new GradientDrawable();
        clip.setColor(Color.BLACK);
        clip.setCornerRadius(28 * context.getResources().getDisplayMetrics().density);
        layered.setBackground(clip);
        layered.setClipToOutline(true);
        layered.addView(backdrop, new FrameLayout.LayoutParams(-1, 0));
        var panel = glass.panel(28, 0xb9eef7f4);
        panel.addView(body, new FrameLayout.LayoutParams(-1, -2));
        layered.addView(panel, new FrameLayout.LayoutParams(-1, -2));
        return window(context, layered, true);
    }

    static Dialog create(Context context, GlassUi glass, View body, GlassScene liveMap) {
        int tint = glass.dark ? 0xe0253432 : 0xe6f4faf6;
        var panel = GlassScene.worldPanel(context, glass, liveMap, tint, 28);
        panel.addView(body, new FrameLayout.LayoutParams(-1, -2));
        return window(context, panel, true);
    }

    static Dialog overPage(View owner, GlassUi glass, View body, GlassScene backdrop) {
        var context = owner.getContext();
        var source = backdrop != null ? backdrop : pageScene(owner);
        int tint = glass.dark ? 0xb8252b31 : 0xbff4faf7;
        var panel = GlassScene.worldPanel(context, glass, source, tint, 24);
        panel.addView(body, new FrameLayout.LayoutParams(-1, -2));
        return window(context, panel, false);
    }

    static Dialog catalogSheet(View owner, GlassUi glass, View body) {
        return catalogSheet(owner, glass, body, null);
    }

    static Dialog catalogSheet(View owner, GlassUi glass, View body, GlassScene backdrop) {
        var context = owner.getContext();
        var panel = GlassScene.dialogPanel(context, glass, backdrop != null ? backdrop : pageScene(owner));
        panel.addView(body, new FrameLayout.LayoutParams(-1, -2));
        var inset = new FrameLayout(context);
        float density = owner.getResources().getDisplayMetrics().density;
        int side = Math.round(20 * density);
        inset.setPadding(side, 0, side, Math.round(16 * density));
        inset.addView(panel, new FrameLayout.LayoutParams(-1, -2));
        var dialog = window(context, inset, true);
        dialog.getWindow().setDimAmount(glass.dark ? .56f : .23f);
        dialog.setCanceledOnTouchOutside(false);
        return dialog;
    }

    static FrameLayout control(View owner, GlassUi glass, int tint) {
        var scene = pageScene(owner);
        return scene != null ? scene.lens(glass.surfaceColor(tint, .8f), GlassUi.PILL) : glass.control(tint);
    }

    private static GlassScene pageScene(View owner) {
        for (ViewParent parent = owner.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof GlassScene scene) return scene;
        }
        return null;
    }

    private static Dialog window(Context context, View content, boolean dimBehind) {
        var dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(content);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM);
        if (dimBehind) {
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(.40f);
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        dialog.setOnShowListener(ignored -> window.setLayout(-1, -2));
        return dialog;
    }
}
