package com.campusshowcase.host;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

final class WorldPage extends FrameLayout {
    private static final int CARD_RADIUS = 26;
    private static final String DRESSING_ROOM = "dressing_room";
    private static final String KOTONE_STORY = "adv_dear_fktn_001";
    private static final String DUAL_STORY = "adv_dear_ssmk_001_dual_excerpt";

    private final List<WorldScenes.Group> scenes;
    private final Map<String, WorldScenes.Scene> selectedVariants = new HashMap<>();
    private final Consumer<String> saveSelection;
    private final WorldSceneBrowser browser;
    private final Deck deck;
    private final CampusMapPage map;
    private final FrameLayout dockHandle;
    private final TextView counter;
    private final Runnable revealDock;
    private final BooleanSupplier openWardrobe;
    private final int touchSlop;
    private CardExpansion expansion;
    private ValueAnimator expanding;
    private float downX, downY;
    private boolean verticalDrag;
    private boolean dockSwipeCandidate;

    WorldPage(Context context, GlassUi glass, String selected, Consumer<String> saveSelection,
              Runnable hideDock, Runnable revealDock, BooleanSupplier openWardrobe,
              CampusMapPage.OpenScene openExploration, Consumer<String> openStory,
              Runnable openGeneratedStories, Runnable openNarrative, LivingWorld world,
              String worldName, Runnable openWorlds) {
        super(context);
        this.revealDock = revealDock;
        this.openWardrobe = openWardrobe;
        this.saveSelection = saveSelection;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        scenes = WorldScenes.read(context);
        browser = new WorldSceneBrowser(context, glass, scenes, this::preferredVariant, this::selectFromBrowser);

        var layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(0, dp(8), 0, glass.dockInset());
        addView(layout, new LayoutParams(-1, -1));

        var header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPaddingRelative(dp(14), dp(6), dp(14), dp(6));
        header.setMinimumHeight(dp(52));
        layout.addView(header, new LinearLayout.LayoutParams(-1, -2));
        var title = new TextView(context);
        glass.text(title, 24, 0xff183b37);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setText(worldName.isEmpty() ? context.getString(R.string.host_ui_world) : worldName);
        title.setMaxLines(2);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        if (openWorlds != null) {
            title.setMinHeight(dp(48));
            title.setGravity(Gravity.CENTER_VERTICAL);
            title.setContentDescription(title.getText() + "，管理世界");
            title.setOnClickListener(view -> openWorlds.run());
        }
        counter = new TextView(context);
        glass.text(counter, 14, 0xff47655e);
        header.addView(counter, new LinearLayout.LayoutParams(-2, -2));

        var modeLabel = new TextView(context);
        modeLabel.setText(R.string.campus_map_title);
        var mode = headerControl(glass, modeLabel);
        addHeaderControl(header, mode);
        var storyLabel = new TextView(context);
        storyLabel.setText(R.string.story_open);
        var story = headerControl(glass, storyLabel);
        story.setOnClickListener(view -> showStoryChoices(glass, openStory, openGeneratedStories, openNarrative));
        addHeaderControl(header, story);

        int initial = restoreSelection(selected);
        deck = new Deck(context, glass, initial, index -> {
            updateCount(index);
            saveSelection.accept(preferredVariant(scenes.get(index)).id());
        });
        deck.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        deck.setClickable(true);
        layout.addView(deck, new LinearLayout.LayoutParams(-1, 0, 1));
        updateCount(initial);

        map = new CampusMapPage(context, glass, scenes, world, openExploration, (group, scene) -> {
            selectFromBrowser(scene);
            browser.preview(group, scene, false, liveMap());
        }, new CampusSceneTime(context, world.worldSaveId()));
        map.onOverviewFocusChanged(focused -> {
            if (focused) hideDock.run();
            else revealDock.run();
        });
        addView(map, new LayoutParams(-1, -1));
        dockHandle = new FrameLayout(context);
        dockHandle.setVisibility(GONE);
        dockHandle.setFocusable(true);
        dockHandle.setContentDescription(context.getString(R.string.campus_map_show_navigation));
        dockHandle.setOnClickListener(view -> revealDock.run());
        var mark = new View(context);
        var fill = new GradientDrawable();
        fill.setColor(0xcfffffff);
        fill.setStroke(dp(1), 0x73243833);
        fill.setCornerRadius(dp(3));
        mark.setBackground(fill);
        var markSlot = new LayoutParams(dp(35), dp(5), Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
        markSlot.bottomMargin = dp(4);
        dockHandle.addView(mark, markSlot);
        addView(dockHandle, new LayoutParams(dp(56), AppTheme.touchSize(context), Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM));
        layout.setVisibility(GONE);
        Runnable toggleCards = () -> {
            boolean showCards = layout.getVisibility() != VISIBLE;
            map.dismissDistrict();
            layout.setVisibility(showCards ? VISIBLE : GONE);
            map.setVisibility(showCards ? GONE : VISIBLE);
            revealDock.run();
        };
        mode.setOnClickListener(view -> toggleCards.run());
        if (openWorlds != null) map.addAction("world", R.string.campus_map_manage_world, openWorlds);
        map.addAction("photo", R.string.campus_map_cards, toggleCards);
        map.addAction("document", R.string.story_open,
                () -> showStoryChoices(glass, openStory, openGeneratedStories, openNarrative));
    }

    GlassScene liveMap() {
        return map.getVisibility() == VISIBLE ? map.liveMap() : null;
    }

    void setDockHidden(boolean hidden) {
        dockHandle.setVisibility(hidden && map.getVisibility() == VISIBLE ? VISIBLE : GONE);
    }

    private FrameLayout headerControl(GlassUi glass, TextView label) {
        var control = glass.control(0xb6dae5e6);
        glass.text(label, 14, 0xff183b37);
        label.setGravity(Gravity.CENTER);
        label.setPaddingRelative(dp(10), 0, dp(10), 0);
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        control.addView(label, new LayoutParams(-2, -1));
        control.setMinimumWidth(dp(48));
        control.setContentDescription(label.getText());
        control.setFocusable(true);
        return control;
    }

    private void showStoryChoices(GlassUi glass, Consumer<String> openStory, Runnable openGeneratedStories,
                                  Runnable openNarrative) {
        var body = new LinearLayout(getContext());
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPaddingRelative(dp(16), dp(16), dp(16), dp(16));
        var title = new TextView(getContext());
        glass.text(title, 20, 0xff183b37);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setText(R.string.story_select);
        if (glass.textGlowEnabled()) GlassUi.readableInk(title);
        else GlassUi.clearTextGlow(title);
        body.addView(title, -1, -2);
        var dialog = StoryGlassDialog.overPage(this, glass, body, liveMap());
        addStoryChoice(body, glass, R.string.story_kotone, dialog, () -> openStory.accept(KOTONE_STORY));
        addStoryChoice(body, glass, R.string.story_dual, dialog, () -> openStory.accept(DUAL_STORY));
        addStoryChoice(body, glass, R.string.generated_story_title, dialog, openGeneratedStories);
        if (openNarrative != null) addStoryChoice(body, glass, R.string.narrative_archive, dialog, openNarrative);
        dialog.show();
        HostMotion.page(body);
    }

    private void addStoryChoice(LinearLayout body, GlassUi glass, int title, Dialog dialog, Runnable openStory) {
        var backdrop = liveMap();
        int tint = glass.dark ? 0x981f302c : 0x99fbfff8;
        var button = backdrop != null ? GlassScene.worldControl(getContext(), glass, backdrop, tint, GlassUi.PILL)
                : StoryGlassDialog.control(this, glass, tint);
        var label = new TextView(getContext());
        glass.text(label, 16, 0xff183b37);
        label.setText(title);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setPaddingRelative(dp(14), dp(10), dp(14), dp(10));
        label.setMinimumHeight(dp(48));
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        button.addView(label, new LayoutParams(-1, -2));
        button.setContentDescription(getContext().getString(title));
        button.setFocusable(true);
        button.setOnClickListener(view -> {
            dialog.dismiss();
            openStory.run();
        });
        var slot = new LinearLayout.LayoutParams(-1, -2);
        slot.topMargin = dp(8);
        body.addView(button, slot);
    }

    private void addHeaderControl(LinearLayout header, View control) {
        var slot = new LinearLayout.LayoutParams(-2, dp(48));
        slot.setMarginStart(dp(8));
        header.addView(control, slot);
    }

    private int restoreSelection(String id) {
        for (int index = 0; index < scenes.size(); index++) {
            WorldScenes.Group group = scenes.get(index);
            for (var variant : group.variants()) {
                if (!variant.id().equals(id)) continue;
                selectedVariants.put(group.id(), variant);
                return index;
            }
        }
        return 0;
    }

    private WorldScenes.Scene preferredVariant(WorldScenes.Group group) {
        return selectedVariants.getOrDefault(group.id(), group.defaultScene());
    }

    private void selectFromBrowser(WorldScenes.Scene scene) {
        for (int index = 0; index < scenes.size(); index++) {
            WorldScenes.Group group = scenes.get(index);
            if (!group.variants().contains(scene)) continue;
            selectedVariants.put(group.id(), scene);
            if (deck.selected == index) saveSelection.accept(scene.id());
            deck.select(index, false);
            return;
        }
    }

    private void expandWardrobe(Card card) {
        if (expansion != null) return;
        FrameLayout host = getRootView().findViewById(android.R.id.content);
        if (!ValueAnimator.areAnimatorsEnabled() || host.getWidth() == 0 || card.getWidth() == 0) {
            openWardrobe.getAsBoolean();
            return;
        }

        int[] source = new int[2], root = new int[2];
        card.artwork.getLocationInWindow(source);
        host.getLocationInWindow(root);
        float left = source[0] - root[0], top = source[1] - root[1];
        RectF start = new RectF(left, top, left + card.artwork.getWidth() * card.getScaleX(),
                top + card.artwork.getHeight() * card.getScaleY());
        Drawable image = card.preview.getDrawable();
        var artwork = image == null ? null : image.getConstantState();
        if (artwork == null) {
            openWardrobe.getAsBoolean();
            return;
        }
        CardExpansion cover = new CardExpansion(start, card.getScaleX(), artwork.newDrawable(getResources()).mutate());
        expansion = cover;
        host.addView(cover, new LayoutParams(-1, -1));
        expanding = ValueAnimator.ofFloat(0f, 1f);
        expanding.setDuration(400);
        expanding.setInterpolator(new DecelerateInterpolator(1.8f));
        expanding.addUpdateListener(animation -> {
            cover.progress = (float) animation.getAnimatedValue();
            cover.invalidate();
        });
        expanding.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                expanding = null;
                if (expansion == cover) {
                    // Give the fully expanded frame a draw before switching windows.
                    HostMotion.beforeDraw(cover, () -> cover.postOnAnimation(() -> {
                        if (expansion == cover && (!hasWindowFocus() || !openWardrobe.getAsBoolean()))
                            clearExpansion();
                    }));
                }
            }
        });
        expanding.start();
    }

    boolean clearExpansion() {
        if (expansion == null) return false;
        View cover = expansion;
        expansion = null;
        if (expanding != null) expanding.cancel();
        if (cover.getParent() instanceof ViewGroup parent) parent.removeView(cover);
        return true;
    }

    boolean backWithinPage() {
        return map.dismissDistrict() || clearExpansion();
    }

    @Override protected void onDetachedFromWindow() {
        clearExpansion();
        browser.dismiss();
        super.onDetachedFromWindow();
    }

    private final class CardExpansion extends View {
        private final Drawable cover;
        private final RectF start, frame = new RectF();
        private final Path clip = new Path();
        private final float startRadius;
        private float progress;

        CardExpansion(RectF start, float scale, Drawable cover) {
            super(WorldPage.this.getContext());
            this.start = start;
            this.cover = cover;
            startRadius = (dp(CARD_RADIUS) - 1) * scale;
            setClickable(true);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            float remaining = 1f - progress;
            canvas.drawColor(Color.argb(Math.round(130 * progress), 0, 0, 0));
            frame.set(start.left * remaining, start.top * remaining,
                    start.right * remaining + getWidth() * progress,
                    start.bottom * remaining + getHeight() * progress);
            float radius = startRadius * remaining;
            clip.rewind();
            clip.addRoundRect(frame, radius, radius, Path.Direction.CW);
            int saved = canvas.save();
            canvas.clipPath(clip);
            float scale = Math.max(frame.width() / cover.getIntrinsicWidth(), frame.height() / cover.getIntrinsicHeight());
            int halfWidth = Math.round(cover.getIntrinsicWidth() * scale * .5f);
            int halfHeight = Math.round(cover.getIntrinsicHeight() * scale * .5f);
            int x = Math.round(frame.centerX()), y = Math.round(frame.centerY());
            cover.setBounds(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight);
            cover.setAlpha(Math.min(255, Math.round(255 * progress * 12f)));
            cover.draw(canvas);
            canvas.restoreToCount(saved);
        }
    }

    private void updateCount(int index) {
        counter.setText(getContext().getString(R.string.world_ui_position, index + 1, scenes.size()));
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            downX = event.getX();
            downY = event.getY();
            verticalDrag = false;
            dockSwipeCandidate = dockHandle.isShown() && downY >= getHeight() - dp(64);
        } else if (event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
            dockSwipeCandidate = false;
        } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE && dockSwipeCandidate) {
            float vertical = downY - event.getY();
            float horizontal = Math.abs(event.getX() - downX);
            if (vertical < -touchSlop || horizontal > Math.max(touchSlop, vertical))
                dockSwipeCandidate = false;
            if (dockSwipeCandidate && vertical > Math.max(touchSlop, horizontal)) {
                verticalDrag = true;
                revealOnSwipe(event);
                return true;
            }
        }
        return super.onInterceptTouchEvent(event);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!verticalDrag) return super.onTouchEvent(event);
        if (event.getActionMasked() != MotionEvent.ACTION_CANCEL) revealOnSwipe(event);
        return true;
    }

    private void revealOnSwipe(MotionEvent event) {
        if (downY - event.getY() > dp(28)) revealDock.run();
    }

    private int dp(float size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }

    private final class Deck extends FrameLayout {
        private static final float VISIBLE_DISTANCE = 1.78f;
        private final Card[] cards = new Card[Math.min(4, scenes.size())];
        private final IntConsumer onSelection;
        private int selected, cardWidth;
        private float position, startX, startY, startPosition;
        private boolean dragging;
        private ValueAnimator settle;
        private VelocityTracker velocity;

        Deck(Context context, GlassUi glass, int selected, IntConsumer onSelection) {
            super(context);
            this.selected = selected;
            this.position = selected;
            this.onSelection = onSelection;
            for (int index = 0; index < cards.length; index++) {
                var card = new Card(context, glass);
                card.setOnClickListener(view -> {
                    var group = scenes.get(card.index);
                    if (card.index != this.selected) select(card.index, true);
                    else if (DRESSING_ROOM.equals(group.id())) expandWardrobe(card);
                    else browser.preview(group, preferredVariant(group));
                });
                card.setOnFocusChangeListener((view, focused) -> {
                    if (focused && !view.isInTouchMode() && card.index >= 0) select(card.index, true);
                });
                cards[index] = card;
                addView(card, new LayoutParams(0, 0, Gravity.CENTER));
            }
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
            cardWidth = Math.min(dp(424), Math.min(Math.round(width * .68f), Math.round(height * .9f)));
            int cardHeight = Math.min(Math.round(height * .92f), Math.round(cardWidth * 1.72f));
            for (Card card : cards) {
                var size = card.getLayoutParams();
                size.width = cardWidth;
                size.height = cardHeight;
            }
            super.onMeasure(widthSpec, heightSpec);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            placeCards(position);
        }

        private float stride() { return cardWidth * .82f; }

        private void placeCards(float progress) {
            position = progress;
            int first = Math.max(0, (int) Math.floor(progress - VISIBLE_DISTANCE) + 1);
            int last = Math.min(scenes.size() - 1, (int) Math.ceil(progress + VISIBLE_DISTANCE) - 1);
            for (Card card : cards) {
                if (card.index < first || card.index > last) card.setVisibility(INVISIBLE);
            }
            for (int index = first; index <= last; index++) {
                Card card = cards[index % cards.length];
                card.bind(index);
                float offset = index - position, distance = Math.abs(offset);
                float emphasis = 1 - Math.min(1, distance);
                float scale = .92f + .08f * emphasis;
                card.setTranslationX(offset * stride());
                card.setTranslationY(dp(12) * (1 - emphasis));
                card.setScaleX(scale);
                card.setScaleY(scale);
                card.setAlpha(.76f + .24f * emphasis);
                card.setTranslationZ(emphasis);
                float captionAlpha = Math.max(0, (emphasis - .55f) / .45f);
                card.caption.setAlpha(captionAlpha);
                card.badge.setAlpha(captionAlpha);
                card.setSelected(index == selected);
                card.setVisibility(VISIBLE);
            }
        }

        private void select(int index, boolean animate) {
            int target = Math.max(0, Math.min(scenes.size() - 1, index));
            if (selected != target) {
                selected = target;
                onSelection.accept(target);
            }
            if (settle != null) settle.cancel();
            if (!animate || !ValueAnimator.areAnimatorsEnabled() || Math.abs(position - target) < .001f) {
                placeCards(target);
                return;
            }
            settle = ValueAnimator.ofFloat(position, target);
            settle.setDuration(280);
            settle.setInterpolator(new DecelerateInterpolator(1.8f));
            settle.addUpdateListener(animation -> placeCards((float) animation.getAnimatedValue()));
            settle.start();
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (deck.getVisibility() != VISIBLE) return super.onInterceptTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                startX = event.getX();
                startY = event.getY();
            }
            return event.getActionMasked() == MotionEvent.ACTION_MOVE && beginDrag(event);
        }

        private boolean beginDrag(MotionEvent event) {
            float horizontal = Math.abs(event.getX() - startX);
            if (horizontal <= touchSlop || horizontal <= Math.abs(event.getY() - startY) || cardWidth == 0)
                return false;
            if (settle != null) settle.cancel();
            dragging = true;
            startPosition = position;
            velocity = VelocityTracker.obtain();
            moveCards(event);
            setPressed(false);
            return true;
        }

        private void moveCards(MotionEvent event) {
            velocity.addMovement(event);
            float next = startPosition + (startX - event.getX()) / stride();
            float bounded = Math.max(0, Math.min(scenes.size() - 1, next));
            placeCards(bounded + (next - bounded) * .20f);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (!dragging) {
                if (action == MotionEvent.ACTION_MOVE && beginDrag(event)) return true;
                return super.onTouchEvent(event);
            }
            if (action == MotionEvent.ACTION_MOVE) moveCards(event);
            if (action == MotionEvent.ACTION_UP) {
                velocity.addMovement(event);
                velocity.computeCurrentVelocity(1000);
                float distance = startX - event.getX();
                boolean fast = Math.abs(distance) > touchSlop * 2 && Math.abs(velocity.getXVelocity()) > dp(480);
                int target = Math.round(position);
                int origin = Math.round(startPosition);
                if (target == origin && (Math.abs(distance) > dp(40) || fast))
                    target += distance > 0 ? 1 : -1;
                endDrag(target);
            } else if (action == MotionEvent.ACTION_CANCEL) {
                endDrag(selected);
            }
            return true;
        }

        private void endDrag(int target) {
            velocity.recycle();
            velocity = null;
            dragging = false;
            select(target, true);
        }

        @Override protected void onDetachedFromWindow() {
            if (settle != null) settle.cancel();
            if (velocity != null) {
                velocity.recycle();
                velocity = null;
            }
            dragging = false;
            super.onDetachedFromWindow();
        }
    }

    private final class Card extends FrameLayout {
        private final FrameLayout artwork;
        private final ImageView preview;
        private final LinearLayout caption;
        private final TextView title, detail;
        private final View badge;
        private int index = -1;
        private WorldScenes.Scene boundScene;

        Card(Context context, GlassUi glass) {
            super(context);
            setFocusable(true);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);

            var surface = glass.panel(CARD_RADIUS, glass.dark ? 0xc539424b : 0xbde6eff3);
            surface.setDuplicateParentStateEnabled(true);
            surface.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            addView(surface, new LayoutParams(-1, -1));
            if (glass.experimentalGlass()) GlassPress.attachSurface(surface, CARD_RADIUS);
            else HostMotion.press(surface);

            artwork = new FrameLayout(context);
            var outline = new GradientDrawable();
            outline.setColor(0xff29353c);
            outline.setCornerRadius(dp(CARD_RADIUS) - 1);
            artwork.setBackground(outline);
            artwork.setClipToOutline(true);
            var inset = new LayoutParams(-1, -1);
            inset.setMargins(1, 1, 1, 1);
            surface.addView(artwork, inset);

            preview = new ImageView(context);
            preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            artwork.addView(preview, new LayoutParams(-1, -1));

            var shade = new View(context);
            shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{Color.TRANSPARENT, 0x44000000, 0xd9000000}));
            artwork.addView(shade, new LayoutParams(-1, dp(140), Gravity.BOTTOM));
            caption = new LinearLayout(context);
            caption.setOrientation(LinearLayout.VERTICAL);
            var captionSlot = new LayoutParams(-1, -2, Gravity.BOTTOM);
            captionSlot.setMargins(dp(16), 0, dp(16), dp(16));
            artwork.addView(caption, captionSlot);
            detail = new TextView(context);
            glass.text(detail, 13, 0xdfffffff);
            detail.setMaxLines(2);
            detail.setEllipsize(TextUtils.TruncateAt.END);
            caption.addView(detail, new LinearLayout.LayoutParams(-1, -2));
            title = new TextView(context);
            glass.text(title, 22, Color.WHITE);
            title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            caption.addView(title, new LinearLayout.LayoutParams(-1, -2));

            var indicator = glass.control(0xff33424c);
            indicator.addView(glass.glyph("chevron", Color.WHITE), new LayoutParams(dp(18), dp(18), Gravity.CENTER));
            var badgePosition = new LayoutParams(dp(34), dp(34), Gravity.TOP | Gravity.END);
            badgePosition.topMargin = dp(10);
            badgePosition.setMarginEnd(dp(10));
            artwork.addView(indicator, badgePosition);
            badge = indicator;
        }

        void bind(int index) {
            var group = scenes.get(index);
            var scene = preferredVariant(group);
            if (this.index == index && boundScene == scene) return;
            this.index = index;
            boundScene = scene;
            setContentDescription(group.defaultScene().title());
            title.setText(group.defaultScene().title());
            detail.setText(scene.detail());
            detail.setVisibility(scene.detail().isEmpty() ? GONE : VISIBLE);
            WorldSceneImages.cover(preview, scene);
        }

        @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }

        @Override public void setSelected(boolean selected) {
            super.setSelected(selected);
            badge.setVisibility(selected ? VISIBLE : INVISIBLE);
        }
    }
}
