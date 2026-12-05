package com.campusshowcase.host;

import android.app.Activity;
import android.app.Dialog;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.InputType;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

final class CharacterCardFlow extends FrameLayout implements CharacterCardGallery.Actions {
    static final int PICK_CARD = 124, PICK_COVER = 125, SAVE_EXPORT = 126;
    private static final String CARDS = "/v1/character-cards";
    private static final int INK = 0xff193731, MUTED = 0xff365852;
    private static final int JSON_RESPONSE_LIMIT = CharacterCardFile.JSON_LIMIT + 64 * 1024;
    private static final String JSON = "application/json", PNG = "image/png";
    private static final String EXPORT_FOLDER = "次元通信";
    static final java.util.concurrent.ExecutorService IO = Executors.newFixedThreadPool(3);

    private final Activity activity;
    private final GlassUi glass;
    private final B6Client client;
    private final Runnable back, changed;
    private final Consumer<JSONObject> resume;
    private final Consumer<String> profile;
    private final Consumer<ChatTimeline.Row> media;
    private final Function<String, JSONObject> branchFor;
    private final ArrayDeque<View> history = new ArrayDeque<>();
    private final LruCache<String, Bitmap> thumbnails = new LruCache<>(32);
    private final java.util.HashMap<String, List<Consumer<Bitmap>>> loadingCovers = new java.util.HashMap<>();
    private final List<CharacterCardGallery.Card> cards = new ArrayList<>();
    private CharacterCardGallery gallery;
    private Page worldList;
    private final WorldBooks worldBooks;
    private Draft pickingCover;
    private CardExport pendingExport;
    private Dialog modal;
    private boolean busy;

    private record CardExport(File file, String title, String mime, int count) {}

    private static final class Draft {
        final CharacterCardGallery.Card item;
        final JSONObject info, preview;
        final CharacterCardFile file;
        Bitmap thumbnail;

        Draft(CharacterCardGallery.Card item, JSONObject info, CharacterCardFile file,
              Bitmap thumbnail, JSONObject preview) {
            this.item = item;
            this.info = info;
            this.file = file;
            this.thumbnail = thumbnail;
            this.preview = preview;
        }
        JSONObject data() { return file.document.optJSONObject("data"); }
        boolean saved() { return item != null && item.builtIn() == null; }
        String instance() { return item == null ? "" : item.instance(); }
    }

    CharacterCardFlow(Activity activity, GlassUi glass, B6Client client, boolean worldBooks,
                      Runnable back, Runnable changed, Function<String, JSONObject> branchFor,
                      Consumer<JSONObject> resume, Consumer<String> profile, Consumer<ChatTimeline.Row> media, String scope) {
        super(activity);
        this.activity = activity;
        this.glass = glass;
        this.client = client;
        this.back = back;
        this.changed = changed;
        this.branchFor = branchFor;
        this.resume = resume;
        this.profile = profile;
        this.media = media;
        this.worldBooks = worldBooks ? new WorldBooks(activity, scope) : null;
        setBackgroundColor(glass.dark ? 0xdc11151e : 0xe8e6efed);
        if (worldBooks) {
            worldList = new Page(getContext().getString(R.string.shell_world_books));
            addView(worldList, new LayoutParams(-1, -1));
            showWorldList();
        } else {
            gallery = new CharacterCardGallery(activity, glass, back, this);
            gallery.showCards(cards);
            if (client != null) gallery.startInitialLoad();
            addView(gallery, new LayoutParams(-1, -1));
        }
        if (client != null || !worldBooks) post(this::refresh);
    }

    boolean backWithinPage() {
        if (busy) return gallery == null || !gallery.initialLoadPending();
        if (modal != null) {
            modal.dismiss();
            return true;
        }
        View open = getChildAt(0);
        if (open instanceof MemoryTreePage tree && tree.backWithinPage()) return true;
        if (open instanceof Page page && !page.commit()) return true;
        if (!history.isEmpty()) {
            replace(history.pop());
            return true;
        }
        return gallery != null && gallery.backWithinPage();
    }

    private void replace(View view) {
        var keyboard = activity.getSystemService(InputMethodManager.class);
        keyboard.hideSoftInputFromWindow(getWindowToken(), 0);
        removeAllViews();
        addView(view, new LayoutParams(-1, -1));
        HostMotion.page(view);
    }

    private void push(View view) {
        history.push(getChildAt(0));
        replace(view);
    }

    private JSONObject request(String method, String path, byte[] input, String type) throws Exception {
        return CharacterCardFile.object(client.request(path, method, input, type, JSON, JSON_RESPONSE_LIMIT));
    }

    private <T> void run(String status, Callable<T> work, Consumer<T> success) {
        if (busy) return;
        if (client == null) {
            report(getContext().getString(R.string.shell_card_connect_service));
            return;
        }
        busy = true;
        report(status);
        IO.execute(() -> {
            try {
                T result = work.call();
                activity.runOnUiThread(() -> {
                    busy = false;
                    if (!isAttachedToWindow()) return;
                    report("");
                    success.accept(result);
                });
            } catch (Exception e) {
                activity.runOnUiThread(() -> {
                    busy = false;
                    if (isAttachedToWindow()) report(problem(e));
                });
            }
        });
    }

    private void report(String message) {
        View page = getChildAt(0);
        if (page instanceof Page form) form.status(message);
        if (page == gallery && gallery != null && (!busy || !gallery.initialLoadPending())) {
            gallery.status(message);
            if (!busy) gallery.finishInitialLoad();
        }
    }

    private void refresh() { refresh(""); }

    static List<CharacterCardGallery.Card> readOwnedCards(B6Client client) throws Exception {
        var loaded = new ArrayList<CharacterCardGallery.Card>();
        int offset = 0;
        do {
            JSONObject page = client.json(CARDS + "?limit=100&offset=" + offset, null);
            JSONArray items = page.getJSONArray("items");
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                loaded.add(new CharacterCardGallery.Card(item.getString("id"), item.getString("name"),
                        item.getString("instance_id"), item.optBoolean("has_cover"), null));
            }
            offset = page.optInt("next_offset", -1);
        } while (offset >= 0);
        return loaded;
    }

    private void refresh(String summary) {
        run(getContext().getString(R.string.shell_card_loading), () -> readOwnedCards(client), loaded -> {
            cards.clear();
            cards.addAll(loaded);
            if (gallery != null) gallery.showCards(cards);
            if (worldList != null) showWorldList();
            if (!summary.isEmpty()) report(summary);
        });
    }

    @Override public void add() {
        if (busy) return;
        choices(getContext().getString(R.string.shell_card_add), "", box -> {
            choice(box, "plus", getContext().getString(R.string.shell_card_new), getContext().getString(R.string.shell_card_new_hint), this::newCard);
            choice(box, "document", getContext().getString(R.string.shell_card_import), getContext().getString(R.string.shell_card_import_hint), () -> pick(PICK_CARD));
        });
    }

    private void newCard() {
        try {
            var data = new JSONObject().put("name", "").put("character_version", "1.0");
            editor(new Draft(null, new JSONObject(), new CharacterCardFile(CharacterCardFile.empty(data), null),
                    null, null));
        } catch (Exception e) { report(problem(e)); }
    }

    private void pick(int request) {
        var picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType(request == PICK_COVER ? PNG : "*/*");
        if (request == PICK_CARD) picker.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {PNG, JSON, "text/plain", "application/octet-stream"});
        try { activity.startActivityForResult(picker, request); }
        catch (android.content.ActivityNotFoundException e) { report(getContext().getString(R.string.shell_file_picker_unavailable)); }
    }

    void picked(int request, Uri uri) {
        if (request == SAVE_EXPORT) {
            writeExport(uri);
            return;
        }
        Draft target = pickingCover;
        pickingCover = null;
        if (uri == null) return;
        if (request == PICK_CARD) {
            run(getContext().getString(R.string.shell_card_importing), () -> {
                byte[] input = read(uri);
                JSONObject preview = request("POST", CARDS + "/import/preview", input, contentType(input));
                CharacterCardFile file = CharacterCardFile.parse(input);
                return new Draft(null, new JSONObject(), file,
                        file.cover == null ? null : CharacterCardFile.thumbnail(file.cover, 480), preview);
            }, this::editor);
        } else if (target != null && getChildAt(0) instanceof Page page) {
            run(getContext().getString(R.string.shell_card_cover_loading), () -> {
                byte[] cover = CharacterCardFile.cover(read(uri));
                Bitmap image = CharacterCardFile.thumbnail(cover, 480);
                if (image == null) throw new IOException("无法读取 PNG 图片");
                return new Draft(target.item, target.info, new CharacterCardFile(target.file.document, cover),
                        image, target.preview);
            }, draft -> {
                target.file.cover = draft.file.cover;
                target.thumbnail = draft.thumbnail;
                coverImage((ImageView) page.findViewWithTag("card-cover"), draft.thumbnail);
                page.status(getContext().getString(R.string.shell_card_cover_pending));
            });
        }
    }

    private byte[] read(Uri uri) throws Exception {
        try (var file = activity.getContentResolver().openInputStream(uri)) {
            if (file == null) throw new IOException("无法读取选择的文件");
            return CharacterCardFile.read(file, CharacterCardFile.FILE_LIMIT);
        }
    }

    @Override public void open(CharacterCardGallery.Card card) {
        loadCard(card, this::editor);
    }

    private void loadCard(CharacterCardGallery.Card card, Consumer<Draft> ready) {
        run(getContext().getString(R.string.shell_card_reading_profile), () -> card.builtIn() == null ? savedDraft(card) : builtInDraft(card), ready);
    }

    private Draft savedDraft(CharacterCardGallery.Card item) throws Exception {
        JSONObject info = client.json(CARDS + "/" + item.id(), null);
        return new Draft(item, info, new CharacterCardFile(info.getJSONObject("card"), null),
                null, null);
    }

    private Draft builtInDraft(CharacterCardGallery.Card item) throws Exception {
        return builtInDraft(item, client.json("/v1/characters", null).getJSONArray("items"));
    }

    private Draft builtInDraft(CharacterCardGallery.Card item, JSONArray catalog) throws Exception {
        JSONObject data = new JSONObject().put("name", item.name()).put("character_version", "1.0");
        for (int i = 0; i < catalog.length(); i++) {
            JSONObject entry = catalog.getJSONObject(i);
            if (!item.instance().equals(entry.optString("id"))) continue;
            JSONObject persona = entry.optJSONObject("persona_config");
            if (persona != null && client instanceof PhoneClient) {
                data = new JSONObject(persona.toString());
                data.put("name", item.name());
            } else if (persona != null) {
                for (String key : new String[]{"nickname", "description", "personality", "scenario", "first_mes",
                        "mes_example", "system_prompt", "post_history_instructions", "character_book"}) {
                    if (persona.has(key)) data.put(key, persona.get(key));
                }
            }
            data.put("character_version", entry.optString("persona_version", "1.0"));
            JSONObject voices = entry.optJSONObject("voice_profiles");
            if (voices != null && voices.length() > 0) CharacterVoicePage.writeProfiles(data, voices);
            break;
        }
        return new Draft(item, new JSONObject(), new CharacterCardFile(CharacterCardFile.empty(data), null),
                null, null);
    }

    private byte[] builtInCover(CharacterCardGallery.Card item) throws IOException {
        var bitmap = android.graphics.BitmapFactory.decodeResource(getResources(), ModelContacts.cover(item.instance()));
        if (bitmap == null) throw new IOException("无法读取内置封面");
        try {
            var bytes = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)) throw new IOException("无法读取内置封面");
            return bytes.toByteArray();
        } finally { bitmap.recycle(); }
    }

    @Override public void cover(CharacterCardGallery.Card card, Consumer<Bitmap> display) {
        Bitmap cached = thumbnails.get(card.id());
        if (cached != null) { display.accept(cached); return; }
        if (client == null) return;
        var waiting = loadingCovers.get(card.id());
        if (waiting != null) {
            waiting.add(display);
            return;
        }
        var listeners = new ArrayList<Consumer<Bitmap>>();
        listeners.add(display);
        loadingCovers.put(card.id(), listeners);
        IO.execute(() -> {
            Bitmap bitmap = null;
            try {
                bitmap = readThumbnail(client, card.id(), 400);
            } catch (Exception ignored) { }
            Bitmap ready = bitmap;
            activity.runOnUiThread(() -> {
                loadingCovers.remove(card.id());
                if (ready == null || !isAttachedToWindow()) return;
                thumbnails.put(card.id(), ready);
                for (var listener : listeners) listener.accept(ready);
            });
        });
    }

    static Bitmap readThumbnail(B6Client client, String cardId, int size) throws Exception {
        byte[] bytes = client.request(CARDS + "/" + cardId + "/cover", "GET", null,
                null, PNG, CharacterCardFile.FILE_LIMIT);
        return CharacterCardFile.thumbnail(bytes, size);
    }

    private void editor(Draft draft) {
        String title = draft.saved() || draft.item != null ? getContext().getString(R.string.shell_card_edit) : getContext().getString(R.string.shell_card_new);
        var page = new Page(title);
        var data = draft.data();
        var name = page.line(draftName(data), 24, true);
        if (draft.item != null && draft.item.builtIn() != null) page.note(getContext().getString(R.string.shell_card_builtin_edit_hint));
        if (draft.preview != null) {
            JSONObject info = draft.preview;
            page.note(getContext().getString(R.string.shell_card_import_summary,
                    info.optString("source_format").toUpperCase(java.util.Locale.ROOT), info.optInt("lorebook_entries")));
            if (info.optInt("duplicate_templates") > 0) page.note(getContext().getString(R.string.shell_card_import_duplicate));
            if (info.optBoolean("has_memory_extension")) page.note(getContext().getString(R.string.shell_card_import_memory_notice));
            JSONArray warnings = info.optJSONArray("warnings");
            if (warnings != null) for (int i = 0; i < warnings.length(); i++) {
                switch (warnings.optString(i)) {
                    case "different_ccv3_version" -> page.note(getContext().getString(R.string.shell_card_import_version));
                    case "lorebook_advanced_rules_inactive" -> page.note(getContext().getString(R.string.shell_card_import_rules));
                }
            }
        }
        page.row("photo", getContext().getString(R.string.shell_card_assets), getContext().getString(R.string.shell_card_assets_hint), () -> resources(draft));
        page.row("user", getContext().getString(R.string.shell_card_definition), getContext().getString(R.string.shell_card_definition_hint), () -> {
            Page fields = new Page(getContext().getString(R.string.shell_card_definition));
            fields.field(data, "name", getContext().getString(R.string.shell_card_character_name), false);
            fields.field(data, "nickname", getContext().getString(R.string.shell_nickname), false);
            fields.field(data, "description", getContext().getString(R.string.shell_card_bio), true);
            fields.field(data, "creator", getContext().getString(R.string.shell_card_creator), false);
            fields.field(data, "character_version", getContext().getString(R.string.shell_card_version), false);
            fields.lines(data, "tags", getContext().getString(R.string.shell_card_tags));
            fields.field(data, "creator_notes", getContext().getString(R.string.shell_card_creator_notes), true);
            JSONObject localized = data.optJSONObject("creator_notes_multilingual");
            if (localized != null) localized.keys().forEachRemaining(locale ->
                    fields.field(localized, locale, getContext().getString(R.string.shell_card_creator_notes) + " · " + locale, true));
            fields.lines(data, "source", getContext().getString(R.string.shell_card_sources));
            fields.onCommit = () -> name.setText(draftName(data));
            push(fields);
        });
        page.row("chat", getContext().getString(R.string.shell_card_persona_greetings), getContext().getString(R.string.shell_card_persona_hint), () -> {
            Page fields = new Page(getContext().getString(R.string.shell_card_persona_greetings));
            fields.field(data, "personality", getContext().getString(R.string.shell_card_personality), true);
            fields.field(data, "scenario", getContext().getString(R.string.shell_card_scenario), true);
            fields.field(data, "first_mes", getContext().getString(R.string.shell_card_greeting), true);
            fields.multiple(data, "alternate_greetings", getContext().getString(R.string.shell_card_alt_greetings));
            fields.multiple(data, "group_only_greetings", getContext().getString(R.string.shell_card_group_greetings));
            fields.field(data, "mes_example", getContext().getString(R.string.shell_card_examples), true);
            fields.field(data, "system_prompt", getContext().getString(R.string.shell_card_system_prompt), true);
            fields.field(data, "post_history_instructions", getContext().getString(R.string.shell_card_post_history), true);
            fields.row("chat", getContext().getString(R.string.shell_attention_title), getContext().getString(R.string.shell_card_attention_hint), () -> {
                if (!fields.commit()) return;
                push(new AttentionPage(activity, glass, back, DialogueAttention.card(data), config -> {
                    JSONObject extension = DialogueAttention.extension(data);
                    extension.put("attention", config.json(false));
                    DialogueAttention.writeExtension(data, extension);
                    back.run();
                }));
            });
            push(fields);
        });
        page.spacer();
        page.row("memoryTree", getContext().getString(R.string.shell_memory_tree), getContext().getString(R.string.shell_card_tree_hint), () -> showMemory(draft));
        if (!draft.instance().isEmpty())
            page.row("chart", getContext().getString(R.string.state_ui_title), "", () -> profile.accept(draft.instance()));
        page.row("people", getContext().getString(R.string.shell_card_relationships), getContext().getString(R.string.shell_card_relationships_hint), () -> relationships(draft));
        page.spacer();
        page.row("replayVoice", getContext().getString(R.string.shell_voice_settings), getContext().getString(R.string.shell_card_voice_hint), () -> voice(draft));
        JSONObject attachedBook = data.optJSONObject("character_book");
        if (draft.preview != null && attachedBook != null)
            page.row("document", getContext().getString(R.string.shell_card_view_world_book), getContext().getString(R.string.shell_card_view_world_book_hint), () -> previewWorldBook(attachedBook));
        if (draft.saved()) {
            page.row("document", getContext().getString(R.string.shell_card_info), getContext().getString(R.string.shell_card_info_hint), () -> metadata(draft));
        }
        page.button(draft.item != null && !draft.saved() ? getContext().getString(R.string.shell_card_save_new) : getContext().getString(R.string.shell_card_save), () -> save(draft));
        push(page);
    }

    private String draftName(JSONObject data) {
        String name = data.optString("name");
        return name.trim().isEmpty() ? getContext().getString(R.string.shell_card_unnamed) : name;
    }

    private void resources(Draft draft) {
        var page = new Page(getContext().getString(R.string.shell_card_assets));
        var image = new ImageView(activity);
        image.setTag("card-cover");
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription(getContext().getString(R.string.shell_card_cover));
        page.body.addView(image, -1, dp(176));
        if (draft.thumbnail != null) coverImage(image, draft.thumbnail);
        else if (draft.item != null && draft.item.builtIn() != null) image.setImageResource(ModelContacts.cover(draft.item.instance()));
        else if (draft.item != null && draft.item.hasCover()) cover(draft.item, bitmap -> coverImage(image, bitmap));
        page.row("photo", getContext().getString(R.string.shell_card_choose_cover), getContext().getString(R.string.shell_card_png_image), () -> { pickingCover = draft; pick(PICK_COVER); });
        String modelTitle = getContext().getString(R.string.shell_card_model);
        String unbound = getContext().getString(R.string.shell_card_model_unbound);
        if (draft.item == null || draft.item.builtIn() == null) {
            var currentModel = page.line("", 13, false);
            Runnable refreshModel = () -> {
                String modelId = ModelContacts.modelIdFor(draft.data(),
                        draft.info == null ? "" : draft.info.optString("model_id"));
                var model = ModelContacts.find(modelId);
                currentModel.setText(getContext().getString(R.string.shell_card_model_current, model == null ? unbound : model.name));
            };
            refreshModel.run();
            page.row("video", modelTitle, getContext().getString(R.string.shell_card_model_hint),
                    () -> selectModel(draft, modelTitle, unbound, refreshModel));
        }
        JSONArray assets = draft.data().optJSONArray("assets");
        if (assets != null && assets.length() > 0) {
            page.line(getContext().getString(R.string.shell_card_asset_refs), 16, true);
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset != null) page.note(asset.optString("name") + " · " + asset.optString("type") + "\n" + asset.optString("uri"));
            }
        }
        push(page);
    }

    private void selectModel(Draft draft, String title, String unbound, Runnable refresh) {
        var picker = new Page(title);
        picker.row("user", unbound, "", () -> applyModel(draft, "", refresh));
        for (var model : ModelContacts.ALL)
            picker.row("video", model.name, "", () -> applyModel(draft, model.id, refresh));
        var robin = ModelContacts.ROBIN;
        picker.row("video", robin.name, "", () -> applyModel(draft, robin.id, refresh));
        push(picker);
    }

    private void applyModel(Draft draft, String model, Runnable refresh) {
        try {
            JSONObject extension = DialogueAttention.extension(draft.data());
            extension.remove("modelId");
            extension.put("model_id", model);
            DialogueAttention.writeExtension(draft.data(), extension);
            refresh.run();
            back.run();
        } catch (Exception error) {
            report(error.getMessage());
        }
    }

    private void coverImage(ImageView image, Bitmap bitmap) {
        if (image != null) image.setImageBitmap(bitmap);
    }

    private void showMemory(Draft draft) {
        if (draft.instance().isEmpty()) {
            var page = new Page(getContext().getString(R.string.shell_memory_tree));
            page.note(getContext().getString(R.string.shell_card_save_before_tree));
            push(page);
            return;
        }
        String branch = activeBranch(draft);
        push(new MemoryTreePage(activity, glass, client, draft.instance(), draft.data().optString("name"),
                branch, back, resume, media));
    }

    private String activeBranch(Draft draft) {
        JSONObject branch = branchFor.apply(draft.instance());
        return branch == null ? "" : branch.optString("id");
    }

    private void relationships(Draft draft) {
        var page = new Page(getContext().getString(R.string.shell_card_relationships));
        push(page);
        if (draft.instance().isEmpty()) {
            page.note(getContext().getString(R.string.shell_card_save_before_relationships));
            return;
        }
        String path = "/v1/memory-trees/" + draft.instance();
        run(getContext().getString(R.string.shell_card_relationship_loading), () -> client.json(path, null).getJSONArray("nodes"), nodes -> {
            var heads = new LinkedHashMap<String, JSONObject>();
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject node = nodes.optJSONObject(i);
                if (node == null) continue;
                String state = node.optString("status");
                if (!state.equals("GENERATING") && !state.equals("GENERATION_FAILED"))
                    heads.put(node.optString("branch_id"), node);
            }
            if (heads.isEmpty()) page.note(getContext().getString(R.string.shell_card_no_branch_relationship));
            for (JSONObject node : heads.values()) {
                page.row("people", node.optString("branch_name"), node.optString("title"),
                        () -> run(getContext().getString(R.string.shell_card_loading_changes), () -> client.json(path + "/nodes/" + node.optString("id"), null), detail -> {
                            var relationship = new Page(getContext().getString(R.string.shell_relationship_changes));
                            relationship.line(detail.optString("branch_name"), 18, true);
                            Object value = detail.opt("relationship_changes");
                            if (value == null || value == JSONObject.NULL || value.toString().trim().isEmpty()
                                    || value.toString().equals("[]") || value.toString().equals("{}"))
                                relationship.note(getContext().getString(R.string.shell_card_no_node_relationship));
                            else if (value instanceof JSONArray rows) {
                                for (int i = 0; i < rows.length(); i++) relationship.note(rows.optString(i));
                            } else relationship.note(value.toString());
                            push(relationship);
                        }));
            }
        });
    }

    private void voice(Draft draft) {
        JSONObject data = draft.data();
        boolean builtIn = draft.item != null && draft.item.builtIn() != null;
        push(new CharacterVoicePage(activity, glass, client, draft.instance(), draftName(data),
                data, back, builtIn ? null : (provider, voice) -> {
                    JSONObject profiles = CharacterVoicePage.profiles(data.optJSONObject("extensions"));
                    if (voice.isEmpty()) profiles.remove(provider);
                    else profiles.put(provider, voice);
                    CharacterVoicePage.writeProfiles(data, profiles);
                    back.run();
                }));
    }

    private void metadata(Draft draft) {
        var page = new Page(getContext().getString(R.string.shell_card_info));
        page.note(getContext().getString(R.string.shell_card_version_format, draft.data().optString("character_version", "1.0")));
        page.note(getContext().getString(R.string.shell_created_at_format, draft.info.optString("created_at")));
        page.note(getContext().getString(R.string.shell_updated_at_format, draft.info.optString("updated_at")));
        push(page);
    }

    private JSONObject ensureObject(JSONObject object, String key) throws Exception {
        JSONObject existing = object.optJSONObject(key);
        if (existing != null) return existing;
        JSONObject created = new JSONObject();
        object.put(key, created);
        return created;
    }

    private void save(Draft draft) {
        if (draft.data().optString("name").trim().isEmpty()) {
            report(getContext().getString(R.string.shell_card_name_required));
            return;
        }
        run(getContext().getString(R.string.shell_saving), () -> saveCard(draft), result -> {
            if (draft.saved()) thumbnails.remove(draft.item.id());
            changed.run();
            View root = history.getLast();
            history.clear();
            replace(root);
            refresh(getContext().getString(R.string.shell_saved));
        });
    }

    private JSONObject saveCard(Draft draft) throws Exception {
        if (draft.item != null && draft.item.builtIn() != null && draft.file.cover == null)
            draft.file.cover = builtInCover(draft.item);
        byte[] payload = draft.file.payload();
        String path = draft.saved() ? CARDS + "/" + draft.item.id()
                + "?expected_revision=" + draft.info.getInt("revision") : CARDS + "/import/confirm?template_only=true";
        return request(draft.saved() ? "PATCH" : "POST", path, payload, contentType(payload));
    }

    @Override public void copy(List<CharacterCardGallery.Card> selected) {
        batch(selected, false);
    }

    @Override public void export(List<CharacterCardGallery.Card> selected) {
        if (busy || selected.isEmpty()) return;
        boolean allHaveCover = selected.stream().allMatch(CharacterCardGallery.Card::hasCover);
        String description = selected.size() == 1 ? getContext().getString(R.string.shell_card_export_one_hint) : getContext().getString(R.string.shell_card_export_zip_hint, selected.size());
        choices(getContext().getString(R.string.shell_card_export), description, box -> {
            if (allHaveCover) {
                choice(box, "photo", getContext().getString(R.string.shell_card_png), getContext().getString(R.string.shell_card_png_hint), () -> prepareExport(selected, true));
            }
            choice(box, "document", getContext().getString(R.string.shell_card_json), getContext().getString(R.string.shell_card_json_hint), () -> prepareExport(selected, false));
            if (!allHaveCover) {
                var hint = new TextView(activity);
                glass.text(hint, 13, MUTED);
                hint.setText(getContext().getString(R.string.shell_card_png_needs_cover));
                hint.setPadding(dp(8), dp(4), dp(8), 0);
                box.addView(hint);
            }
        });
    }

    private void prepareExport(List<CharacterCardGallery.Card> selected, boolean png) {
        if (Build.VERSION.SDK_INT >= 29) {
            run(getContext().getString(R.string.shell_card_exporting), () -> {
                CardExport ready = buildExport(selected, png);
                try { return saveToDownloads(ready); }
                finally { ready.file.delete(); }
            }, size -> report(getContext().getString(R.string.shell_card_exported_downloads, selected.size(), size, EXPORT_FOLDER)));
            return;
        }
        run(getContext().getString(R.string.shell_card_export_preparing), () -> buildExport(selected, png), ready -> {
            discardExport();
            pendingExport = ready;
            String size = android.text.format.Formatter.formatFileSize(activity, ready.file.length());
            report(getContext().getString(R.string.shell_card_export_file, size));
            var picker = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    .setType(ready.mime).putExtra(Intent.EXTRA_TITLE, ready.title);
            try {
                activity.startActivityForResult(picker, SAVE_EXPORT);
            } catch (android.content.ActivityNotFoundException e) {
                discardExport();
                report(getContext().getString(R.string.shell_file_saver_unavailable));
            }
        });
    }

    @android.annotation.TargetApi(29)
    private String saveToDownloads(CardExport ready) throws IOException {
        var resolver = activity.getContentResolver();
        var properties = new ContentValues();
        properties.put(MediaStore.Downloads.DISPLAY_NAME, ready.title);
        properties.put(MediaStore.Downloads.MIME_TYPE, ready.mime);
        properties.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + EXPORT_FOLDER);
        properties.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, properties);
        if (uri == null) throw new IOException("无法创建导出文件");
        try {
            copyExport(ready.file, uri);
            properties.clear();
            properties.put(MediaStore.Downloads.IS_PENDING, 0);
            if (resolver.update(uri, properties, null, null) != 1) throw new IOException("无法完成导出");
            return android.text.format.Formatter.formatFileSize(activity, ready.file.length());
        } catch (IOException | RuntimeException e) {
            resolver.delete(uri, null, null);
            throw new IOException("无法保存到下载目录", e);
        }
    }

    private CardExport buildExport(List<CharacterCardGallery.Card> selected, boolean png) throws Exception {
        String extension = png ? "png" : "json";
        String mime = png ? PNG : JSON;
        JSONArray catalog = selected.stream().anyMatch(card -> card.builtIn() != null)
                ? client.json("/v1/characters", null).getJSONArray("items") : null;
        File temporary = File.createTempFile("character-export-", ".tmp", activity.getCacheDir());
        try {
            if (selected.size() == 1) {
                var card = selected.get(0);
                try (var output = new FileOutputStream(temporary)) {
                    output.write(exportCard(card, catalog, png));
                }
                return new CardExport(temporary, exportName(card.name()) + "." + extension, mime, 1);
            }
            try (var zip = new ZipOutputStream(new FileOutputStream(temporary))) {
                int number = 1;
                for (var card : selected) {
                    zip.putNextEntry(new ZipEntry(number++ + "-" + exportName(card.name()) + "." + extension));
                    zip.write(exportCard(card, catalog, png));
                    zip.closeEntry();
                }
            }
            return new CardExport(temporary, "人物卡-" + selected.size() + "张.zip", "application/zip", selected.size());
        } catch (Exception e) {
            temporary.delete();
            throw e;
        }
    }

    private byte[] exportCard(CharacterCardGallery.Card card, JSONArray catalog, boolean png) throws Exception {
        if (card.builtIn() == null) {
            String path = CARDS + "/" + card.id() + "/export?format=" + (png ? "png" : "json") + "&v2_fallback=true";
            return client.request(path, "GET", null, null, png ? PNG : JSON, CharacterCardFile.FILE_LIMIT);
        }
        Draft draft = builtInDraft(card, catalog);
        for (String field : new String[]{"description", "personality", "scenario", "first_mes", "mes_example",
                "creator_notes", "system_prompt", "post_history_instructions", "creator"}) {
            if (!draft.data().has(field)) draft.data().put(field, "");
        }
        draft.data().put("alternate_greetings", new JSONArray());
        draft.data().put("tags", new JSONArray());
        if (!draft.data().has("extensions")) draft.data().put("extensions", new JSONObject());
        if (!png) return draft.file.payload();
        draft.file.cover = builtInCover(card);
        return draft.file.payload(PhoneCards.legacy(draft.file.document));
    }

    private static String exportName(String raw) {
        String name = raw.replaceAll("[\\p{Cntrl}/\\\\:*?\"<>|]", "_").trim();
        if (name.length() > 60) name = name.substring(0, 60);
        return name.isEmpty() || ".".equals(name) || "..".equals(name) ? "人物卡" : name;
    }

    private void writeExport(Uri uri) {
        CardExport ready = pendingExport;
        pendingExport = null;
        if (ready == null) return;
        if (uri == null) {
            ready.file.delete();
            report("");
            return;
        }
        run(getContext().getString(R.string.shell_card_export_saving), () -> {
            try {
                copyExport(ready.file, uri);
            } catch (IOException | SecurityException e) {
                throw new IOException("无法写入所选位置，请选择其他目录", e);
            } finally {
                ready.file.delete();
            }
            return ready.count;
        }, count -> report(getContext().getString(R.string.shell_card_exported_count, count)));
    }

    private void copyExport(File file, Uri uri) throws IOException {
        try (var input = new FileInputStream(file);
             var output = activity.getContentResolver().openOutputStream(uri, "w")) {
            if (output == null) throw new IOException("无法写入所选位置");
            byte[] buffer = new byte[16384];
            for (int count; (count = input.read(buffer)) != -1;) output.write(buffer, 0, count);
        }
    }

    private void discardExport() {
        if (pendingExport == null) return;
        pendingExport.file.delete();
        pendingExport = null;
    }

    @Override protected void onDetachedFromWindow() {
        discardExport();
        super.onDetachedFromWindow();
    }

    @Override public void delete(List<CharacterCardGallery.Card> selected) {
        if (busy) return;
        choices(getContext().getString(R.string.shell_card_delete_count, selected.size()), getContext().getString(R.string.shell_card_keep_chats), box -> {
            choice(box, "archive", getContext().getString(R.string.shell_confirm_delete), getContext().getString(R.string.shell_card_delete_selected), () -> batch(selected, true));
            choice(box, "back", getContext().getString(R.string.shell_cancel), "", () -> {});
        });
    }

    private void batch(List<CharacterCardGallery.Card> selected, boolean remove) {
        run(remove ? getContext().getString(R.string.shell_card_deleting) : getContext().getString(R.string.shell_card_copying), () -> {
            List<String> failed = new ArrayList<>();
            for (var card : selected) {
                try {
                    if (remove) {
                        client.request(CARDS + "/" + card.id(), "DELETE", null, null, JSON, 1024);
                    } else if (card.builtIn() == null) {
                        request("POST", CARDS + "/" + card.id() + "/duplicate", null, JSON);
                    } else {
                        saveCard(builtInDraft(card));
                    }
                } catch (Exception e) { failed.add(card.name() + " · " + problem(e)); }
            }
            return failed;
        }, failed -> {
            gallery.setEditing(false);
            changed.run();
            refresh(getContext().getString(remove ? R.string.shell_card_deleted_count : R.string.shell_card_copied_count,
                    selected.size() - failed.size())
                    + (failed.isEmpty() ? "" : "\n" + String.join("\n", failed)));
        });
    }

    private void showWorldList() {
        worldList.body.removeAllViews();
        worldList.line(getContext().getString(R.string.shell_world_book_standalone), 17, true);
        for (int i = 1; i <= WorldBooks.SLOT_COUNT; i++) {
            int slot = i;
            String name = worldBooks.book(slot).optString("name").trim();
            String title = getContext().getString(R.string.shell_slot_title, slot, name.isEmpty()
                    ? getContext().getString(R.string.shell_slot_empty) : name);
            worldList.row("document", title, slot == worldBooks.activeSlot()
                    ? getContext().getString(R.string.shell_slot_active) : "", () -> standaloneBook(slot, title));
        }
        if (worldBooks.activeSlot() != 0) worldList.button(getContext().getString(R.string.shell_world_book_off), () -> {
            worldBooks.deactivate();
            showWorldList();
        });
        worldList.line(getContext().getString(R.string.shell_world_book_bundled), 17, true);
        if (cards.isEmpty()) worldList.note(getContext().getString(R.string.shell_world_books_empty));
        for (var card : cards)
            worldList.row("document", card.name(), getContext().getString(R.string.shell_world_book_manage_entry), () -> loadCard(card, this::worldBook));
    }

    private void previewWorldBook(JSONObject book) {
        var page = new Page(getContext().getString(R.string.shell_world_book_bundled));
        JSONArray entries = book.optJSONArray("entries");
        if (entries == null || entries.length() == 0) page.note(getContext().getString(R.string.shell_world_book_empty));
        else for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.optJSONObject(i);
            if (entry == null) continue;
            page.line(entryTitle(entry, i), 16, true);
            JSONArray keys = entry.optJSONArray("keys");
            if (keys != null && keys.length() > 0) {
                List<String> words = new ArrayList<>();
                for (int k = 0; k < keys.length(); k++) words.add(keys.optString(k));
                page.note(getContext().getString(R.string.shell_world_book_keywords, String.join(", ", words)));
            }
            page.note(entry.optString("content"));
        }
        push(page);
    }

    private String entryTitle(JSONObject entry, int index) {
        String title = entry.optString("name", entry.optString("comment", ""));
        return title.trim().isEmpty() ? getContext().getString(R.string.shell_world_book_entry_number, index + 1) : title;
    }

    private void worldBook(Draft draft) {
        try {
            editWorldBook(ensureObject(draft.data(), "character_book"),
                    getContext().getString(R.string.shell_world_book_character, draft.item.name()), false,
                    (book, activate) -> save(draft));
        } catch (Exception e) { report(problem(e)); }
    }

    private void standaloneBook(int slot, String title) {
        editWorldBook(worldBooks.book(slot), title, true, (book, activate) -> {
            worldBooks.save(slot, book, activate);
            showWorldList();
            back.run();
        });
    }

    private void editWorldBook(JSONObject book, String title, boolean standalone,
                               java.util.function.BiConsumer<JSONObject, Boolean> save) {
        var page = new Page(title);
        try {
            if (standalone) page.field(book, "name", getContext().getString(R.string.shell_world_book_name), false);
            JSONArray current = book.optJSONArray("entries");
            if (current == null) {
                current = new JSONArray();
                book.put("entries", current);
            }
            JSONArray entries = current;
            page.number(book, "scan_depth", getContext().getString(R.string.shell_world_book_scan_depth), true);
            page.number(book, "token_budget", getContext().getString(R.string.shell_world_book_budget), true);
            var rows = new LinearLayout(activity);
            rows.setOrientation(LinearLayout.VERTICAL);
            page.body.addView(rows, -1, -2);
            Runnable update = () -> {
                rows.removeAllViews();
                if (entries.length() == 0) rows.addView(page.message(getContext().getString(R.string.shell_world_book_empty)));
                for (int i = 0; i < entries.length(); i++) {
                    JSONObject entry = entries.optJSONObject(i);
                    if (entry == null) continue;
                    int index = i;
                    page.rowIn(rows, "document", entryTitle(entry, i), entry.optBoolean("enabled", true) ? getContext().getString(R.string.shell_enabled) : getContext().getString(R.string.shell_inactive),
                            () -> bookEntry(entries, index, page.repaint, !standalone));
                }
            };
            page.repaint = update;
            update.run();
            page.row("plus", getContext().getString(R.string.shell_world_book_add_entry), "",
                    () -> bookEntry(entries, entries.length(), update, !standalone));
            page.button(getContext().getString(R.string.shell_world_book_save), () -> {
                if (page.commit()) save.accept(book, false);
            });
            if (standalone) page.button(getContext().getString(R.string.shell_world_book_use), () -> {
                if (page.commit()) save.accept(book, true);
            });
            push(page);
        } catch (Exception e) { report(problem(e)); }
    }

    private void bookEntry(JSONArray entries, int index, Runnable update, boolean attention) {
        JSONObject existing = entries.optJSONObject(index);
        var page = new Page(existing == null ? getContext().getString(R.string.shell_world_book_add_entry) : getContext().getString(R.string.shell_world_book_edit_entry));
        try {
            JSONObject entry = existing == null ? new JSONObject() : new JSONObject(existing.toString());
            page.field(entry, "name", getContext().getString(R.string.shell_world_book_entry_name), false);
            page.lines(entry, "keys", getContext().getString(R.string.shell_world_book_keys));
            page.lines(entry, "secondary_keys", getContext().getString(R.string.shell_world_book_secondary_keys));
            page.field(entry, "content", getContext().getString(R.string.shell_content), true);
            page.number(entry, "priority", getContext().getString(R.string.shell_world_book_priority), false);
            page.number(entry, "insertion_order", getContext().getString(R.string.shell_world_book_order), false);
            page.toggle(entry, "enabled", getContext().getString(R.string.shell_world_book_enable_entry), true);
            page.toggle(entry, "constant", getContext().getString(R.string.shell_world_book_always_on), false);
            page.toggle(entry, "case_sensitive", getContext().getString(R.string.shell_world_book_case_sensitive), false);
            page.toggle(entry, "selective", getContext().getString(R.string.shell_world_book_match_secondary), false);
            JSONObject extension = DialogueAttention.extension(entry);
            if (attention) page.toggle(extension, "attention", getContext().getString(R.string.shell_world_book_as_attention), false);
            page.button(getContext().getString(R.string.shell_world_book_apply_entry), () -> {
                if (!page.commit()) return;
                try {
                    if (extension.optBoolean("attention")) DialogueAttention.writeExtension(entry, extension);
                    else extension.remove("attention");
                    entries.put(index, entry);
                    update.run();
                    page.bindings.clear();
                    back.run();
                } catch (Exception e) { page.status(problem(e)); }
            });
            if (existing != null) page.row("archive", getContext().getString(R.string.shell_world_book_remove_entry), "", () -> {
                entries.remove(index);
                update.run();
                page.bindings.clear();
                back.run();
            });
            push(page);
        } catch (Exception e) { report(problem(e)); }
    }

    private void choices(String title, String detail, Consumer<LinearLayout> contents) {
        var dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        var panel = glass.panel(28, 0xf4edf5f3);
        var body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(16), dp(16), dp(16));
        var name = new TextView(activity);
        glass.text(name, 20, INK);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        name.setPadding(dp(6), 0, dp(6), dp(10));
        name.setText(title);
        body.addView(name, -1, -2);
        if (!detail.isEmpty()) {
            var text = new TextView(activity);
            glass.text(text, 14, MUTED);
            text.setText(detail);
            text.setPadding(dp(6), 0, dp(6), dp(12));
            body.addView(text, -1, -2);
        }
        contents.accept(body);
        panel.addView(body);
        dialog.setContentView(panel);
        var window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setLayout(-1, -2);
        window.setGravity(Gravity.BOTTOM);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.42f);
        dialog.setOnDismissListener(d -> modal = null);
        modal = dialog;
        dialog.show();
        HostMotion.page(body);
    }

    private void choice(LinearLayout box, String icon, String title, String detail, Runnable onClick) {
        addRow(box, icon, title, detail, false, () -> {
            if (modal != null) modal.dismiss();
            onClick.run();
        });
    }

    private void addRow(LinearLayout body, String icon, String title, String detail,
                        boolean disclosure, Runnable action) {
        var tile = disclosure ? glass.panel(20, 0xa2ffffff) : glass.control(0xa4e5efee);
        var row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(AppTheme.touchSize(activity));
        row.setPadding(dp(14), dp(8), dp(14), dp(8));
        row.addView(glass.glyph(icon, glass.ink(MUTED)), new LinearLayout.LayoutParams(dp(20), dp(20)));
        var labels = new LinearLayout(activity);
        labels.setOrientation(LinearLayout.VERTICAL);
        var primary = new TextView(activity);
        primary.setText(title);
        glass.text(primary, 15, INK);
        labels.addView(primary);
        if (!detail.isEmpty()) {
            var secondary = new TextView(activity);
            secondary.setText(detail);
            glass.text(secondary, 13, MUTED);
            labels.addView(secondary);
        }
        var slot = new LinearLayout.LayoutParams(0, -2, 1);
        slot.setMargins(dp(13), 0, dp(6), 0);
        row.addView(labels, slot);
        if (disclosure) row.addView(glass.glyph("chevron", glass.ink(MUTED)), new LinearLayout.LayoutParams(dp(14), dp(14)));
        tile.addView(row, new LayoutParams(-1, -2));
        tile.setOnClickListener(v -> { if (!busy) action.run(); });
        if (disclosure) {
            tile.setFocusable(true);
            if (glass.fullGlass()) GlassPress.attach(tile);
            else HostMotion.press(tile);
        }
        var params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(8);
        body.addView(tile, params);
    }

    private static String contentType(byte[] bytes) { return bytes.length > 0 && bytes[0] == (byte) 0x89 ? PNG : JSON; }

    private String problem(Exception error) {
        if (error instanceof B6Client.Failure failure) return switch (failure.code) {
            case "invalid_character_card" -> getContext().getString(R.string.shell_card_format_invalid);
            case "character_card_too_large" -> getContext().getString(R.string.shell_card_too_large);
            case "revision_conflict" -> getContext().getString(R.string.shell_card_revision_conflict);
            case "character_has_conversations" -> getContext().getString(R.string.shell_card_preserved);
            case "resource_not_accessible", "card_cover_missing" -> getContext().getString(R.string.shell_card_inaccessible);
            default -> failure.status == 401 || failure.status == 403 ? getContext().getString(R.string.shell_check_access_token)
                    : getContext().getString(R.string.shell_operation_failed_code, failure.code);
        };
        if (error instanceof IOException && error.getMessage() != null
                && error.getMessage().codePoints().anyMatch(c -> c >= 0x4e00 && c <= 0x9fff)) return error.getMessage();
        if (error instanceof NumberFormatException) return getContext().getString(R.string.shell_invalid_integer);
        return getContext().getString(R.string.shell_card_operation_failed);
    }

    private int dp(int size) { return Math.round(getResources().getDisplayMetrics().density * size); }

    private interface Change { void apply() throws Exception; }

    private final class Page extends SettingsSubpage {
        final List<Change> bindings = new ArrayList<>();
        final TextView feedback;
        Runnable onCommit = () -> {};
        Runnable repaint;

        Page(String title) {
            super(CharacterCardFlow.this.activity, CharacterCardFlow.this.glass, title, CharacterCardFlow.this.back);
            setFocusableInTouchMode(true);
            feedback = message("");
            feedback.setVisibility(GONE);
            feedback.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            addView(feedback, 1, new LinearLayout.LayoutParams(-1, -2));
        }

        void status(String text) {
            feedback.setText(text);
            feedback.setVisibility(text.isEmpty() ? GONE : VISIBLE);
        }

        void spacer() { body.addView(new View(activity), -1, dp(9)); }

        void note(String text) { body.addView(message(text), -1, -2); }

        TextView message(String text) {
            var label = new TextView(activity);
            glass.text(label, 13, MUTED);
            label.setText(text);
            label.setPadding(dp(8), dp(7), dp(8), dp(9));
            return label;
        }

        TextView line(String text, int size, boolean bold) {
            var label = message(text);
            glass.text(label, size, INK);
            if (bold) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            body.addView(label, -1, -2);
            return label;
        }

        void row(String icon, String title, String description, Runnable action) {
            rowIn(body, icon, title, description, action);
        }

        void rowIn(LinearLayout parent, String icon, String title, String description, Runnable action) {
            addRow(parent, icon, title, description, true, action);
        }

        void button(String label, Runnable action) {
            var button = glass.control(0xb2468ca8);
            var text = new TextView(activity);
            glass.text(text, 15, INK);
            text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            text.setText(label);
            text.setGravity(Gravity.CENTER);
            button.addView(text, new FrameLayout.LayoutParams(-1, -1));
            button.setOnClickListener(view -> { if (!busy) action.run(); });
            var params = new LinearLayout.LayoutParams(-1, dp(52));
            params.topMargin = dp(10);
            body.addView(button, params);
        }

        EditText input(String label, String value, int type) {
            TextView title = line(label, 14, false);
            EditText text = new EditText(activity);
            title.setLabelFor(View.generateViewId());
            text.setId(title.getLabelFor());
            text.setInputType(type);
            text.setText(value);
            text.setMinimumHeight(dp(49));
            text.setGravity(Gravity.TOP | Gravity.START);
            text.setPadding(dp(13), dp(11), dp(13), dp(11));
            if ((type & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) text.setMinLines(3);
            glass.text(text, 15, INK);
            GlassInput.style(text, glass);
            var slot = new LinearLayout.LayoutParams(-1, -2);
            slot.bottomMargin = dp(9);
            body.addView(text, slot);
            return text;
        }

        void field(JSONObject object, String key, String label, boolean multiline) {
            String initial = object.optString(key, "");
            EditText field = input(label, initial, InputType.TYPE_CLASS_TEXT
                    | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
            bindings.add(() -> {
                String value = field.getText().toString();
                if (!value.equals(initial)) object.put(key, value);
            });
        }

        void lines(JSONObject object, String key, String label) {
            JSONArray values = object.optJSONArray(key);
            List<String> initial = new ArrayList<>();
            if (values != null) for (int i = 0; i < values.length(); i++) initial.add(values.optString(i));
            String display = String.join("\n", initial);
            EditText field = input(label, display, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            bindings.add(() -> {
                String value = field.getText().toString();
                if (value.equals(display)) return;
                var changed = new JSONArray();
                for (String line : value.split("\n")) if (!line.trim().isEmpty()) changed.put(line.trim());
                object.put(key, changed);
            });
        }

        void multiple(JSONObject object, String key, String label) {
            row("chat", label, getContext().getString(R.string.shell_card_multiple_hint), () -> {
                Page items = new Page(label);
                JSONArray original = object.optJSONArray(key);
                List<EditText> inputs = new ArrayList<>();
                items.note(getContext().getString(R.string.shell_card_remove_by_clearing));
                if (original != null) {
                    for (int i = 0; i < original.length(); i++)
                        inputs.add(items.input(label + " " + (i + 1), original.optString(i),
                                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE));
                }
                View add = items.action(getContext().getString(R.string.shell_add_named, label), () -> {
                    EditText field = items.input(label + " " + (inputs.size() + 1), "",
                            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
                    inputs.add(field);
                    View action = items.body.findViewWithTag("add-greeting");
                    items.body.removeView(action);
                    items.body.addView(action);
                    field.requestFocus();
                });
                add.setTag("add-greeting");
                items.bindings.add(() -> {
                    if (inputs.isEmpty()) return;
                    JSONArray result = new JSONArray();
                    for (EditText field : inputs) {
                        String value = field.getText().toString();
                        if (!value.trim().isEmpty()) result.put(value);
                    }
                    object.put(key, result);
                });
                push(items);
            });
        }

        void number(JSONObject object, String key, String label, boolean nonnegative) {
            EditText field = input(label, object.optString(key, ""), InputType.TYPE_CLASS_NUMBER
                    | (nonnegative ? 0 : InputType.TYPE_NUMBER_FLAG_SIGNED));
            bindings.add(() -> {
                String value = field.getText().toString().trim();
                if (value.isEmpty()) object.remove(key);
                else object.put(key, Integer.parseInt(value));
            });
        }

        void toggle(JSONObject object, String key, String label, boolean defaultValue) {
            var toggle = LiquidControls.toggle(activity, glass);
            toggle.setText(label);
            toggle.setChecked(object.optBoolean(key, defaultValue));
            styleSettingToggle(toggle);
            addSettingCard(body, toggle);
            bindings.add(() -> object.put(key, toggle.isChecked()));
        }

        boolean commit() {
            try {
                for (Change binding : bindings) binding.apply();
                onCommit.run();
                return true;
            } catch (Exception e) {
                status(problem(e));
                return false;
            }
        }
    }
}

