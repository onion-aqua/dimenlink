package com.campusshowcase.host;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.OverScroller;
import android.widget.ScrollView;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

public final class CharacterDetailsPage extends FrameLayout {
    public interface Actions {
        void back();
        void more(View anchor);
        void message();
        void memoryTree();
        void call(boolean video);
    }

    private static final int FULL = 0, COVER = 1, PROFILE = 2, COMPACT = 3;
    private static final int INK = 0xff163b35, MUTED = 0xff45635b, GREEN = 0xff185e43;
    private static final int PEARL = 0xadf9fffc;
    private final GlassUi glass;
    private final Actions actions;
    private final Portrait art;
    private final DetailsScroll scroll;
    private final View spacer, more;
    private final DetailHeader header;
    private final LinearLayout body;
    private final LinearLayout title, coverTitle;
    private final int barHeight;
    private final CharacterStatePanel statePanel;
    private final LinearLayout biography;
    private final TextView biographyText;
    // Scroll offsets increase from the full photo to the pinned title, then into the records.
    private final int[] stops = new int[4];
    private ValueAnimator snap;
    private int snapStage = PROFILE;
    private Position initialPosition;

    static final class Position {
        final int stage, recordsOffset;

        Position(int stage, int recordsOffset) {
            this.stage = stage;
            this.recordsOffset = recordsOffset;
        }
    }

    public CharacterDetailsPage(Context context, GlassUi glass, String id, String name,
                                int portrait, int cover, boolean added, boolean hasModel, Actions actions,
                                CharacterStatePanel.Actions stateActions) {
        super(context);
        this.glass = glass;
        this.actions = actions;
        more = glass.navIcon("more", getContext().getString(R.string.shell_more_options), this::openOptions);
        String status = added ? getContext().getString(R.string.shell_character_contact) : getContext().getString(R.string.shell_character_not_added);
        header = new DetailHeader(context, glass, name, status, actions::back, more);
        header.measure(MeasureSpec.makeMeasureSpec(getResources().getDisplayMetrics().widthPixels, MeasureSpec.EXACTLY),
                MeasureSpec.UNSPECIFIED);
        barHeight = header.getMeasuredHeight();
        setFocusableInTouchMode(true);

        art = new Portrait(context, portrait, cover);
        art.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(art, new LayoutParams(MATCH_PARENT, MATCH_PARENT));

        scroll = new DetailsScroll(context);
        scroll.setPadding(0, barHeight, 0, 0);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout content = column();
        spacer = new View(context);
        spacer.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        content.addView(spacer, MATCH_PARENT, 0);
        body = column();
        body.setPadding(dp(16), dp(4), dp(16), dp(20));
        content.addView(body, MATCH_PARENT, WRAP_CONTENT);
        scroll.addView(content);
        addView(scroll, new LayoutParams(MATCH_PARENT, MATCH_PARENT));

        LinearLayout shortcuts = new LinearLayout(context);
        addShortcut(shortcuts, added ? "chat" : "addFriend", added ? getContext().getString(R.string.shell_message) : getContext().getString(R.string.shell_add_friend), actions::message);
        addShortcut(shortcuts, "call", getContext().getString(R.string.shell_voice_call), added ? () -> actions.call(false) : null);
        if (hasModel)
            addShortcut(shortcuts, "video", getContext().getString(R.string.shell_video_call), added ? () -> actions.call(true) : null);
        addShortcut(shortcuts, "memoryTree", getContext().getString(R.string.shell_memory_tree), actions::memoryTree);
        body.addView(shortcuts, MATCH_PARENT, WRAP_CONTENT);

        FrameLayout card = glass.panel(22, PEARL);
        LinearLayout fields = column();
        fields.setPadding(dp(20), dp(16), dp(20), dp(16));
        fields.addView(label(context.getString(R.string.shell_character_details), 18, INK, true),
                MATCH_PARENT, WRAP_CONTENT);
        addField(fields, getContext().getString(R.string.shell_name), name);
        View divider = new View(context);
        divider.setBackgroundColor(0x28617b72);
        fields.addView(divider, MATCH_PARENT, dp(1));
        addField(fields, getContext().getString(R.string.shell_character_id), id);
        biography = column();
        biography.setPadding(0, dp(12), 0, dp(8));
        biography.addView(label(getContext().getString(R.string.shell_character_bio), 13, MUTED, false));
        biographyText = label("", 15, INK, false);
        biography.addView(biographyText, MATCH_PARENT, WRAP_CONTENT);
        biography.setVisibility(GONE);
        fields.addView(biography, MATCH_PARENT, WRAP_CONTENT);
        card.addView(fields, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        LinearLayout.LayoutParams cardSpace = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        cardSpace.topMargin = dp(16);
        body.addView(card, cardSpace);
        statePanel = new CharacterStatePanel(context, glass, stateActions);
        LinearLayout.LayoutParams stateSpace = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        stateSpace.topMargin = dp(12);
        body.addView(statePanel, stateSpace);

        title = expandedIdentity(name, status, false);
        coverTitle = expandedIdentity(name, status, true);
        LayoutParams bar = new LayoutParams(MATCH_PARENT, barHeight);
        bar.setMargins(dp(10), 0, dp(10), 0);
        addView(header, bar);
    }

    void bindBiography(String description) {
        if (description.contentEquals(biographyText.getText())) return;
        biographyText.setText(description);
        biography.setVisibility(description.isEmpty() ? GONE : VISIBLE);
    }

    void bindState(org.json.JSONObject state) { statePanel.bind(state); }

    void addLifeSection(String activity, String relationship, String locations) {
        if (activity.isEmpty() && relationship.isEmpty() && locations.isEmpty()) return;
        var panel = glass.panel(22, PEARL);
        var fields = column();
        fields.setPadding(dp(16), dp(12), dp(16), dp(12));
        if (!activity.isEmpty()) addField(fields, getContext().getString(R.string.profile_activity), activity);
        if (!locations.isEmpty()) addField(fields, getContext().getString(R.string.profile_encounter_locations), locations);
        if (!relationship.isEmpty())
            addField(fields, getContext().getString(R.string.profile_relationships), relationship);
        panel.addView(fields, new LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        var space = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        space.topMargin = dp(12);
        body.addView(panel, space);
    }

    public boolean backWithinPage() {
        if (stops[COVER] == 0 || (scroll.getScrollY() >= stops[COVER]
                && !(snap != null && snap.isRunning() && snapStage == FULL))) return false;
        settle(COVER);
        return true;
    }

    private void openOptions() {
        actions.more(more);
    }

    Position position() {
        int y = scroll.getScrollY();
        if (stops[COMPACT] == 0) return initialPosition != null ? initialPosition : new Position(PROFILE, 0);
        int stage = nearest(y);
        if (snap != null && snap.isRunning()) stage = snapStage;
        return new Position(stage, Math.max(0, y - stops[COMPACT]));
    }

    void restorePosition(Position position) {
        initialPosition = position;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(String value, float sp, int color, boolean bold) {
        TextView view = new TextView(getContext());
        glass.text(view, sp, color);
        view.setText(value);
        if (bold) view.setTypeface(view.getTypeface(), Typeface.BOLD);
        return view;
    }

    private LinearLayout expandedIdentity(String name, String status, boolean onPhoto) {
        LinearLayout identity = column();
        identity.setGravity(onPhoto ? Gravity.START : Gravity.CENTER_HORIZONTAL);
        TextView primary = label(name, 27, onPhoto ? Color.WHITE : INK, true);
        TextView secondary = label(status, 14, onPhoto ? Color.WHITE : MUTED, false);
        for (TextView line : new TextView[]{primary, secondary}) {
            line.setSingleLine();
            line.setEllipsize(TextUtils.TruncateAt.END);
            if (onPhoto) line.setShadowLayer(dp(3), 0, dp(1), 0xcc000000);
            identity.addView(line, WRAP_CONTENT, WRAP_CONTENT);
        }
        identity.setPivotX(0);
        identity.setPivotY(0);
        LayoutParams p = new LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP | Gravity.LEFT);
        p.setMargins(dp(58), 0, dp(58), 0);
        addView(identity, p);
        return identity;
    }

    private void addShortcut(LinearLayout row, String icon, String caption, Runnable action) {
        FrameLayout tile = glass.control(0xb6dae5e6);
        LinearLayout stack = column();
        stack.setPadding(0, dp(10), 0, dp(8));
        stack.setGravity(Gravity.CENTER);
        stack.addView(glass.glyph(icon, GREEN), dp(23), dp(23));
        TextView text = label(caption, 14, GREEN, true);
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, dp(3), 0, 0);
        stack.addView(text);
        stack.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        tile.addView(stack, new LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER));
        tile.setContentDescription(caption);
        tile.setFocusable(action != null);
        if (action != null) tile.setOnClickListener(v -> action.run());
        else { tile.setEnabled(false); tile.setAlpha(.5f); }
        if (action != null && glass.experimentalGlass()) GlassPress.attach(tile);
        else tile.setForeground(new RippleDrawable(ColorStateList.valueOf(0x281b704d), null,
                new ColorDrawable(Color.WHITE)));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
        if (row.getChildCount() > 0) p.setMarginStart(dp(8));
        row.addView(tile, p);
    }

    private void addField(LinearLayout fields, String key, String value) {
        LinearLayout field = column();
        field.setPadding(0, dp(12), 0, dp(8));
        field.addView(label(key, 13, MUTED, false));
        field.addView(label(value, 17, INK, false));
        fields.addView(field, MATCH_PARENT, WRAP_CONTENT);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int viewport = Math.max(0, MeasureSpec.getSize(heightSpec) - barHeight);
        if (spacer.getLayoutParams().height != viewport) {
            spacer.getLayoutParams().height = viewport;
            spacer.requestLayout();
            body.setMinimumHeight(viewport);
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        Position restore = initialPosition;
        if (changed && restore == null) restore = position();
        super.onLayout(changed, l, t, r, b);
        if (changed) {
            initialPosition = null;
            cancelSnap();
            int viewport = Math.max(0, getHeight() - barHeight);
            int profile = Math.min(dp(134) + title.getHeight(), Math.round(viewport * .43f));
            int cover = Math.max(profile, Math.min(viewport * 3 / 4,
                    Math.max(Math.round(viewport * .60f), getWidth() - barHeight)));
            stops[COVER] = viewport - cover;
            stops[PROFILE] = viewport - profile;
            stops[COMPACT] = viewport;
            scroll.scrollTo(0, stops[restore.stage] + restore.recordsOffset);
        }
        drawHeader();
    }

    private void drawHeader() {
        int y = scroll.getScrollY();
        float collapse = fraction(y - stops[PROFILE], stops[COMPACT] - stops[PROFILE]);
        float cover = fraction(stops[PROFILE] - y, stops[PROFILE] - stops[COVER]);
        float full = fraction(stops[COVER] - y, stops[COVER]);
        int profileHeight = getHeight() - stops[PROFILE];
        int coverHeight = getHeight() - stops[COVER];
        float titleHeight = title.getHeight();
        float size = Math.max(0, Math.min(dp(110), profileHeight - barHeight - titleHeight - dp(18)));
        float photoTop = (barHeight + profileHeight - titleHeight - dp(12) - size) / 2f;
        float diameter = size * (1 - collapse);
        float left = (getWidth() - diameter) / 2f * (1 - cover);
        float top = mix(photoTop, barHeight / 2f, collapse) * (1 - cover);
        float height = mix(diameter, mix(coverHeight, getHeight(), full), cover);
        art.place(left, top, getWidth() - left, top + height, diameter / 2f * (1 - cover),
                cover, full, 1 - collapse);

        float scale = mix(1, .70f, collapse);
        float x = mix((getWidth() - title.getWidth() * scale) / 2f, dp(20), cover);
        float nameTop = mix(profileHeight - titleHeight - dp(4),
                (barHeight - titleHeight * scale) / 2f, collapse);
        nameTop = mix(nameTop, getHeight() - y - titleHeight - dp(16), cover);
        title.setX(x);
        title.setY(nameTop);
        title.setScaleX(scale);
        title.setScaleY(scale);
        float docked = fraction(Math.round(collapse * 100) - 58, 42);
        title.setAlpha((1 - cover) * (1 - docked));
        coverTitle.setX(x);
        coverTitle.setY(nameTop);
        coverTitle.setAlpha(cover * (1 - full));
        title.setVisibility(cover == 1 || docked == 1 ? INVISIBLE : VISIBLE);
        coverTitle.setVisibility(cover == 0 || full == 1 ? INVISIBLE : VISIBLE);
        header.identity.setVisibility(docked == 0 ? INVISIBLE : VISIBLE);
        header.identity.setAlpha(docked);
        more.setAlpha(1 - full);
        more.setVisibility(full == 1 ? INVISIBLE : VISIBLE);
        body.setImportantForAccessibility(full == 1 ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    private int nearest(int y) {
        for (int i = FULL; i < COMPACT; i++) {
            if (y < (stops[i] + stops[i + 1]) / 2) return i;
        }
        return COMPACT;
    }

    private void cancelSnap() {
        if (snap != null) snap.cancel();
        snap = null;
    }

    private void settle(int stage) {
        cancelSnap();
        int y = scroll.getScrollY();
        if (y == stops[stage]) return;
        snapStage = stage;
        snap = ValueAnimator.ofInt(y, stops[stage]);
        snap.setInterpolator(new DecelerateInterpolator());
        snap.setDuration(220);
        snap.addUpdateListener(a -> scroll.scrollTo(0, (Integer) a.getAnimatedValue()));
        snap.start();
    }

    private final class DetailsScroll extends ScrollView {
        private final OverScroller listMotion;
        private int origin, downOffset, lower, upper, velocity;
        private boolean touching;

        DetailsScroll(Context context) {
            super(context);
            listMotion = new OverScroller(context);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downOffset = getScrollY();
                origin = snap != null && snap.isRunning() ? snapStage : nearest(downOffset);
                cancelSnap();
                touching = true;
                listMotion.forceFinished(true);
                velocity = 0;
                lower = stops[Math.max(FULL, origin - 1)];
                upper = origin >= PROFILE ? Integer.MAX_VALUE : stops[origin + 1];
            }
            boolean handled = super.dispatchTouchEvent(event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                touching = false;
                finishDrag(action == MotionEvent.ACTION_CANCEL ? 0 : velocity);
            }
            return handled;
        }

        @Override protected void onOverScrolled(int x, int y, boolean clampedX, boolean clampedY) {
            int bounded = touching ? Math.max(lower, Math.min(upper, y)) : y;
            super.onOverScrolled(x, bounded, clampedX, clampedY || bounded != y);
        }

        @Override public void computeScroll() {
            super.computeScroll();
            if (listMotion.computeScrollOffset()) {
                scrollTo(0, listMotion.getCurrY());
                postInvalidateOnAnimation();
            }
        }

        @Override public void fling(int speed) {
            if (touching) velocity = speed;
            else super.fling(speed);
        }

        private void finishDrag(int speed) {
            int y = getScrollY();
            if (y == downOffset && y < stops[COMPACT]) {
                settle(origin);
                return;
            }
            if (y >= stops[COMPACT]) {
                if (speed != 0 && (y > stops[COMPACT] || speed > 0)) {
                    int bottom = getChildAt(0).getHeight() - getHeight() + getPaddingTop();
                    listMotion.fling(0, y, 0, speed, 0, 0, stops[COMPACT], bottom);
                    postInvalidateOnAnimation();
                }
                return;
            }
            int distance = y - stops[origin];
            if (distance == 0) return;
            int direction = Integer.signum(distance);
            int next = origin + direction;
            int threshold = Math.min(dp(48), Math.abs(stops[next] - stops[origin]) / 2);
            boolean commit = Math.abs(speed) > dp(420) ? Integer.signum(speed) == direction
                    : Math.abs(distance) >= threshold;
            settle(commit ? next : origin);
        }

        @Override protected void onScrollChanged(int l, int t, int oldL, int oldT) {
            super.onScrollChanged(l, t, oldL, oldT);
            if (t != oldT && Math.min(t, oldT) < stops[COMPACT]) drawHeader();
        }
    }

    private final class Portrait extends View {
        private final Drawable avatar, coverImage;
        private final Drawable backing;
        private final Path imageClip = new Path();
        private final GradientDrawable shade = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {Color.TRANSPARENT, 0xb0000000});
        private final Rect frame = new Rect();
        private float radius, blend, fullscreen;

        Portrait(Context context, int portrait, int cover) {
            super(context);
            backing = glass.fullGlass() ? glass.surfaceDrawable(this, 0xbdd5e7df, 0) : null;
            avatar = portrait == 0 ? null : context.getDrawable(portrait);
            coverImage = cover == 0 || cover == portrait ? avatar : context.getDrawable(cover).mutate();
            setClipToOutline(true);
            setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(frame, radius);
                }
            });
        }

        void place(float left, float top, float right, float bottom, float corner,
                   float cover, float full, float opacity) {
            frame.set(Math.round(left), Math.round(top), Math.round(right), Math.round(bottom));
            radius = corner;
            blend = cover;
            fullscreen = full;
            if (backing != null) {
                backing.setBounds(frame);
                float rim = Math.min(radius, dp(2) * (1 - blend));
                imageClip.rewind();
                imageClip.addRoundRect(frame.left + rim, frame.top + rim, frame.right - rim,
                        frame.bottom - rim, radius - rim, radius - rim, Path.Direction.CW);
            }
            setAlpha(opacity);
            invalidateOutline();
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (frame.isEmpty()) return;
            int save = canvas.save();
            if (backing == null) canvas.drawColor(0xffd5e7df);
            else {
                backing.draw(canvas);
                canvas.clipPath(imageClip);
            }
            if (blend < 1 || coverImage == avatar) drawCrop(canvas, avatar, 255);
            if (blend > 0 && coverImage != avatar) drawCrop(canvas, coverImage, Math.round(255 * blend));
            if (blend > 0 && fullscreen < 1) {
                shade.setBounds(frame.left, frame.centerY(), frame.right, frame.bottom);
                shade.setAlpha(Math.round(255 * blend * (1 - fullscreen)));
                shade.draw(canvas);
            }
            canvas.restoreToCount(save);
        }

        private void drawCrop(Canvas canvas, Drawable image, int alpha) {
            if (image == null) return;
            float scale = Math.max((float) frame.width() / image.getIntrinsicWidth(),
                    (float) frame.height() / image.getIntrinsicHeight());
            int w = Math.round(image.getIntrinsicWidth() * scale);
            int h = Math.round(image.getIntrinsicHeight() * scale);
            int left = frame.left + (frame.width() - w) / 2;
            // The tall character illustrations place the face near the top of the frame.
            float focalY = image == avatar ? .5f : .12f;
            int top = frame.top + Math.round((frame.height() - h) * focalY);
            image.setBounds(left, top, left + w, top + h);
            image.setAlpha(alpha);
            image.draw(canvas);
        }
    }

    @Override protected void onDetachedFromWindow() {
        cancelSnap();
        super.onDetachedFromWindow();
    }

    private static float mix(float a, float b, float t) { return a + (b - a) * t; }
    private static float fraction(int value, int span) {
        return Math.max(0f, Math.min(1f, (float) value / Math.max(1, span)));
    }
    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }
}
