package com.campusshowcase.host;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Consumer;

final class CharacterCardGallery extends FrameLayout {
    private static final int INK = 0xff193731;

    record Card(String id, String name, String instance, boolean hasCover, ModelContacts.Person builtIn) {}

    interface Actions {
        void add();
        void open(Card card);
        void copy(List<Card> cards);
        void delete(List<Card> cards);
        void export(List<Card> cards);
        void cover(Card card, Consumer<Bitmap> display);
    }

    private final GlassUi glass;
    private final Actions actions;
    private final List<Card> cards = new ArrayList<>();
    private final LinkedHashSet<Card> selected = new LinkedHashSet<>();
    private final Covers covers = new Covers();
    private final FrameLayout add;
    private final FrameLayout stage;
    private final GridView grid;
    private final TextView editText, status, count;
    private final LinearLayout toolbar;
    private final View copy, delete, edit, export;
    private final LinearLayout heading;
    private final LayoutParams headingSlot;
    private ModelLoadingView initialLoad;
    private boolean editing;

    CharacterCardGallery(Context context, GlassUi glass, Runnable back, Actions actions) {
        super(context);
        this.glass = glass;
        this.actions = actions;
        var gallery = new LinearLayout(context);
        gallery.setOrientation(LinearLayout.VERTICAL);

        var header = new FrameLayout(context);
        heading = new LinearLayout(context);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setPadding(dp(14), 0, dp(14), 0);
        heading.addView(glass.navIcon("back", getContext().getString(R.string.shell_back), back), new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView title = label(getContext().getString(R.string.shell_character_cards), 24, INK);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        var titleSlot = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
        titleSlot.setMarginStart(dp(10));
        heading.addView(title, titleSlot);
        headingSlot = new LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL);
        header.addView(heading, headingSlot);

        export = glass.navIcon("export", getContext().getString(R.string.shell_card_export), () -> actions.export(new ArrayList<>(selected)));
        export.setTooltipText(getContext().getString(R.string.shell_card_export));
        var exportSlot = new LayoutParams(dp(48), dp(48), Gravity.END | Gravity.CENTER_VERTICAL);
        exportSlot.setMarginEnd(dp(94));
        header.addView(export, exportSlot);

        var editButton = glass.control(0xc3dfeae9);
        edit = editButton;
        editText = label(getContext().getString(R.string.shell_edit), 15, INK);
        editText.setGravity(Gravity.CENTER);
        editButton.addView(editText, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
        edit.setOnClickListener(v -> setEditing(!editing));
        var editSlot = new LayoutParams(dp(70), dp(48), Gravity.END | Gravity.CENTER_VERTICAL);
        editSlot.setMarginEnd(dp(16));
        header.addView(edit, editSlot);
        gallery.addView(header, new LinearLayout.LayoutParams(MATCH_PARENT, dp(66)));

        toolbar = new LinearLayout(context);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(16), 0, dp(16), dp(8));
        count = label("", 14, INK);
        count.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        toolbar.addView(count, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        copy = batchButton(getContext().getString(R.string.shell_copy), () -> actions.copy(new ArrayList<>(selected)));
        delete = batchButton(getContext().getString(R.string.shell_delete), () -> actions.delete(new ArrayList<>(selected)));
        gallery.addView(toolbar, MATCH_PARENT, WRAP_CONTENT);
        status = label("", 14, INK);
        status.setPadding(dp(16), 0, dp(16), dp(6));
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(GONE);
        gallery.addView(status);

        stage = new FrameLayout(context);
        grid = new GridView(context);
        grid.setNumColumns(3);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(9));
        grid.setVerticalSpacing(dp(13));
        grid.setPadding(dp(16), dp(8), dp(16), dp(80));
        grid.setClipToPadding(false);
        grid.setVerticalScrollBarEnabled(false);
        grid.setOverScrollMode(OVER_SCROLL_NEVER);
        grid.setSelector(android.R.color.transparent);
        grid.setAdapter(covers);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            Card card = cards.get(position);
            if (!editing) {
                actions.open(card);
                return;
            }
            if (!selected.add(card)) selected.remove(card);
            ((CoverTile) view).showSelection();
            updateToolbar();
        });
        stage.addView(grid, new LayoutParams(MATCH_PARENT, MATCH_PARENT));

        add = glass.control(glass.dark ? 0xff30546d : 0xffb4d9e5);
        int plusInk = glass.dark ? Color.WHITE : 0xff154b60;
        add.addView(glass.glyph("plus", plusInk), new LayoutParams(dp(30), dp(30), Gravity.CENTER));
        add.setContentDescription(getContext().getString(R.string.shell_card_add));
        add.setOnClickListener(v -> actions.add());
        var addSlot = new LayoutParams(dp(58), dp(58), Gravity.BOTTOM | Gravity.END);
        addSlot.setMarginEnd(dp(16));
        addSlot.bottomMargin = dp(15);
        stage.addView(add, addSlot);
        gallery.addView(stage, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        addView(gallery, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
        setEditing(false);
    }

    void startInitialLoad() {
        initialLoad = new ModelLoadingView(getContext(), glass, R.string.shell_card_loading);
        grid.setVisibility(INVISIBLE);
        add.setVisibility(INVISIBLE);
        edit.setVisibility(INVISIBLE);
        stage.addView(initialLoad, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
    }

    boolean initialLoadPending() { return initialLoad != null; }

    void finishInitialLoad() {
        var waiting = initialLoad;
        if (waiting == null) return;
        initialLoad = null;
        grid.setVisibility(VISIBLE);
        add.setVisibility(VISIBLE);
        edit.setVisibility(VISIBLE);
        waiting.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        waiting.finish(() -> stage.removeView(waiting));
    }

    static List<Card> allCards(List<Card> owned) {
        var all = new ArrayList<>(owned);
        for (var model : ModelContacts.ALL) all.add(new Card(model.id, model.name, model.id, true, model));
        return all;
    }

    void showCards(List<Card> owned) {
        cards.clear();
        cards.addAll(allCards(owned));
        selected.retainAll(cards);
        covers.notifyDataSetChanged();
        updateToolbar();
    }

    void status(String message) {
        status.setText(message);
        status.setVisibility(message.isEmpty() ? GONE : VISIBLE);
    }

    boolean backWithinPage() {
        if (!editing) return false;
        setEditing(false);
        return true;
    }

    void setEditing(boolean value) {
        editing = value;
        selected.clear();
        editText.setText(value ? getContext().getString(R.string.shell_done) : getContext().getString(R.string.shell_edit));
        headingSlot.setMarginEnd(dp(value ? 144 : 88));
        heading.setLayoutParams(headingSlot);
        export.setVisibility(value ? VISIBLE : GONE);
        toolbar.setVisibility(value ? VISIBLE : GONE);
        add.setVisibility(value ? GONE : VISIBLE);
        if (value) {
            HostMotion.page(toolbar);
            HostMotion.page(export);
        }
        covers.notifyDataSetChanged();
        updateToolbar();
    }

    private void updateToolbar() {
        boolean builtInSelected = selected.stream().anyMatch(card -> card.builtIn != null);
        count.setText(getContext().getString(R.string.shell_card_selection_count, selected.size())
                + (builtInSelected ? "\n" + getContext().getString(R.string.shell_card_builtins_hint) : ""));
        enabled(copy, !selected.isEmpty());
        enabled(delete, !selected.isEmpty() && !builtInSelected);
        enabled(export, !selected.isEmpty());
    }

    private static void enabled(View view, boolean value) {
        view.setEnabled(value);
        view.setAlpha(value ? 1 : .46f);
    }

    private View batchButton(String title, Runnable action) {
        var button = glass.control(0xa4e5efee);
        TextView text = label(title, 15, INK);
        text.setGravity(Gravity.CENTER);
        button.addView(text, new LayoutParams(MATCH_PARENT, MATCH_PARENT));
        button.setOnClickListener(v -> action.run());
        var slot = new LinearLayout.LayoutParams(dp(68), dp(48));
        slot.setMarginStart(dp(8));
        toolbar.addView(button, slot);
        return button;
    }

    private TextView label(String text, int size, int tint) {
        var label = new TextView(getContext());
        glass.text(label, size, tint);
        label.setText(text);
        return label;
    }

    private GradientDrawable flat(int tint, float radius) {
        var shape = new GradientDrawable();
        shape.setColor(tint);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private final class Covers extends BaseAdapter {
        @Override public int getCount() { return cards.size(); }
        @Override public Card getItem(int index) { return cards.get(index); }
        @Override public long getItemId(int index) { return index; }

        @Override public View getView(int index, View reused, ViewGroup parent) {
            var tile = reused instanceof CoverTile old ? old : new CoverTile();
            tile.bind(getItem(index));
            return tile;
        }
    }

    private final class CoverTile extends FrameLayout {
        private final ImageView cover;
        private final TextView name;
        private final FrameLayout mark;
        private Card displayed;

        CoverTile() {
            super(CharacterCardGallery.this.getContext());
            setLayoutParams(new GridView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
            backplate(6, 0, glass.dark ? 0xff27313e : 0xffbdcfcd);
            backplate(3, 4, glass.dark ? 0xff343e4a : 0xffcbdad8);

            var face = new FrameLayout(getContext());
            face.setBackground(flat(glass.dark ? 0xff263343 : 0xffcedbda, 16));
            face.setClipToOutline(true);
            cover = new ImageView(getContext());
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            face.addView(cover, new LayoutParams(MATCH_PARENT, MATCH_PARENT));

            name = label("", 13, Color.WHITE);
            name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            name.setIncludeFontPadding(false);
            name.setSingleLine();
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setPadding(dp(8), dp(14), dp(6), dp(8));
            name.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            name.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] {Color.TRANSPARENT, 0xd7121721}));
            face.addView(name, new LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM));

            mark = new FrameLayout(getContext());
            mark.addView(glass.glyph("check", Color.WHITE), new LayoutParams(dp(16), dp(16), Gravity.CENTER));
            var markSlot = new LayoutParams(dp(25), dp(25), Gravity.TOP | Gravity.START);
            markSlot.setMargins(dp(8), dp(8), 0, 0);
            face.addView(mark, markSlot);

            var edge = flat(Color.TRANSPARENT, 16);
            edge.setStroke(1, glass.dark ? 0x49ffffff : 0x75ffffff);
            face.setForeground(edge);
            var faceSlot = new LayoutParams(MATCH_PARENT, MATCH_PARENT);
            faceSlot.bottomMargin = dp(8);
            addView(face, faceSlot);
            HostMotion.press(this);
        }

        private void backplate(int inset, int lift, int color) {
            var layer = new View(getContext());
            layer.setBackground(flat(color, 15));
            var slot = new LayoutParams(MATCH_PARENT, dp(28), Gravity.BOTTOM);
            slot.setMargins(dp(inset), 0, dp(inset), dp(lift));
            addView(layer, slot);
        }

        void bind(Card card) {
            displayed = card;
            if (card.builtIn != null) {
                cover.setImageResource(ModelContacts.cover(card.builtIn.id));
            } else {
                cover.setImageDrawable(null);
                if (card.hasCover) actions.cover(card, bitmap -> {
                    if (card.equals(displayed)) cover.setImageBitmap(bitmap);
                });
            }
            name.setText(card.name);
            showSelection();
        }

        void showSelection() {
            int state = selected.contains(displayed) ? R.string.shell_forward_selected : R.string.shell_forward_unselected;
            setContentDescription(editing ? getContext().getString(state, displayed.name) : displayed.name);
            mark.setVisibility(editing ? VISIBLE : GONE);
            boolean chosen = selected.contains(displayed);
            var circle = flat(chosen ? 0xff3076a9 : 0x83212732, 20);
            circle.setStroke(1, 0xe8ffffff);
            mark.setBackground(circle);
            mark.getChildAt(0).setVisibility(chosen ? VISIBLE : INVISIBLE);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int height = Math.round(MeasureSpec.getSize(widthSpec) * 1.92f) + dp(8);
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        }
    }
}

