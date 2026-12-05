package com.campusshowcase.host;

import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.InputFilter;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.List;

final class RelationshipMapPage extends FrameLayout {
    private final WorldRelationshipMap map;
    private final GlassUi glass;
    private final RelationshipDiagram diagram;
    private final GlassScene liveGraph;
    private final FrameLayout header;
    private final FrameLayout dock;
    private final B6Client cardClient;
    private String selected = "";

    RelationshipMapPage(Context context, GlassUi glass, WorldRelationshipMap map, B6Client cardClient, Runnable back) {
        super(context);
        this.map = map;
        this.cardClient = cardClient;
        this.glass = glass;
        liveGraph = Build.VERSION.SDK_INT >= 31 ? new GlassScene(context, glass) : null;
        var graphLayer = liveGraph == null ? new FrameLayout(context) : liveGraph;
        addView(graphLayer, new FrameLayout.LayoutParams(-1, -1));
        if (liveGraph != null) graphLayer.addView(glass.backdrop(), new FrameLayout.LayoutParams(-1, -1));
        var focusWash = new ColorDrawable(glass.dark ? 0xff0a1018 : 0xfff3f8f6);
        focusWash.setAlpha(0);
        var shade = new View(context);
        shade.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        shade.setBackground(focusWash);
        graphLayer.addView(shade, new FrameLayout.LayoutParams(-1, -1));
        var portPreview = glass.panel(20, 0xbce5f0ed);
        var previewText = new LinearLayout(context);
        previewText.setOrientation(LinearLayout.VERTICAL);
        previewText.setPadding(dp(16), dp(10), dp(16), dp(10));
        var previewTitle = new TextView(context);
        glass.text(previewTitle, 15, 0xff163b35);
        previewTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        previewText.addView(previewTitle, -1, -2);
        var previewHint = new TextView(context);
        glass.text(previewHint, 13, 0xff3b5550);
        previewText.addView(previewHint, -1, -2);
        portPreview.addView(previewText, new FrameLayout.LayoutParams(-1, -2));
        portPreview.setVisibility(GONE);
        diagram = new RelationshipDiagram(context, glass, this::select, this::edit, this::drop, this::move,
                focusWash::setAlpha, (title, hint) -> {
                    previewTitle.setText(title);
                    previewHint.setText(hint);
                    portPreview.setVisibility(title.isEmpty() ? GONE : VISIBLE);
                }, this::addNode, id -> {
                    select(id);
                    addEdge(id);
                });
        graphLayer.addView(diagram, new FrameLayout.LayoutParams(-1, -1));
        var headerContent = new DetailHeader(context, glass, text(R.string.relationship_title), "", back, null);
        header = barSurface(28);
        header.addView(headerContent, new FrameLayout.LayoutParams(-1, -2));
        var headerSlot = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        headerSlot.setMargins(dp(10), dp(6), dp(10), 0);
        addView(header, headerSlot);
        var previewSlot = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        previewSlot.setMargins(dp(12), dp(68), dp(12), 0);
        addView(portPreview, previewSlot);
        dock = barSurface(32);
        var actions = new LinearLayout(context);
        actions.setGravity(Gravity.CENTER);
        dock.addView(actions, new FrameLayout.LayoutParams(-2, -1, Gravity.CENTER));
        int touch = AppTheme.touchSize(context);
        actions.addView(glass.navIcon("search", text(R.string.relationship_select),
                () -> choose(text(R.string.relationship_select), map.nodes(), node -> {
                    select(node.id());
                    diagram.centerOn(node.id());
                })),
                new LinearLayout.LayoutParams(touch, touch));
        var center = new LinearLayout.LayoutParams(touch, touch);
        center.setMarginStart(dp(8));
        actions.addView(glass.navIcon("resetLook", text(R.string.relationship_center), () -> {
            select("");
            diagram.fit();
        }), center);
        var add = new LinearLayout.LayoutParams(touch, touch);
        add.setMarginStart(dp(8));
        actions.addView(glass.navIcon("plus", text(R.string.relationship_add_menu), this::addMenu), add);
        var toolbar = new FrameLayout.LayoutParams(3 * touch + dp(32), Math.max(dp(64), touch + dp(8)),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        toolbar.bottomMargin = dp(12);
        addView(dock, toolbar);
        refresh();
        for (var node : map.nodes()) loadPortrait(node);
    }

    private FrameLayout barSurface(float radius) {
        int tint = glass.dark ? 0x78303f4c : 0x8aebf5f2;
        return GlassScene.worldControl(getContext(), glass, liveGraph, tint, radius);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        diagram.setMarkerInsets(header.getBottom(), getHeight() - dock.getTop());
    }

    private String text(int id) { return getContext().getString(id); }
    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private String name(String id) {
        return map.nodes().stream().filter(node -> node.id().equals(id)).findFirst().map(WorldRelationshipMap.Node::name).orElse(id);
    }

    private void select(String node) {
        selected = node;
        diagram.selectPerson(node);
    }

    private void refresh() {
        diagram.bind(map.nodes(), map.edges(), map.positions(), selected);
    }

    private void addMenu() {
        var sheet = catalogForm(R.string.relationship_add_menu);
        var dialog = StoryGlassDialog.catalogSheet(this, glass, sheet, liveGraph);
        var options = catalogRows();
        options.addView(catalogAction(text(R.string.relationship_add_node), false, false, () -> {
            dialog.dismiss();
            addNode(null);
        }), new LinearLayout.LayoutParams(-1, -2));
        options.addView(catalogAction(text(R.string.relationship_add_edge), false, false, () -> {
            dialog.dismiss();
            if (selected.isEmpty()) choose(text(R.string.relationship_select), map.nodes(), node -> addEdge(node.id()));
            else addEdge(selected);
        }), new LinearLayout.LayoutParams(-1, -2));
        sheet.addView(options, -1, -2);
        addCatalogCancel(sheet, dialog);
        dialog.show();
    }

    private void move(String node, WorldRelationshipMap.Position position) {
        try { map.move(node, position); }
        catch (Exception error) {
            refresh();
            failed(error);
        }
    }

    private void drop(WorldRelationshipMap.Edge edge, boolean source, String node) {
        try {
            if (node == null) map.update(edge.from(), edge.to(), "", "", true);
            else {
                String from = source ? node : edge.from();
                String to = source ? edge.to() : node;
                if (!map.reconnect(edge, from, to)) {
                    android.widget.Toast.makeText(getContext(), R.string.relationship_duplicate_edge,
                            android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                select(node);
            }
            refresh();
        } catch (Exception error) {
            failed(error);
        }
    }

    private void choose(String title, List<WorldRelationshipMap.Node> people,
                        java.util.function.Consumer<WorldRelationshipMap.Node> callback) {
        var sheet = catalogForm(title);
        var dialog = StoryGlassDialog.catalogSheet(this, glass, sheet, liveGraph);
        var scroll = new ScrollView(getContext());
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(dp(8));
        var options = catalogRows();
        for (var person : people) {
            var item = catalogAction(person.name(), false, selected.equals(person.id()), () -> {
                dialog.dismiss();
                callback.accept(person);
            });
            options.addView(item, new LinearLayout.LayoutParams(-1, -2));
        }
        scroll.addView(options, new FrameLayout.LayoutParams(-1, -2));
        int stride = catalogRowHeight() + options.getDividerDrawable().getIntrinsicHeight();
        int visibleRows = Math.max(1, getHeight() * 44 / 100 / stride);
        sheet.addView(scroll, -1, Math.min(people.size(), visibleRows) * stride);
        addCatalogCancel(sheet, dialog);
        dialog.show();
    }

    private LinearLayout catalogForm(int title) {
        return catalogForm(text(title));
    }

    private LinearLayout catalogForm(String title) {
        var sheet = new LinearLayout(getContext());
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(24), dp(24), dp(24), dp(24));
        var heading = new TextView(getContext());
        heading.setText(title);
        glass.text(heading, 24, 0xff161618);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        androidx.core.view.ViewCompat.setAccessibilityHeading(heading, true);
        var titleSlot = new LinearLayout.LayoutParams(-1, -2);
        titleSlot.bottomMargin = dp(12);
        sheet.addView(heading, titleSlot);
        return sheet;
    }

    private LinearLayout catalogRows() {
        var options = new LinearLayout(getContext());
        options.setOrientation(LinearLayout.VERTICAL);
        var separator = new GradientDrawable();
        separator.setColor(glass.dark ? 0x24ffffff : 0x18000000);
        separator.setSize(1, Math.max(1, dp(.5f)));
        options.setDividerDrawable(separator);
        options.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        options.setDividerPadding(dp(12));
        return options;
    }

    private void addCatalogCancel(LinearLayout sheet, Dialog dialog) {
        var cancel = catalogAction(text(android.R.string.cancel), true, false, dialog::dismiss);
        var footer = new LinearLayout.LayoutParams(-1, -2);
        footer.topMargin = dp(16);
        sheet.addView(cancel, footer);
    }

    private int catalogRowHeight() {
        return Math.max(dp(52), AppTheme.touchSize(getContext()));
    }

    private TextView catalogAction(String title, boolean footer, boolean active, Runnable action) {
        var item = new TextView(getContext());
        item.setText(title);
        item.setSingleLine(true);
        item.setEllipsize(TextUtils.TruncateAt.END);
        item.setGravity(Gravity.CENTER_VERTICAL | (footer ? Gravity.CENTER_HORIZONTAL : Gravity.START));
        item.setMinHeight(footer ? AppTheme.touchSize(getContext()) : catalogRowHeight());
        item.setPaddingRelative(dp(12), dp(8), dp(12), dp(8));
        glass.text(item, 16, 0xff161618);
        int fill = footer ? (glass.dark ? 0x20ffffff : 0x14000000)
                : active ? (glass.dark ? 0x28ffffff : 0x150088ff) : 0x00000000;
        item.setBackground(actionBackground(footer ? 28 : 12, fill));
        item.setSelected(active);
        item.setFocusable(true);
        item.setOnClickListener(view -> action.run());
        return item;
    }

    private RippleDrawable actionBackground(int radius, int fill) {
        var face = new GradientDrawable();
        face.setCornerRadius(dp(radius));
        face.setColor(fill);
        var mask = new GradientDrawable();
        mask.setCornerRadius(dp(radius));
        mask.setColor(0xffffffff);
        return new RippleDrawable(ColorStateList.valueOf(glass.dark ? 0x30ffffff : 0x21000000), face, mask);
    }

    private EditText field(int hint, int size, String initial) {
        var input = new EditText(getContext());
        input.setHint(hint);
        input.setText(initial);
        input.setSingleLine(true);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(size)});
        input.setMinHeight(AppTheme.touchSize(getContext()));
        glass.text(input, 16, 0xff163b35);
        GlassInput.style(input, glass);
        input.setPaddingRelative(dp(14), dp(8), dp(14), dp(8));
        return input;
    }

    private LinearLayout.LayoutParams row() {
        var row = new LinearLayout.LayoutParams(-1, -2);
        row.bottomMargin = dp(8);
        return row;
    }

    private Dialog sheetDialog(LinearLayout sheet) {
        var dialog = StoryGlassDialog.catalogSheet(this, glass, sheet, liveGraph);
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        return dialog;
    }

    private void addFormActions(LinearLayout form, Dialog dialog, Runnable onSave) {
        var actions = new LinearLayout(getContext());
        var cancel = catalogAction(text(android.R.string.cancel), true, false, dialog::dismiss);
        var save = catalogAction(text(R.string.relationship_save), true, false, onSave);
        save.setBackground(actionBackground(28, glass.dark ? 0xff006ac2 : 0xff006cc7));
        save.setTextColor(0xffffffff);
        var cancelSlot = new LinearLayout.LayoutParams(0, -2, 1);
        cancelSlot.setMarginEnd(dp(12));
        actions.addView(cancel, cancelSlot);
        actions.addView(save, new LinearLayout.LayoutParams(0, -2, 1));
        var footer = new LinearLayout.LayoutParams(-1, -2);
        footer.topMargin = dp(12);
        form.addView(actions, footer);
    }

    private void loadPortrait(WorldRelationshipMap.Node node) {
        if (cardClient == null || node.cardId().isEmpty() || !node.hasCover()) return;
        CharacterCardFlow.IO.execute(() -> {
            try {
                var bitmap = CharacterCardFlow.readThumbnail(cardClient, node.cardId(), 192);
                if (bitmap != null) post(() -> diagram.setCardPortrait(node.id(), bitmap));
            } catch (Exception e) { android.util.Log.w("Relationships", "Loading character card portrait", e); }
        });
    }

    private void addNode(WorldRelationshipMap.Position position) {
        var form = catalogForm(R.string.relationship_add_node);
        var dialog = StoryGlassDialog.catalogSheet(this, glass, form, liveGraph);
        var status = new TextView(getContext());
        glass.text(status, 15, 0xff365852);
        status.setText(R.string.shell_card_loading);
        form.addView(status, -1, -2);
        var choices = catalogRows();
        var scroll = new ScrollView(getContext());
        scroll.addView(choices);
        form.addView(scroll, -1, Math.max(catalogRowHeight(), getHeight() * 44 / 100));
        addCatalogCancel(form, dialog);
        dialog.show();
        CharacterCardFlow.IO.execute(() -> {
            try {
                var owned = cardClient == null ? List.<CharacterCardGallery.Card>of() : CharacterCardFlow.readOwnedCards(cardClient);
                var cards = CharacterCardGallery.allCards(owned);
                post(() -> {
                    if (!dialog.isShowing()) return;
                    boolean available = cards.stream().anyMatch(card -> !map.contains(card.instance()));
                    status.setText(cardClient == null ? R.string.shell_card_connect_service
                            : available ? R.string.relationship_pick_card : R.string.relationship_all_added);
                    for (var card : cards) {
                        boolean present = map.contains(card.instance());
                        String title = present ? getContext().getString(R.string.relationship_already_added, card.name()) : card.name();
                        var item = catalogAction(title, false, false, () -> {
                            try {
                                var node = map.add(card, position);
                                refresh();
                                select(node.id());
                                if (position == null) diagram.centerOn(node.id());
                                loadPortrait(node);
                                dialog.dismiss();
                            } catch (Exception error) { failed(error); }
                        });
                        item.setEnabled(!present);
                        if (present) item.setAlpha(.62f);
                        choices.addView(item, -1, -2);
                    }
                });
            } catch (Exception e) {
                post(() -> { if (dialog.isShowing()) status.setText(R.string.relationship_cards_error); });
            }
        });
    }

    private void addEdge(String from) {
        choose(getContext().getString(R.string.relationship_from_target, name(from)), map.nodes().stream().filter(node -> !from.equals(node.id()))
                        .collect(java.util.stream.Collectors.toList()),
                node -> edit(from, node.id()));
    }

    private void edit(String from, String to) {
        var existing = map.edge(from, to);
        var form = catalogForm(name(from) + " → " + name(to));
        var label = field(R.string.relationship_label, 120, existing == null ? "" : existing.label());
        var address = field(R.string.relationship_address, 50, existing == null ? "" : existing.address());
        form.addView(label, row());
        form.addView(address, row());
        var dialog = sheetDialog(form);
        if (existing != null) {
            var remove = catalogAction(text(R.string.relationship_remove), false, false, () -> {
                try {
                    map.update(from, to, "", "", true);
                    refresh();
                    dialog.dismiss();
                } catch (Exception error) { failed(error); }
            });
            remove.setTextColor(glass.dark ? 0xffffb3ae : 0xff9b2020);
            form.addView(remove, row());
        }
        addFormActions(form, dialog, () -> {
            String value = label.getText().toString().trim();
            if (value.isEmpty()) { label.setError(text(R.string.relationship_required)); return; }
            try {
                map.update(from, to, value, address.getText().toString().trim(), false);
                refresh();
                dialog.dismiss();
            } catch (Exception error) { failed(error); }
        });
        dialog.show();
    }

    private void failed(Exception error) {
        android.util.Log.w("Relationships", "Saving world relations", error);
        android.widget.Toast.makeText(getContext(), R.string.relationship_save_error, android.widget.Toast.LENGTH_SHORT).show();
    }
}
