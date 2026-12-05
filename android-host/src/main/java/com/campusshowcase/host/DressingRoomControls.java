package com.campusshowcase.host;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class DressingRoomControls extends FrameLayout {
    private static final int SELECTED_EDGE = 0xff935d4f;
    private static final int GLASS_TINT = 0xc2fff4e9;
    private static final int INK = 0xff392922;
    private static final int MUTED_INK = 0xff65564e;
    private static final int PANEL_INSET = 12;
    private final GlassUi glass;
    private final SharedPreferences preferences;
    private final Consumer<JSONObject> send;
    private final Runnable leave;
    private final IntConsumer showLoading;
    private final Map<String, List<String>> catalog = new LinkedHashMap<>();
    private final Map<String, String> names = new LinkedHashMap<>();
    private final Map<View, View> roleSelections = new LinkedHashMap<>();
    private final LinearLayout header, characters, footer, parts;
    private final FrameLayout rolePanel, sidePanel, statusPlate;
    private final WardrobeOutfitGrid outfitGrid;
    private final TextView name, status, presetsTab, savedTab, bodyTab, headTab;
    private final View backButton, zoomOut, hanger, reset, save, importPack, actions;
    private String character, shown = "", requestId = "";
    private String shownHead = "";
    private int phase;
    private boolean ready, failed, importing, browsing, savedPage, head;
    private int packStatus;
    private float lastBottom = -1, lastTop = -1, lastLeft = -1, lastRight = -1;
    private boolean lastBrowsing, lastHeadFocus;
    private Dialog confirmation;

    DressingRoomControls(Context context, GlassUi glass, SharedPreferences preferences,
                         Consumer<JSONObject> send, Runnable leave, Runnable choosePack, IntConsumer showLoading) {
        super(context);
        this.glass = glass;
        this.preferences = preferences;
        this.send = send;
        this.leave = leave;
        this.showLoading = showLoading;
        character = preferences.getString("character", ModelContacts.ALL.get(0).id);
        setClipChildren(false);
        setClipToPadding(false);

        header = column();
        header.setClipToPadding(false);
        var toolbar = new LinearLayout(context);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setClipChildren(false);
        int touch = AppTheme.touchSize(context);
        var navigation = new FrameLayout(context);
        navigation.setClipChildren(false);
        backButton = glass.navIcon("back", context.getString(R.string.shell_back), this::back);
        navigation.addView(backButton, new LayoutParams(touch, touch));
        zoomOut = glass.navIcon("zoomOut", context.getString(R.string.wardrobe_full_view), () -> browse(false));
        navigation.addView(zoomOut, new LayoutParams(touch, touch));
        zoomOut.setVisibility(GONE);
        toolbar.addView(navigation, new LinearLayout.LayoutParams(touch, touch));
        var heading = glass.panel(19, GLASS_TINT);
        var headings = column();
        headings.setGravity(Gravity.CENTER);
        headings.setPadding(dp(8), dp(6), dp(8), dp(6));
        TextView title = label(context.getString(R.string.world_ui_dressing_room), 17);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        headings.addView(title);
        name = label(characterName(character), 12);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        headings.addView(name, new LinearLayout.LayoutParams(-1, -2));
        heading.addView(headings);
        var middle = new LinearLayout.LayoutParams(0, -2, 1);
        middle.setMargins(dp(10), 0, dp(10), 0);
        toolbar.addView(heading, middle);
        hanger = glass.navIcon("hanger", context.getString(R.string.wardrobe_sets), () -> browse(!browsing));
        hanger.setEnabled(false);
        toolbar.addView(hanger, new LinearLayout.LayoutParams(touch, touch));
        importPack = glass.navIcon("plus", context.getString(R.string.wardrobe_import_pack), choosePack);
        importPack.setEnabled(false);
        var importSlot = new LinearLayout.LayoutParams(touch, touch);
        importSlot.setMarginStart(dp(8));
        toolbar.addView(importPack, importSlot);
        header.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));
        rolePanel = glass.panel(20, GLASS_TINT);
        var roleRow = column();
        roleRow.setPadding(dp(7), dp(4), dp(7), dp(4));
        characters = addStrip(roleRow);
        rolePanel.addView(roleRow);
        var roles = new LinearLayout.LayoutParams(-1, -2);
        roles.topMargin = dp(9);
        header.addView(rolePanel, roles);
        rolePanel.setVisibility(GONE);
        var top = new LayoutParams(-1, -2, Gravity.TOP);
        top.setMargins(dp(14), dp(10), dp(14), 0);
        addView(header, top);

        sidePanel = glass.panel(22, GLASS_TINT);
        sidePanel.setClickable(true);
        var side = column();
        side.setPadding(dp(8), dp(8), dp(8), dp(8));
        var tabs = new LinearLayout(context);
        presetsTab = tab(R.string.wardrobe_presets, () -> showSaved(false));
        savedTab = tab(R.string.wardrobe_my_looks, () -> showSaved(true));
        tabs.addView(presetsTab, new LinearLayout.LayoutParams(0, -2, 1));
        var tabSlot = new LinearLayout.LayoutParams(0, -2, 1);
        tabSlot.setMarginStart(dp(8));
        tabs.addView(savedTab, tabSlot);
        side.addView(tabs, new LinearLayout.LayoutParams(-1, -2));
        parts = new LinearLayout(context);
        bodyTab = tab(R.string.wardrobe_preview_body, () -> showPart(false));
        headTab = tab(R.string.wardrobe_preview_head, () -> showPart(true));
        parts.addView(bodyTab, new LinearLayout.LayoutParams(0, -2, 1));
        var headSlot = new LinearLayout.LayoutParams(0, -2, 1);
        headSlot.setMarginStart(dp(8));
        parts.addView(headTab, headSlot);
        var previewSlot = new LinearLayout.LayoutParams(-1, -2);
        previewSlot.topMargin = dp(8);
        side.addView(parts, previewSlot);
        outfitGrid = new WardrobeOutfitGrid(context, glass, this::activateLook, () -> {
            packStatus = R.string.wardrobe_look_missing;
            updateSelection();
        }, () -> { if (ready) renderOutfits(false); });
        side.addView(outfitGrid, new LinearLayout.LayoutParams(-1, 0, 1));
        sidePanel.addView(side, new LayoutParams(-1, -1));
        addView(sidePanel, new LayoutParams(dp(180), -1, Gravity.TOP | Gravity.RIGHT));
        sidePanel.setVisibility(GONE);

        footer = column();
        footer.setGravity(Gravity.CENTER_HORIZONTAL);
        footer.setClipChildren(false);
        var actions = new LinearLayout(context);
        this.actions = actions;
        actions.setClipChildren(false);
        reset = glass.navIcon("resetLook", context.getString(R.string.wardrobe_reset_look), () ->
                confirm(R.string.wardrobe_reset_question, R.string.shell_cancel, R.string.wardrobe_reset_look,
                        () -> choose(wornOutfit(), wornHead(), false)));
        actions.addView(reset, new LinearLayout.LayoutParams(touch, touch));
        save = glass.navIcon("saveLook", context.getString(R.string.wardrobe_save_look), () ->
                confirm(R.string.wardrobe_save_question, R.string.shell_cancel, R.string.wardrobe_save_look, this::saveLook));
        var saveSlot = new LinearLayout.LayoutParams(touch, touch);
        saveSlot.setMarginStart(dp(14));
        actions.addView(save, saveSlot);

        statusPlate = glass.panel(18, GLASS_TINT);
        var statusRow = new LinearLayout(context);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(dp(16), dp(9), dp(16), dp(9));
        status = label("", 14);
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        statusRow.addView(status, new LinearLayout.LayoutParams(-2, -2));
        statusPlate.addView(statusRow);
        statusPlate.setVisibility(GONE);
        var statusSlot = new LinearLayout.LayoutParams(-2, -2);
        statusSlot.bottomMargin = dp(8);
        footer.addView(statusPlate, statusSlot);
        footer.addView(actions, new LinearLayout.LayoutParams(-2, -2));
        actions.setVisibility(INVISIBLE);
        var bottom = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bottom.bottomMargin = dp(14);
        addView(footer, bottom);
    }

    void prepareRestore(JSONObject packet) throws JSONException {
        packet.put("characterId", character).put("outfitId", preferences.getString("outfit." + character, ""))
                .put("headId", wornHead());
    }

    void receive(JSONObject packet) {
        String type = packet.optString("type");
        JSONObject snapshot = packet.optJSONObject("snapshot");
        if (("ready".equals(type) || "wardrobeCatalog".equals(type)) && snapshot != null) {
            boolean opening = !ready;
            catalog.clear();
            names.clear();
            roleSelections.clear();
            characters.removeAllViews();
            JSONArray roles = packet.optJSONArray("wardrobeCharacters");
            for (int index = 0; roles != null && index < roles.length(); index++) {
                JSONObject role = roles.optJSONObject(index);
                if (role != null) names.put(role.optString("id"), role.optString("name"));
            }
            JSONArray outfitIds = packet.optJSONArray("outfits");
            for (int index = 0; outfitIds != null && index < outfitIds.length(); index++) {
                String outfit = outfitIds.optString(index);
                if (outfit.indexOf('-') > 0)
                    catalog.computeIfAbsent(characterOf(outfit), id -> new ArrayList<>()).add(outfit);
            }
            shown = snapshot.optString("outfitId");
            shownHead = snapshot.optString("headId");
            character = characterOf(shown);
            updateHeading();
            ready = true;
            for (String role : catalog.keySet()) addCharacter(role);
            renderOutfits(opening);
            actions.setVisibility(VISIBLE);
            rolePanel.setVisibility(VISIBLE);
            if (opening) HostMotion.content(rolePanel);
            updateSelection();
        } else if (!requestId.isEmpty() && requestId.equals(packet.optString("requestId"))) {
            if ("wardrobePhase".equals(type)) {
                phase = switch (packet.optString("phase")) {
                    case "entering" -> R.string.wardrobe_entering;
                    case "changing" -> R.string.wardrobe_trying;
                    case "exiting" -> R.string.wardrobe_exiting;
                    case "speaking" -> R.string.wardrobe_reveal;
                    default -> phase;
                };
                if (phase == R.string.wardrobe_entering && browsing) browse(false);
                showLoading.accept(0);
            } else if (("wardrobePreview".equals(type) || "wardrobeEquipped".equals(type)) && snapshot != null) {
                shown = snapshot.optString("outfitId");
                shownHead = snapshot.optString("headId");
                preferences.edit().putString("character", character).apply();
                requestId = "";
                showLoading.accept(0);
                outfitGrid.finishDownload();
                updateHeading();
                renderOutfits(false);
            } else if ("wardrobeError".equals(type)) {
                failed = true;
                if (snapshot != null) {
                    shown = snapshot.optString("outfitId");
                    shownHead = snapshot.optString("headId");
                }
                requestId = "";
                showLoading.accept(0);
                outfitGrid.finishDownload();
                character = characterOf(shown);
                updateHeading();
                renderOutfits(true);
            }
            updateSelection();
        }
    }

    private String characterName(String role) {
        var known = ModelContacts.find(role);
        return known != null ? known.name : names.getOrDefault(role, role.toUpperCase(java.util.Locale.ROOT));
    }

    private String characterOf(String outfit) {
        if (names.containsKey(outfit)) return outfit;
        int separator = outfit.indexOf('-');
        return separator < 0 ? outfit : outfit.substring(0, separator);
    }

    private void updateHeading() {
        name.setText(characterName(character));
    }

    private TextView tab(int title, Runnable action) {
        var item = actionLabel(title, action);
        item.setTextColor(new ColorStateList(new int[][] {{android.R.attr.state_selected}, {}},
                new int[] {INK, MUTED_INK}));
        item.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12);
        item.setPadding(dp(2), dp(4), dp(2), dp(4));
        return item;
    }

    private TextView actionLabel(int title, Runnable action) {
        var item = new GlassPress.TextButton(getContext());
        glass.text(item, 14, INK);
        item.setText(title);
        item.setGravity(Gravity.CENTER);
        item.setMinWidth(0);
        item.setMinimumWidth(0);
        item.setMinHeight(Math.max(dp(48), AppTheme.touchSize(getContext())));
        item.setAllCaps(false);
        item.setPadding(dp(8), dp(4), dp(8), dp(4));
        item.setBackgroundTintList(null);
        item.setStateListAnimator(null);
        item.setBackground(glass.controlDrawable(item, 0xdffff9f3));
        item.setOnClickListener(view -> action.run());
        if (glass.experimentalGlass()) GlassPress.attach(item);
        else HostMotion.press(item);
        return item;
    }

    private void browse(boolean open) {
        browsing = open;
        hanger.setSelected(open);
        backButton.setVisibility(open ? GONE : VISIBLE);
        zoomOut.setVisibility(open ? VISIBLE : GONE);
        sidePanel.setVisibility(open ? VISIBLE : GONE);
        if (open) HostMotion.page(sidePanel);
    }

    private void showSaved(boolean saved) {
        if (savedPage == saved) return;
        savedPage = saved;
        renderOutfits(true);
        requestLayout();
        HostMotion.content(outfitGrid);
    }

    private void showPart(boolean head) {
        if (this.head == head) return;
        this.head = head;
        renderOutfits(true);
        requestLayout();
        HostMotion.content(outfitGrid);
    }

    void back() {
        if (confirmation != null) confirmation.dismiss();
        else if (browsing) browse(false);
        else backFromLoading();
    }

    void backFromLoading() {
        if (ready && (dirty() || !requestId.isEmpty())) {
            confirm(R.string.wardrobe_discard_question, R.string.wardrobe_continue, R.string.wardrobe_discard, leave);
        } else leave.run();
    }

    private boolean dirty() {
        return characterOf(shown).equals(character) && (!shown.equals(wornOutfit()) || !shownHead.equals(wornHead()));
    }

    private JSONArray savedLooks() {
        try { return new JSONArray(preferences.getString("looks." + character, "[]")); }
        catch (JSONException invalid) { return new JSONArray(); }
    }

    private void saveLook() {
        if (!save.isEnabled()) return;
        var snapshot = new JSONObject();
        try { snapshot.put("outfitId", shown).put("headId", shownHead); }
        catch (JSONException error) { throw new IllegalStateException(error); }
        var looks = savedLooks().put(snapshot);
        boolean saved = preferences.edit().putString("looks." + character, looks.toString())
                .putString("outfit." + character, shown).putString("head." + character, shownHead)
                .putString("character", character).commit();
        packStatus = saved ? R.string.wardrobe_look_saved : R.string.wardrobe_look_save_failed;
        renderOutfits(false);
    }

    private void confirm(int title, int cancel, int accept, Runnable action) {
        if (confirmation != null) return;
        var dialog = new Dialog(getContext());
        var plate = glass.panel(26, 0xf3fff4e9);
        var body = column();
        body.setPadding(dp(18), dp(20), dp(18), dp(18));
        var question = label(getContext().getString(title), 18);
        question.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        body.addView(question, new LinearLayout.LayoutParams(-1, -2));
        var buttons = new LinearLayout(getContext());
        buttons.setClipChildren(false);
        buttons.addView(actionLabel(cancel, dialog::dismiss), new LinearLayout.LayoutParams(0, -2, 1));
        var right = new LinearLayout.LayoutParams(0, -2, 1);
        right.setMarginStart(dp(10));
        buttons.addView(actionLabel(accept, () -> {
            dialog.dismiss();
            action.run();
        }), right);
        var buttonRow = new LinearLayout.LayoutParams(-1, -2);
        buttonRow.topMargin = dp(16);
        body.addView(buttons, buttonRow);
        plate.addView(body);
        dialog.setContentView(plate);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(ignored -> confirmation = null);
        confirmation = dialog;
        var window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dialog.show();
        window.setLayout(Math.min(getWidth() - dp(24), dp(440)), -2);
        var attributes = window.getAttributes();
        attributes.y = dp(12);
        window.setAttributes(attributes);
        HostMotion.page(plate);
    }

    private void addCharacter(String role) {
        String display = characterName(role);
        int size = AppTheme.touchSize(getContext());
        var frame = target(display, () -> {
            if (role.equals(character) || !requestId.isEmpty() || importing) return;
            Runnable switchRole = () -> {
                character = role;
                updateHeading();
                choose(wornOutfit(), wornHead(), false);
                renderOutfits(true);
            };
            if (dirty()) confirm(R.string.wardrobe_discard_question, R.string.wardrobe_continue,
                    R.string.wardrobe_discard, switchRole);
            else switchRole.run();
        });
        frame.setTag(role);
        var portrait = new ImageView(getContext());
        var known = ModelContacts.find(role);
        if (known != null) portrait.setImageResource(known.portrait);
        else {
            Drawable preview = packPreview(role, catalog.get(role).get(0));
            if (preview != null) portrait.setImageDrawable(preview);
            else portrait.setImageResource(R.drawable.campus_chat_logo);
        }
        portrait.setScaleType(ImageView.ScaleType.CENTER_CROP);
        portrait.setBackground(round(Color.DKGRAY, dp(12)));
        portrait.setClipToOutline(true);
        int inset = dp(3);
        LayoutParams imageBox = new LayoutParams(-1, -1);
        imageBox.setMargins(inset, inset, inset, inset);
        frame.addView(portrait, imageBox);
        var ring = outline(dp(15));
        frame.addView(ring, new LayoutParams(-1, -1));
        roleSelections.put(frame, ring);
        var slot = new LinearLayout.LayoutParams(size, size);
        slot.setMarginEnd(dp(8));
        characters.addView(frame, slot);
        if (character.equals(role)) {
            characters.post(() -> ((HorizontalScrollView) characters.getParent())
                    .scrollTo(frame.getLeft() - dp(8), 0));
        }
    }

    private void renderOutfits(boolean fromTop) {
        presetsTab.setSelected(!savedPage);
        savedTab.setSelected(savedPage);
        parts.setVisibility(savedPage ? GONE : VISIBLE);
        bodyTab.setSelected(!head);
        headTab.setSelected(head);

        var installed = catalog.getOrDefault(character, List.of());
        var thumbnails = new LinkedHashMap<String, ManagedResources.Item>();
        for (var item : outfitGrid.previews(character)) {
            if (item.id().endsWith(head && !savedPage ? "_head" : "_body"))
                thumbnails.put(WardrobeOutfitGrid.outfitId(item), item);
        }
        var entries = new ArrayList<WardrobeOutfitGrid.Entry>();
        if (savedPage) {
            var saved = savedLooks();
            for (int index = 0; index < saved.length(); index++) {
                var look = saved.optJSONObject(index);
                String id = look == null ? saved.optString(index) : look.optString("outfitId");
                String title = getContext().getString(R.string.wardrobe_named_look, index + 1);
                boolean local = installed.contains(id);
                entries.add(new WardrobeOutfitGrid.Entry(id, title, thumbnails.get(id), local,
                        local ? null : outfitGrid.bodyModel(id)));
            }
        } else {
            if (!head) {
                for (String id : installed)
                    entries.add(new WardrobeOutfitGrid.Entry(id, outfitLabel(id), thumbnails.remove(id), true, null));
                for (var shared : outfitGrid.previews(ManagedResources.SHARED)) {
                    if (shared.id().endsWith("_body"))
                        thumbnails.putIfAbsent(WardrobeOutfitGrid.outfitId(shared), shared);
                }
            } else {
                entries.add(new WardrobeOutfitGrid.Entry(shown, getContext().getString(R.string.wardrobe_default_head),
                        thumbnails.remove(shown), true, null));
            }
            for (var row : thumbnails.entrySet()) {
                String id = row.getKey();
                entries.add(new WardrobeOutfitGrid.Entry(id, outfitLabel(id), row.getValue(), false,
                        head ? outfitGrid.headModel(id)
                                : character.equals(characterOf(id)) ? outfitGrid.bodyModel(id) : null));
            }
            for (var model : outfitGrid.localModels(character, head)) {
                String id = model.id().substring("mdl_chr_".length(), model.id().lastIndexOf('_'));
                if (thumbnails.containsKey(id) || (head ? shown.equals(id) : installed.contains(id))) continue;
                entries.add(new WardrobeOutfitGrid.Entry(id, outfitLabel(id), null, false, model));
            }
        }
        outfitGrid.show(entries, savedPage ? R.string.wardrobe_my_looks_empty : 0, fromTop);
        updateSelection();
    }
    private void activateLook(WardrobeOutfitGrid.Entry entry) {
        if (savedPage) {
            var looks = savedLooks();
            int index = outfitGrid.position(entry);
            var look = looks.optJSONObject(index);
            choose(entry.outfit(), look == null ? "" : look.optString("headId"), false, entry.model());
        } else if (head) {
            chooseHead(entry.model());
        } else {
            choose(entry.outfit(), null, true, entry.model());
        }
    }

    private void chooseHead(ManagedResources.Item model) {
        if (!ready || importing || !requestId.isEmpty()) return;
        String id = model == null ? "" : model.id();
        if (id.equals(shownHead)) return;
        requestLook("wardrobeHead", null, id, model);
    }

    private void choose(String outfit, String headId, boolean changeClothes) {
        choose(outfit, headId, changeClothes, null);
    }

    private void choose(String outfit, String headId, boolean changeClothes, ManagedResources.Item model) {
        if (!ready || importing || !requestId.isEmpty() || outfit.isEmpty()) return;
        if (outfit.equals(shown)) {
            if (headId != null) chooseHead(headId.isEmpty() ? null : outfitGrid.modelById(headId));
            return;
        }
        requestLook(changeClothes ? "wardrobeEquip" : "wardrobeOutfit", outfit, headId, model);
    }

    private void requestLook(String type, String outfit, String headId, ManagedResources.Item model) {
        failed = false;
        packStatus = 0;
        phase = R.string.wardrobe_loading;
        requestId = UUID.randomUUID().toString();
        String request = requestId;
        if (outfit != null && !characterOf(outfit).equals(characterOf(shown))) showLoading.accept(phase);
        Runnable equip = () -> {
            if (!request.equals(requestId) || !isAttachedToWindow()) return;
            try {
                send.accept(command(type).put("outfitId", outfit).put("headId", headId).put("requestId", request));
            } catch (JSONException error) {
                throw new IllegalStateException(error);
            }
        };
        if (model == null) equip.run();
        else {
            ManagedResources.Item defaultHead = null;
            if (outfit != null && (headId == null ? shownHead.isEmpty() : headId.isEmpty())) {
                defaultHead = outfitGrid.headModel(outfit);
                if (defaultHead == null)
                    defaultHead = outfitGrid.headModel(characterOf(outfit) + "-base-0000");
            }
            outfitGrid.downloadModel(model, defaultHead, equip, () -> {
                if (!request.equals(requestId)) return;
                requestId = "";
                showLoading.accept(0);
                packStatus = R.string.resources_download_failed;
                outfitGrid.finishDownload();
                updateSelection();
            });
        }
        updateSelection();
    }

    private String wornOutfit() {
        List<String> options = catalog.getOrDefault(character, List.of());
        String stored = preferences.getString("outfit." + character, "");
        return options.contains(stored) || options.isEmpty() || outfitGrid.available(outfitGrid.bodyModel(stored))
                ? stored : options.get(0);
    }

    private String wornHead() { return preferences.getString("head." + character, ""); }

    private void updateSelection() {
        boolean pending = !requestId.isEmpty();
        markSelection(roleSelections, characterOf(shown), !pending && !importing);
        String selection = head && !savedPage && !shownHead.isEmpty()
                ? shownHead.substring("mdl_chr_".length(), shownHead.length() - "_hair".length()) : shown;
        outfitGrid.showWorn(selection, ready && !pending && !importing);
        int message = !ready ? 0 : pending ? phase
                : failed ? R.string.wardrobe_outfit_unavailable : packStatus;
        statusPlate.setVisibility(message != 0 ? VISIBLE : GONE);
        if (message != 0) status.setText(message);
        hanger.setEnabled(ready);
        reset.setEnabled(ready && !pending && !importing && dirty());
        save.setEnabled(ready && !pending && !importing);
        importPack.setEnabled(ready && !pending && !importing);
        reset.setAlpha(reset.isEnabled() ? 1f : .45f);
        save.setAlpha(save.isEnabled() ? 1f : .45f);
    }

    private static void markSelection(Map<View, View> tiles, String selected, boolean enabled) {
        for (var item : tiles.entrySet()) {
            boolean active = selected.equals(item.getKey().getTag());
            item.getKey().setSelected(active);
            item.getKey().setEnabled(enabled);
            item.getValue().setVisibility(active ? VISIBLE : INVISIBLE);
        }
    }

    private Drawable packPreview(String role, String outfit) {
        File path = WardrobePacks.preview(getContext(), role, outfit);
        return path.isFile() ? Drawable.createFromPath(path.getAbsolutePath()) : null;
    }

    void setPackStatus(boolean busy, int message) {
        importing = busy;
        packStatus = message;
        failed = false;
        showLoading.accept(busy ? message : 0);
        updateSelection();
    }

    @Override protected void onMeasure(int width, int height) {
        super.onMeasure(width, height);
        if (!browsing) return;
        var slot = (LayoutParams) sidePanel.getLayoutParams();
        int safeWidth = getMeasuredWidth() - getPaddingLeft() - getPaddingRight();
        slot.width = Math.min(dp(260), Math.round(safeWidth * .46f));
        slot.topMargin = header.getMeasuredHeight() + dp(20);
        slot.bottomMargin = footer.getMeasuredHeight() + dp(24);
        slot.rightMargin = dp(PANEL_INSET);
        measureChildWithMargins(sidePanel, width, 0, height, 0);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (!ready || getHeight() == 0 || getWidth() == 0) return;
        // Reserve stable space for the controls even when the status chip appears.
        float visibleBottom = (float)(getPaddingBottom() + dp(24) + actions.getHeight()) / getHeight();
        float visibleTop = (float)(getHeight() - header.getBottom() - dp(10)) / getHeight();
        float visibleLeft = (float) getPaddingLeft() / getWidth();
        float visibleRight = (float) (browsing ? sidePanel.getLeft() - dp(10) : getWidth() - getPaddingRight())
                / getWidth();
        boolean headFocus = browsing && !savedPage && head;
        if (lastBrowsing == browsing && lastHeadFocus == headFocus
                && Math.abs(lastBottom - visibleBottom) < .005f && Math.abs(lastTop - visibleTop) < .005f
                && Math.abs(lastLeft - visibleLeft) < .005f && Math.abs(lastRight - visibleRight) < .005f) return;
        lastBrowsing = browsing;
        lastHeadFocus = headFocus;
        lastBottom = visibleBottom;
        lastTop = visibleTop;
        lastLeft = visibleLeft;
        lastRight = visibleRight;
        try {
            send.accept(command("wardrobeFrame").put("browsing", browsing).put("headFocus", headFocus)
                    .put("viewBottom", visibleBottom).put("viewTop", visibleTop)
                    .put("viewLeft", visibleLeft).put("viewRight", visibleRight));
        } catch (JSONException error) {
            throw new IllegalStateException(error);
        }
    }

    private String outfitLabel(String id) {
        String[] parts = id.split("-");
        int type = switch (parts[1]) {
            case "casl" -> R.string.wardrobe_casual;
            case "schl" -> R.string.wardrobe_uniform;
            case "trng" -> R.string.wardrobe_training;
            case "spcs" -> R.string.wardrobe_special;
            default -> R.string.wardrobe_style;
        };
        if (type == R.string.wardrobe_style) return getContext().getString(type, parts[2]);
        String label = getContext().getString(type);
        return parts[2].equals("0000") ? label : label + " · " + parts[2];
    }

    private static JSONObject command(String type) {
        try { return new JSONObject().put("version", 1).put("type", type); }
        catch (JSONException error) { throw new IllegalStateException(error); }
    }

    private FrameLayout target(String description, Runnable action) {
        var button = new FrameLayout(getContext()) {
            @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }
        };
        button.setContentDescription(description);
        button.setFocusable(true);
        button.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private View outline(float radius) {
        var view = new View(getContext());
        var edge = round(Color.TRANSPARENT, radius);
        edge.setStroke(1, SELECTED_EDGE);
        view.setBackground(edge);
        return view;
    }

    private static GradientDrawable round(int color, float radius) {
        var shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius);
        return shape;
    }

    private LinearLayout addStrip(LinearLayout parent) {
        var strip = new HorizontalScrollView(getContext());
        strip.setHorizontalScrollBarEnabled(false);
        strip.setFillViewport(true);
        var row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        strip.addView(row, new FrameLayout.LayoutParams(-2, -2));
        parent.addView(strip, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private LinearLayout column() {
        var layout = new LinearLayout(getContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(String text, float size) {
        var value = new TextView(getContext());
        glass.text(value, size, INK);
        value.setGravity(Gravity.CENTER);
        value.setText(text);
        return value;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
