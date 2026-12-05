package com.campusshowcase.host;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import androidx.core.content.FileProvider;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

final class ChatAttachments {
    enum Source { CAMERA, IMAGE, FILE }
    record Item(String id, String scope, String thread, String name, String mime, long bytes, long createdAt) {}
    interface Listener { void imported(Item item); }

    private static final int CAPTURE = 4311, PICK_IMAGE = 4312, PICK_FILE = 4313;
    private static final String STATE = "chat.pending_attachment";
    private static final String INDEX = "chat_attachments", DIRECTORY = "chat-attachments";
    private final Activity activity;
    private final Listener listener;
    private final Consumer<String> feedback;
    private final SharedPreferences index;
    private final File directory;
    private Bundle pending;
    private boolean importing;

    ChatAttachments(Activity activity, Bundle savedState, Listener listener, Consumer<String> feedback) {
        this.activity = activity;
        this.listener = listener;
        this.feedback = feedback;
        index = activity.getSharedPreferences(INDEX, Context.MODE_PRIVATE);
        directory = new File(activity.getFilesDir(), DIRECTORY);
        pending = savedState == null ? null : savedState.getBundle(STATE);
    }

    void saveState(Bundle out) { out.putBundle(STATE, pending); }

    void pick(Source source, String scope, String thread) {
        if (pending != null || importing) { notice(activity.getString(R.string.shell_attachment_select_pending)); return; }
        String id = UUID.randomUUID().toString();
        Bundle selection = new Bundle();
        selection.putString("id", id);
        selection.putString("scope", scope);
        selection.putString("thread", thread);
        int code = source == Source.CAMERA ? CAPTURE : source == Source.IMAGE ? PICK_IMAGE : PICK_FILE;
        selection.putInt("code", code);
        Intent intent;
        File photo = new File(directory, id + ".jpg");
        try {
            if (code == CAPTURE) {
                Files.createDirectories(directory.toPath());
                Files.createFile(photo.toPath());
                Uri uri = fileUri(photo);
                intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                intent.putExtra(MediaStore.EXTRA_OUTPUT, uri);
                intent.setClipData(ClipData.newRawUri("照片", uri));
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } else {
                intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(code == PICK_IMAGE ? "image/*" : "*/*");
            }
            pending = selection;
            activity.startActivityForResult(intent, code);
        } catch (IOException | RuntimeException failure) {
            pending = null;
            if (code == CAPTURE) photo.delete();
            notice(failure instanceof ActivityNotFoundException ? activity.getString(R.string.shell_attachment_picker_missing) : activity.getString(R.string.shell_attachment_picker_failed));
        }
    }

    boolean onActivityResult(int code, int result, Intent data, Consumer<String> importError) {
        if (code != CAPTURE && code != PICK_IMAGE && code != PICK_FILE) return false;
        if (pending == null || pending.getInt("code") != code) return true;
        Bundle selected = pending;
        pending = null;
        String id = selected.getString("id");
        File photo = new File(directory, id + ".jpg");
        if (code == CAPTURE) activity.revokeUriPermission(fileUri(photo),
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if (result != Activity.RESULT_OK) {
            if (code == CAPTURE) photo.delete();
            return true;
        }
        Uri uri = data == null ? null : data.getData();
        importSelection(id, selected.getString("scope"), selected.getString("thread"), code, uri, listener, importError);
        return true;
    }

    void importDocument(Uri uri, String scope, String thread, Listener imported, Consumer<String> importError) {
        if (pending != null || importing) {
            importError.accept(activity.getString(R.string.shell_attachment_select_pending));
            return;
        }
        importSelection(UUID.randomUUID().toString(), scope, thread, PICK_FILE, uri, imported, importError);
    }

    private void importSelection(String id, String scope, String thread, int code, Uri uri,
                                 Listener imported, Consumer<String> importError) {
        importing = true;
        new Thread(() -> {
            File local = null;
            try {
                String name, mime;
                if (code == CAPTURE) {
                    local = new File(directory, id + ".jpg");
                    if (local.length() == 0) throw new IOException("相机未保存照片");
                    name = "照片.jpg";
                    mime = "image/jpeg";
                } else {
                    if (uri == null || !"content".equals(uri.getScheme())) throw new IOException("未取得附件");
                    name = displayName(uri);
                    mime = activity.getContentResolver().getType(uri);
                    String extension = MimeTypeMap.getFileExtensionFromUrl(Uri.encode(name, "."));
                    if (mime == null || "application/octet-stream".equals(mime))
                        mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.toLowerCase(Locale.ROOT));
                    if (mime == null) mime = "application/octet-stream";
                    if (!extension.matches("[A-Za-z0-9]{1,12}")) extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
                    local = new File(directory, id + (extension == null || extension.isEmpty() ? "" : "." + extension));
                    Files.createDirectories(directory.toPath());
                    try (InputStream input = activity.getContentResolver().openInputStream(uri)) {
                        if (input == null) throw new FileNotFoundException(name);
                        Files.copy(input, local.toPath());
                    }
                }
                Item item = new Item(id, scope, thread, name, mime, local.length(), System.currentTimeMillis());
                JSONObject entry = new JSONObject().put("scope", item.scope()).put("thread", item.thread())
                        .put("name", name).put("mime", mime).put("file", local.getName())
                        .put("bytes", item.bytes()).put("created", item.createdAt());
                if (!index.edit().putString(id, entry.toString()).commit()) throw new IOException("无法保存附件记录");
                activity.runOnUiThread(() -> {
                    importing = false;
                    if (!activity.isDestroyed() && !activity.isFinishing()) imported.imported(item);
                });
            } catch (IOException | JSONException | RuntimeException error) {
                if (local != null) local.delete();
                activity.runOnUiThread(() -> {
                    importing = false;
                    importError.accept(activity.getString(R.string.shell_attachment_save_failed, error.getMessage()));
                });
            }
        }, "chat-attachment-import").start();
    }

    List<Item> list(String scope, String thread) {
        ArrayList<Item> items = new ArrayList<>();
        for (var entry : index.getAll().entrySet()) {
            try {
                JSONObject json = new JSONObject((String) entry.getValue());
                if (scope.equals(json.getString("scope")) && thread.equals(json.getString("thread")))
                    items.add(item(entry.getKey(), json));
            } catch (JSONException error) { throw new IllegalStateException(error); }
        }
        items.sort(Comparator.comparingLong(Item::createdAt));
        return items;
    }

    Item find(String scope, String id) {
        JSONObject entry = lookup(scope, id);
        if (entry == null) return null;
        try { return item(id, entry); }
        catch (JSONException error) { throw new IllegalStateException(error); }
    }

    String localPath(Item item) {
        if (item == null) return null;
        return path(directory, lookup(item.scope(), item.id()));
    }

    static String generatedPath(Context context, String scope, String id) {
        var index = context.getSharedPreferences(INDEX, Context.MODE_PRIVATE);
        return path(new File(context.getFilesDir(), DIRECTORY), lookup(index, scope, id));
    }

    private static String path(File directory, JSONObject entry) {
        if (entry == null) return null;
        File file = new File(directory, entry.optString("file"));
        return file.isFile() ? file.getAbsolutePath() : null;
    }

    static void saveGenerated(Context context, String scope, String thread, String id, String name,
                              ChatSelfie.Photo photo) throws IOException, JSONException {
        File directory = new File(context.getFilesDir(), DIRECTORY);
        Files.createDirectories(directory.toPath());
        File output = new File(directory, id + "." + photo.extension());
        var index = context.getSharedPreferences(INDEX, Context.MODE_PRIVATE);
        boolean saved = false;
        try {
            Files.write(output.toPath(), photo.bytes());
            var entry = new JSONObject().put("scope", scope).put("thread", thread).put("name", name)
                    .put("file", output.getName()).put("mime", photo.mime()).put("bytes", output.length())
                    .put("created", System.currentTimeMillis());
            saved = index.edit().putString(id, entry.toString()).commit();
            if (!saved) throw new IOException("无法保存自拍附件");
        } finally {
            if (!saved) output.delete();
        }
    }

    void discard(Item item) {
        String path = localPath(item);
        if (path != null) new File(path).delete();
        index.edit().remove(item.id()).apply();
    }

    private JSONObject lookup(String scope, String id) {
        return lookup(index, scope, id);
    }

    private static JSONObject lookup(SharedPreferences index, String scope, String id) {
        String value = index.getString(id, null);
        if (value == null) return null;
        try {
            JSONObject entry = new JSONObject(value);
            return scope.equals(entry.getString("scope")) ? entry : null;
        } catch (JSONException error) { throw new IllegalStateException(error); }
    }

    private static Item item(String id, JSONObject json) throws JSONException {
        return new Item(id, json.getString("scope"), json.getString("thread"), json.getString("name"),
                json.getString("mime"), json.getLong("bytes"), json.getLong("created"));
    }

    void open(Item item) {
        if (item == null) { notice(activity.getString(R.string.shell_attachment_missing_record)); return; }
        try {
            String path = localPath(item);
            if (path == null) { notice(activity.getString(R.string.shell_attachment_missing_file)); return; }
            Uri uri = FileProvider.getUriForFile(activity, authority(), new File(path), item.name());
            Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.mime())
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(view);
        } catch (ActivityNotFoundException error) {
            notice(activity.getString(R.string.shell_attachment_app_missing));
        } catch (RuntimeException error) { notice(activity.getString(R.string.shell_attachment_open_failed)); }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = activity.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0);
        }
        return "附件";
    }

    private String authority() { return activity.getPackageName() + ".chatattachments"; }
    private Uri fileUri(File file) { return FileProvider.getUriForFile(activity, authority(), file); }
    private void notice(String text) { feedback.accept(text); }
}
