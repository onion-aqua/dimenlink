package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class SettingsPage extends LinearLayout {
    private static final int INK = 0xff123c31, MUTED = 0xff48645a;
    private static final int SECTION_RADIUS = 22;
    private static final int SECTION_INSET = 5;
    private static final int ITEM_GAP = 5;

    private final GlassUi glass;
    private final int cardTint;
    private final ScrollView scroll;
    private final LinearLayout body;
    private final FrameLayout portrait;
    private final LinearLayout identity;
    private final FrameLayout hero;
    private final ImageView photo;
    private final TextView nickname, biography;

    SettingsPage(Context context, GlassUi glass, Runnable connection, Runnable agentSettings,
                 Runnable editProfile, Runnable pickAvatar, Runnable theme, Runnable logs, Runnable favorites,
                 Runnable characterCards, Runnable worldBooks, Runnable asrSettings,
                 Runnable resources, Runnable life, Runnable relationships, Runnable about, Runnable performance) {
        super(context);
        this.glass = glass;
        cardTint = glass.fullGlass() ? 0x65f9fffc : glass.experimentalGlass() ? GlassUi.CLEAR_GLASS : 0x72edf7f1;
        setOrientation(VERTICAL);

        scroll = ElasticViewport.vertical(context);
        scroll.setVerticalScrollBarEnabled(false);
        if (glass.experimentalGlass()) {
            scroll.setPadding(0, 0, 0, glass.dockInset());
            scroll.setClipToPadding(false);
        }
        body = column();
        scroll.addView(body);
        addView(ElasticViewport.wrap(scroll), new LayoutParams(-1, 0, 1));

        hero = new FrameLayout(context);
        hero.addView(new Ribbon(context, glass));
        identity = column();
        identity.setGravity(Gravity.CENTER);
        identity.setPadding(0, dp(14), 0, dp(12));
        photo = glass.fullGlass() ? new GlassPortrait(context, glass, 0xbde4eeeb) : new ImageView(context);
        portrait = makePortrait(pickAvatar);
        identity.addView(portrait, new LayoutParams(dp(122), dp(122)));
        nickname = label("", 26, INK, true);
        nickname.setSingleLine();
        nickname.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LayoutParams nameLayout = new LayoutParams(-2, -2);
        nameLayout.topMargin = dp(5);
        identity.addView(nickname, nameLayout);
        biography = label("", 15, MUTED, false);
        biography.setGravity(Gravity.CENTER);
        biography.setPadding(dp(18), 0, dp(18), 0);
        biography.setMaxLines(2);
        biography.setEllipsize(android.text.TextUtils.TruncateAt.END);
        identity.addView(biography, new LayoutParams(-2, -2));
        refreshProfile();
        hero.addView(identity, new FrameLayout.LayoutParams(-1, -2));
        body.addView(hero, new LayoutParams(-1, -2));

        LinearLayout groups = column();
        groups.setPadding(dp(20), dp(14), dp(20), dp(18));
        addSection(groups, R.string.shell_settings_section_services,
                row("settings", 0xff18af88, R.string.shell_settings_services, R.string.shell_settings_services_hint, connection),
                row("sparkles", 0xff567ec1, R.string.shell_settings_agent, R.string.shell_settings_agent_hint, agentSettings));

        addSection(groups, R.string.shell_settings_section_world,
                row("user", 0xff469f76, R.string.shell_profile, R.string.shell_settings_profile_hint, editProfile),
                row("photo", 0xff567ec1, R.string.shell_character_cards, R.string.shell_settings_cards_hint, characterCards),
                row("document", 0xff477b94, R.string.shell_world_books, R.string.shell_settings_books_hint, worldBooks),
                row("world", 0xff397e74, R.string.relationship_title, R.string.relationship_settings_hint, relationships),
                row("folder", 0xff477b94, R.string.resources_title, R.string.resources_settings_hint, resources),
                row("chat", 0xff5379a6, R.string.life_title, R.string.life_hint, life));

        addSection(groups, R.string.shell_settings_section_system,
                row("palette", 0xff956abc, R.string.shell_theme_title, R.string.shell_settings_style_hint, theme),
                row("chart", 0xff318e78, R.string.performance_title, R.string.performance_summary, performance),
                row("chart", 0xff458fe5, R.string.shell_settings_logs, R.string.shell_settings_logs_hint, logs),
                row("mic", 0xff477b94, R.string.asr_title, R.string.asr_settings_hint, asrSettings),
                row("bookmark", 0xff28a9db, R.string.shell_favorites, R.string.shell_settings_favorites_hint, favorites));

        addSection(groups, R.string.shell_settings_section_about,
                row("document", 0xff5379a6, R.string.shell_settings_about, R.string.shell_settings_about_hint, about));
        body.addView(groups, new LayoutParams(-1, -2));

        scroll.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (bottom - top != oldBottom - oldTop || right - left != oldRight - oldLeft) {
                int side = Math.min(dp(136), Math.max(dp(82), Math.min((right - left) * 29 / 100,
                        (bottom - top - scroll.getPaddingBottom()) / 5)));
                LayoutParams size = (LayoutParams) portrait.getLayoutParams();
                if (size.width != side) {
                    size.width = side;
                    size.height = side;
                    portrait.setLayoutParams(size);
                }
                collapse(scroll.getScrollY());
            }
        });
        hero.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (bottom - top != oldBottom - oldTop) collapse(scroll.getScrollY());
        });
        scroll.setOnScrollChangeListener((View view, int left, int top, int oldLeft, int oldTop) -> collapse(top));
    }

    private void collapse(int offset) {
        int height = hero.getHeight();
        if (height == 0) return;
        float progress = Math.min(1f, Math.max(0f, (float) offset / height));
        float remaining = 1f - progress;
        identity.setTranslationY(height * progress * .5f);
        identity.setScaleX(remaining);
        identity.setScaleY(remaining);
        identity.setAlpha(Math.min(1f, remaining * 1.6f));
        identity.setVisibility(remaining == 0f ? INVISIBLE : VISIBLE);
    }

    void refreshProfile() {
        UserProfile profile = UserProfile.load(getContext());
        nickname.setText(profile.nickname.isEmpty() ? getContext().getString(R.string.shell_nickname_placeholder) : profile.nickname);
        biography.setText(profile.bio.isEmpty() ? getContext().getString(R.string.shell_profile_placeholder) : profile.bio);
        UserProfile.showAvatar(photo, profile.avatar);
    }

    private FrameLayout makePortrait(Runnable pickAvatar) {
        FrameLayout group = new FrameLayout(getContext());
        photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (!glass.fullGlass()) photo.setBackground(oval(0xffe4eeeb));
        photo.setClipToOutline(true);
        GradientDrawable ring = oval(Color.TRANSPARENT);
        ring.setStroke(1, glass.edge(Color.WHITE));
        photo.setForeground(ring);
        photo.setContentDescription(getContext().getString(R.string.shell_profile_avatar));
        group.addView(photo, new FrameLayout.LayoutParams(-1, -1));
        FrameLayout camera = new GlassPress.Frame(getContext());
        if (glass.experimentalGlass()) {
            camera.setBackground(glass.controlDrawable(camera, 0xff22af77));
            camera.setDuplicateParentStateEnabled(true);
            GlassPress.attach(camera);
        } else {
            GradientDrawable mint = oval(0xff22af77);
            mint.setStroke(1, glass.edge(Color.WHITE));
            camera.setBackground(mint);
        }
        camera.addView(glass.glyph("camera", Color.WHITE), centered(21));
        FrameLayout change = new FrameLayout(getContext());
        change.addView(camera, new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER));
        change.setContentDescription(getContext().getString(R.string.shell_change_avatar));
        change.setOnClickListener(view -> pickAvatar.run());
        if (!glass.experimentalGlass()) HostMotion.press(change);
        change.setFocusable(true);
        group.addView(change, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.BOTTOM | Gravity.END));
        return group;
    }

    private void addSection(LinearLayout groups, int title, View... entries) {
        TextView heading = label(getContext().getString(title), 16, INK, true);
        heading.setPaddingRelative(dp(4), 0, dp(4), 0);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        LayoutParams titlePosition = new LayoutParams(-1, -2);
        if (groups.getChildCount() != 0) titlePosition.topMargin = dp(16);
        titlePosition.bottomMargin = dp(7);
        groups.addView(heading, titlePosition);

        boolean nested = entries.length > 1;
        FrameLayout card = nested ? glass.settingsPanel(SECTION_RADIUS, cardTint) : new FrameLayout(getContext());
        int inset = nested ? dp(SECTION_INSET) : 0;
        card.setPadding(inset, inset, inset, inset);
        LinearLayout rows = column();
        int itemRadius = SECTION_RADIUS - (nested ? SECTION_INSET : 0);
        for (View entry : entries) {
            FrameLayout item = glass.settingsPanel(itemRadius, cardTint);
            item.addView(entry, new FrameLayout.LayoutParams(-1, -2));
            LayoutParams itemPosition = new LayoutParams(-1, -2);
            if (rows.getChildCount() != 0) itemPosition.topMargin = dp(ITEM_GAP);
            rows.addView(item, itemPosition);
        }
        card.addView(rows, new FrameLayout.LayoutParams(-1, -2));
        groups.addView(card, new LayoutParams(-1, -2));
    }

    private View row(String symbol, int color, int title, int summary, Runnable action) {
        LinearLayout line = new LinearLayout(getContext());
        line.setMinimumHeight(dp(60));
        line.setPadding(dp(13), dp(5), dp(14), dp(5));
        line.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout icon = new FrameLayout(getContext());
        if (glass.fullGlass()) {
            icon.setBackground(glass.surfaceDrawable(icon, color, 11));
        } else if (glass.experimentalGlass()) {
            int highlight = Color.rgb((Color.red(color) + 255) / 2, (Color.green(color) + 255) / 2, (Color.blue(color) + 255) / 2);
            GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{highlight, color, color});
            fill.setCornerRadius(dp(11));
            icon.setBackground(fill);
        } else {
            icon.setBackground(glass.surfaceDrawable(icon, color, 11));
        }
        icon.addView(glass.glyph(symbol, Color.WHITE), centered(24));
        line.addView(icon, new LayoutParams(dp(40), dp(40)));
        LinearLayout labels = column();
        TextView heading = label(getContext().getString(title), 17, INK, true);
        TextView detail = label(getContext().getString(summary), 13, MUTED, false);
        labels.addView(heading);
        labels.addView(detail);
        LayoutParams copy = new LayoutParams(0, -2, 1);
        copy.setMarginStart(dp(17));
        line.addView(labels, copy);
        line.addView(glass.glyph("chevron", MUTED), new LayoutParams(dp(18), dp(18)));
        line.setOnClickListener(view -> action.run());
        line.setFocusable(true);
        line.setForeground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x2729aa77), null,
                new android.graphics.drawable.ColorDrawable(Color.WHITE)));
        return line;
    }

    private static GradientDrawable oval(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(color);
        return shape;
    }

    private FrameLayout.LayoutParams centered(int size) {
        return new FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(VERTICAL);
        return layout;
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView label = new TextView(getContext());
        label.setText(text);
        glass.text(label, size, color);
        if (bold) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return label;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private static final class Ribbon extends View {
        private final GlassUi glass;
        private final Drawable backing;
        private final Path wave = new Path();
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);

        Ribbon(Context context, GlassUi glass) {
            super(context);
            this.glass = glass;
            backing = glass.fullGlass() || !glass.experimentalGlass()
                    ? glass.surfaceDrawable(this, GlassUi.CLEAR_GLASS, 0) : null;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            edge.setStyle(Paint.Style.STROKE);
            edge.setStrokeWidth(1f);
            edge.setColor(glass.edge(0x8cffffff));
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            if (width == 0 || height == 0) return;
            if (backing != null) backing.setBounds(0, 0, width, height);
            wave.rewind();
            wave.moveTo(-2, height * .54f);
            wave.cubicTo(width * .17f, height * .58f, width * .26f, -height * .05f, width * .49f, height * .23f);
            wave.cubicTo(width * .79f, height * 1.05f, width * .78f, height * .37f, width + 2, height * .32f);
            wave.lineTo(width + 2, height + 2);
            wave.lineTo(-2, height + 2);
            wave.close();
            if (glass.experimentalGlass()) {
                fill.setShader(new LinearGradient(0, 0, width, height, new int[]{glass.surfaceColor(0x26a4e8bc,.85f),
                        glass.surfaceColor(0x18ffffff,.8f), glass.surfaceColor(0x145fc9aa,.85f)},
                        null, Shader.TileMode.CLAMP));
            } else {
                fill.setColor(glass.surfaceColor(0x205fc9aa, .85f));
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            if (backing != null) {
                int save = canvas.save();
                canvas.clipPath(wave);
                backing.draw(canvas);
                canvas.restoreToCount(save);
            }
            else canvas.drawPath(wave, fill);
            canvas.drawPath(wave, edge);
        }
    }
}

