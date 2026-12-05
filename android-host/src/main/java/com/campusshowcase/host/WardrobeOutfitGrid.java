package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Consumer;

final class WardrobeOutfitGrid extends FrameLayout {
    record Entry(String outfit, String title, ManagedResources.Item preview, boolean wearable,
                 ManagedResources.Item model) {}

    private static final int SELECTED_EDGE = 0xff935d4f;
    private static final int DOWNLOAD_SHADE = 0x40000000;
    private final GlassUi glass;
    private final ManagedResources resources;
    private final Consumer<Entry> tryOn;
    private final Runnable missingLook;
    private final HashMap<String, List<ManagedResources.Item>> byRole = new HashMap<>();
    private final HashMap<String, ManagedResources.Item> models = new HashMap<>();
    private final GridView grid;
    private final TextView empty;
    private List<Entry> visible = List.of();
    private String shown = "";
    private String downloading = "";
    private int downloadProgress;
    private int previewStatus = R.string.wardrobe_loading;
    private final BaseAdapter cards = new BaseAdapter() {
        @Override public int getCount() { return visible.size(); }
        @Override public Object getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Card card = recycled instanceof Card previous ? previous : new Card();
            card.bind(visible.get(position));
            return card;
        }
    };

    WardrobeOutfitGrid(Context context, GlassUi glass, Consumer<Entry> tryOn,
                      Runnable missingLook, Runnable catalogReady) {
        super(context);
        this.glass = glass;
        this.tryOn = tryOn;
        this.missingLook = missingLook;
        resources = ManagedResources.open(context);
        setPadding(0, dp(8), 0, 0);
        grid = new GridView(context);
        grid.setNumColumns(2);
        grid.setVerticalSpacing(dp(8));
        grid.setHorizontalSpacing(dp(8));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setOverScrollMode(OVER_SCROLL_NEVER);
        grid.setVerticalScrollBarEnabled(false);
        grid.setAdapter(cards);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            activate(visible.get(position));
        });
        addView(grid, new FrameLayout.LayoutParams(-1, -1));
        empty = label(R.string.wardrobe_loading, 14);
        glass.text(empty, 14, 0xff392922);
        empty.setPadding(dp(8), dp(24), dp(8), dp(8));
        addView(empty, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        grid.setEmptyView(empty);

        resources.loadWardrobePreviews(items -> {
            for (var item : items) {
                if (item.id().startsWith("mdl_chr_")) models.put(item.id(), item);
                else byRole.computeIfAbsent(item.group(), key -> new ArrayList<>()).add(item);
            }
            for (var group : byRole.values()) group.sort(java.util.Comparator.comparing(ManagedResources.Item::id));
            previewStatus = R.string.wardrobe_preview_empty;
            catalogReady.run();
        }, () -> {
            previewStatus = R.string.wardrobe_preview_error;
            catalogReady.run();
        });
    }

    private void activate(Entry entry) {
        if (!grid.isEnabled()) return;
        if (entry.wearable() || entry.model() != null) tryOn.accept(entry);
        else missingLook.run();
    }

    List<ManagedResources.Item> previews(String role) {
        return byRole.getOrDefault(role, List.of());
    }

    ManagedResources.Item headModel(String outfit) {
        return modelById("mdl_chr_" + outfit + "_hair");
    }

    ManagedResources.Item bodyModel(String outfit) {
        return modelById("mdl_chr_" + outfit + "_body");
    }

    List<ManagedResources.Item> localModels(String role, boolean head) {
        String prefix = "mdl_chr_" + role + "-";
        String suffix = head ? "_hair" : "_body";
        var local = new ArrayList<ManagedResources.Item>();
        for (var model : models.values()) {
            if (model.id().startsWith(prefix) && model.id().endsWith(suffix) && available(model)) local.add(model);
        }
        local.sort(java.util.Comparator.comparing(ManagedResources.Item::id));
        return local;
    }

    boolean available(ManagedResources.Item model) {
        return model != null && resources.hasWardrobeModel(model);
    }

    ManagedResources.Item modelById(String id) { return models.get(id); }

    int position(Entry entry) { return visible.indexOf(entry); }

    static String outfitId(ManagedResources.Item item) {
        String id = item.id();
        String prefix = id.startsWith("img_cos_costume_head_") ? "img_cos_costume_head_" : "img_cos_";
        return id.substring(prefix.length(), id.lastIndexOf('_'));
    }

    void show(List<Entry> entries, int emptyHint, boolean fromTop) {
        visible = entries;
        empty.setText(emptyHint == 0 ? previewStatus : emptyHint);
        if (fromTop) grid.setAdapter(cards);
        else cards.notifyDataSetChanged();
    }

    void showWorn(String outfit, boolean enabled) {
        if (!shown.equals(outfit)) {
            String previous = shown;
            shown = outfit;
            for (int index = 0; index < grid.getChildCount(); index++) {
                if (grid.getChildAt(index) instanceof Card card && card.entry != null
                        && (card.entry.outfit().equals(outfit) || card.entry.outfit().equals(previous)))
                    card.markSelection();
            }
        }
        grid.setEnabled(enabled);
    }

    void downloadModel(ManagedResources.Item item, ManagedResources.Item defaultHead, Runnable equipped, Runnable failed) {
        downloading = item.id();
        progress(-1);
        java.util.function.IntConsumer update = value -> progress(value >= 100 ? -1 : value);
        resources.getWardrobeModel(item, update, () -> {
            if (defaultHead == null) equipped.run();
            else resources.getWardrobeModel(defaultHead, update, equipped, failed);
        }, failed);
    }

    void finishDownload() {
        String previous = downloading;
        downloading = "";
        if (!previous.isEmpty()) updateCard(previous);
    }

    private void progress(int value) {
        downloadProgress = value;
        updateCard(downloading);
    }

    private void updateCard(String id) {
        for (int index = 0; index < grid.getChildCount(); index++) {
            if (grid.getChildAt(index) instanceof Card card && card.entry != null
                    && card.entry.model() != null && card.entry.model().id().equals(id))
                card.bind(card.entry);
        }
    }

    private TextView label(int text, int size) {
        var label = new TextView(getContext());
        glass.text(label, size, Color.WHITE);
        label.setGravity(Gravity.CENTER);
        if (text != 0) label.setText(text);
        return label;
    }

    private final class Card extends FrameLayout {
        final FrameLayout art;
        final ImageView preview;
        final View shade;
        final View icon;
        final View selection;
        final ProgressBar spinner;
        final ProgressRing ring;
        final TextView caption;
        Entry entry;

        Card() {
            super(WardrobeOutfitGrid.this.getContext());
            setLayoutParams(new AbsListView.LayoutParams(-1, dp(134)));
            var surface = glass.panel(14, 0xb5fff8ef);
            surface.setDuplicateParentStateEnabled(true);
            addView(surface, new FrameLayout.LayoutParams(-1, -1));
            art = new FrameLayout(getContext());
            surface.addView(art, new FrameLayout.LayoutParams(-1, -1));
            preview = new ImageView(getContext());
            preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.addView(preview, new FrameLayout.LayoutParams(-1, -1));
            shade = new View(getContext());
            shade.setBackgroundColor(DOWNLOAD_SHADE);
            art.addView(shade, new FrameLayout.LayoutParams(-1, -1));
            icon = glass.glyph("downloadAsset", Color.WHITE);
            art.addView(icon, new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER));
            spinner = new ProgressBar(getContext());
            spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
            art.addView(spinner, new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER));
            ring = new ProgressRing();
            art.addView(ring, new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER));
            caption = label(0, 12);
            caption.setMaxLines(2);
            caption.setEllipsize(android.text.TextUtils.TruncateAt.END);
            caption.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            caption.setPadding(dp(2), 0, dp(2), 0);
            var captionShade = new android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{Color.TRANSPARENT, 0xc6111a23});
            caption.setBackground(captionShade);
            surface.addView(caption, new FrameLayout.LayoutParams(-1, dp(31), Gravity.BOTTOM));
            selection = new View(getContext());
            var edge = new android.graphics.drawable.GradientDrawable();
            edge.setColor(Color.TRANSPARENT);
            edge.setCornerRadius(dp(14));
            edge.setStroke(1, SELECTED_EDGE);
            selection.setBackground(edge);
            addView(selection, new FrameLayout.LayoutParams(-1, -1));
            if (glass.experimentalGlass()) GlassPress.attachSurface(surface, 14);
            else HostMotion.press(surface);
        }

        void bind(Entry next) {
            entry = next;
            var item = entry.preview();
            var model = entry.model();
            if (preview.getDrawable() == null || !next.equals(preview.getTag())) {
                Drawable image = previewArt(item);
                preview.setImageDrawable(image != null ? image : installedArt(entry.outfit()));
                preview.setTag(next);
            }
            boolean transferring = model != null && downloading.equals(model.id());
            boolean missing = model != null ? !resources.hasWardrobeModel(model) : !entry.wearable();
            shade.setVisibility(missing || transferring ? VISIBLE : GONE);
            icon.setVisibility(missing && model != null && !transferring ? VISIBLE : GONE);
            spinner.setVisibility(transferring && downloadProgress < 0 ? VISIBLE : GONE);
            ring.setVisibility(transferring && downloadProgress >= 0 ? VISIBLE : GONE);
            if (transferring && downloadProgress >= 0) {
                ring.percent = downloadProgress;
                ring.invalidate();
            }
            caption.setText(entry.title());
            int status = transferring ? R.string.wardrobe_preview_downloading
                    : model != null && missing ? R.string.resources_download
                    : missing ? R.string.wardrobe_preview_only : 0;
            setContentDescription(status == 0 ? entry.title() : entry.title() + " · " + getString(status));
            markSelection();
        }

        void markSelection() {
            boolean wearing = (entry.wearable() || entry.model() != null) && shown.equals(entry.outfit());
            setActivated(wearing);
            selection.setVisibility(wearing ? VISIBLE : INVISIBLE);
        }
    }

    private Drawable previewArt(ManagedResources.Item item) {
        if (item == null) return null;
        var file = resources.wardrobeThumbnail(item);
        if (file.isFile()) return Drawable.createFromPath(file.getAbsolutePath());
        try (var input = getContext().getAssets().open("wardrobe-parts/" + item.id() + ".webp")) {
            return Drawable.createFromStream(input, null);
        } catch (java.io.IOException missing) {
            return null;
        }
    }

    private Drawable installedArt(String outfit) {
        String role = outfit.substring(0, outfit.indexOf('-'));
        var file = WardrobePacks.preview(getContext(), role, outfit);
        if (file.isFile()) return Drawable.createFromPath(file.getAbsolutePath());
        try (var input = getContext().getAssets().open("wardrobe/" + outfit + ".webp")) {
            return Drawable.createFromStream(input, null);
        } catch (java.io.IOException noPreview) {
            return getContext().getDrawable(ModelContacts.cover(role));
        }
    }

    private final class ProgressRing extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF track = new RectF();
        int percent;

        ProgressRing() {
            super(WardrobeOutfitGrid.this.getContext());
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2.5f));
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override protected void onDraw(Canvas canvas) {
            float inset = paint.getStrokeWidth();
            track.set(inset, inset, getWidth() - inset, getHeight() - inset);
            paint.setColor(0x55ffffff);
            canvas.drawOval(track, paint);
            paint.setColor(0xffb6f4dc);
            canvas.drawArc(track, -90, percent * 3.6f, false, paint);
        }
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private String getString(int text) { return getContext().getString(text); }
}
