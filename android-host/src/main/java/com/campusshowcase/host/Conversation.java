package com.campusshowcase.host;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

final class Conversation implements AutoCloseable {
    interface Listener {
        void accepted(String branch, String turn, String request);
        void changed(String branch, String character);
        void status(String text);
        void presentation(String branch, JSONObject result);
        void stateChanged(String branch, JSONArray changes);
    }

    private final Context context;
    private final HostDatabase database;
    private final HostDatabase.Store store;
    private final B6Client api;
    private final String scope;
    private final Listener listener;
    private final PhoneClient.SelfieListener selfieListener = this::selfieChanged;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ScheduledExecutorService jobs = Executors.newSingleThreadScheduledExecutor();
    private final java.util.concurrent.ExecutorService streams = Executors.newCachedThreadPool();
    private final Set<String> streaming = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    Conversation(Context context, String scope, B6Client api, Listener listener) {
        this.context = context;
        this.scope = scope;
        this.api = api;
        this.listener = listener;
        database = HostDatabase.open(context.getApplicationContext());
        store = database.store();
        if (api instanceof PhoneClient phone) phone.addSelfieListener(selfieListener);
        jobs.scheduleWithFixedDelay(this::pump, 0, 4, TimeUnit.SECONDS);
    }

    interface Work { void run() throws Exception; }
    interface Value<T> { void accept(T result); }

    private void post(Runnable task) { main.post(() -> { if (!closed) task.run(); }); }
    private void run(Work task) { jobs.execute(() -> {
        try { task.run(); }
        catch (Exception error) { report(error); }
    }); }

    private void report(Exception error) {
        if (error instanceof InterruptedException) return;
        String text = error instanceof B6Client.Failure failure ? failure.code
                : error instanceof IOException ? context.getString(R.string.shell_sync_offline) : context.getString(R.string.shell_sync_unavailable);
        post(() -> listener.status(text));
    }

    private void cache(String key, JSONObject value) {
        store.cache(new HostDatabase.Cache(scope, key, value.toString()));
    }

    private JSONObject cached(String key) throws Exception {
        String value = store.read(scope, key);
        return value == null ? new JSONObject() : new JSONObject(value);
    }

    void lists(Value<JSONObject> result) { run(() -> {
        JSONObject offline = cached("lists");
        post(() -> result.accept(offline));
        var current = new JSONObject().put("characters", api.json("/v1/characters", null).getJSONArray("items"))
                .put("branches", api.json("/v1/branches", null).getJSONArray("items"));
        cache("lists", current);
        var fresh = new JSONObject(current.toString()).put("fresh", true);
        post(() -> result.accept(fresh));
        post(() -> listener.status(context.getString(R.string.shell_connected)));
    }); }

    void createBranch(String character, Value<JSONObject> result) {
        createBranch(character, result, () -> {});
    }

    void createBranch(String character, Value<JSONObject> result, Runnable failed) { run(() -> {
        String key = "create:" + character;
        String pending = store.read(scope, key);
        String id = pending == null || pending.isEmpty() ? UUID.randomUUID().toString() : pending;
        store.cache(new HostDatabase.Cache(scope, key, id));
        JSONObject branch;
        try {
            branch = api.json("/v1/branches", new JSONObject().put("character_id", character)
                    .put("label", "日常对话").put("client_request_id", id));
        } catch (Exception error) {
            post(failed);
            throw error;
        }
        store.cache(new HostDatabase.Cache(scope, key, ""));
        post(() -> result.accept(branch));
    }); }

    void refresh(String branch, String character) { run(() -> {
        refreshHistory(branch);
        post(() -> listener.changed(branch, character));
    }); }

    private void selfieChanged(WorldScope world, String branch, String character) {
        post(() -> {
            if (world.current(context) && scope.equals(WorldScope.presentationScope(world.worldId()))) refresh(branch, character);
        });
    }

    private JSONObject refreshHistory(String branch) throws Exception {
        var history = api.json("/v1/branches/" + branch + "/messages?limit=100", null);
        cache("history:" + branch, history);
        return history;
    }

    static final class Preview {
        final String text, incomingId;
        final long incomingAt;
        Preview(String text, String incomingId, long incomingAt) {
            this.text = text;
            this.incomingId = incomingId;
            this.incomingAt = incomingAt;
        }
    }

    void preview(String branch, long revision, boolean refresh, ReplyLanguages displayLanguages,
                 Value<Preview> result) { run(() -> {
        var history = cached("history:" + branch);
        if (refresh && history.optLong("branch_revision",-1) != revision) {
            history = refreshHistory(branch);
        }
        String latest = "", incomingId = "";
        long incomingAt = 0;
        for (JSONObject message : ChatTimeline.ordered(history.optJSONArray("items"))) {
            if (!message.optBoolean("deleted") && !message.optString("content").isEmpty()) {
                latest = message.optString("content");
                if ("assistant".equals(message.optString("role"))) {
                    incomingId = message.optString("id");
                    incomingAt = incomingTime(message.optString("created_at"));
                    var presentation = message.optJSONObject("presentation");
                    ReplyLanguages languages = displayLanguages;
                    if (languages == null && presentation != null) {
                        try { languages = ReplyLanguages.read(presentation.optJSONObject("reply_languages")); }
                        catch (B6Client.Failure invalid) { }
                    }
                    if (languages != null && languages.translationOnlyEnabled()) {
                        String translated = languages.callCaption(latest, presentation);
                        if (!translated.isEmpty()) latest = translated;
                    }
                }
            }
        }
        var turns = store.turns(scope, branch);
        if (!turns.isEmpty()) {
            var last = turns.get(turns.size() - 1);
            boolean only = displayLanguages != null && displayLanguages.translationOnlyEnabled();
            latest = only || last.partial.isEmpty() ? display(last.text, cached("face:" + last.requestId)) : last.partial;
        }
        Preview preview = new Preview(latest, incomingId, incomingAt);
        post(() -> result.accept(preview));
    }); }

    private static long incomingTime(String value) {
        if (value.isEmpty()) return 0;
        try { return java.time.Instant.parse(value).toEpochMilli(); }
        catch (java.time.format.DateTimeParseException ignored) {
            try { return java.time.LocalDateTime.parse(value).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(); }
            catch (java.time.format.DateTimeParseException invalid) { return 0; }
        }
    }

    void view(String branch, Value<JSONObject> result) { run(() -> {
        var view = snapshot(branch);
        post(() -> result.accept(view));
    }); }

    private JSONObject snapshot(String branch) throws Exception {
        var history = cached("history:" + branch);
        JSONArray cachedItems = history.optJSONArray("items"), items = new JSONArray();
        for (int i = 0; cachedItems != null && i < cachedItems.length(); i++) {
            JSONObject item = cachedItems.getJSONObject(i);
            JSONObject savedPhoto = ChatSelfie.separateSavedPhoto(item);
            JSONObject face = item.optJSONObject("presentation");
            if (face != null) {
                addLocalPath(face);
                int status = switch (face.optString("photoStatus")) {
                    case "generating" -> R.string.chat_selfie_generating;
                    case "failed" -> R.string.chat_selfie_failed;
                    case "unavailable" -> R.string.chat_selfie_unavailable;
                    default -> 0;
                };
                if (status != 0) face.put("displayText", item.optString("content") + "\n" + context.getString(status));
            }
            items.put(item);
            if (savedPhoto != null) {
                addLocalPath(savedPhoto.getJSONObject("presentation"));
                items.put(savedPhoto);
            }
        }
        var pending = new JSONArray();
        for (var turn : store.turns(scope, branch)) {
            JSONObject face = cached("face:" + turn.requestId);
            addLocalPath(face);
            pending.put(new JSONObject().put("requestId", turn.requestId).put("turnId", turn.turnId)
                    .put("presentation", face).put("text", display(turn.text, face)).put("partial", turn.partial).put("error", turn.error)
                    .put("state", turn.state));
        }
        return new JSONObject().put("branchId", branch).put("history", items).put("outbox", pending);
    }

    void characterState(String character, String branch, String filter, int offset, Value<JSONObject> result) {
        run(() -> {
            String resource = branch.isEmpty() ? "/v1/characters/" + android.net.Uri.encode(character)
                    : "/v1/branches/" + android.net.Uri.encode(branch);
            String query = "?limit=20&offset=" + offset
                    + (filter.isEmpty() ? "" : "&dimension=" + android.net.Uri.encode(filter));
            JSONObject value;
            try { value = api.json(resource + "/state" + query, null); }
            catch (Exception error) { value = null; }
            JSONObject snapshot = value;
            post(() -> result.accept(snapshot));
        });
    }

    void latest(String branch, Value<JSONObject> result) { run(() -> {
        var latest = cached("presentation:" + branch);
        post(() -> result.accept(latest));
    }); }

    static String display(String text, JSONObject face) {
        return "voice".equals(face.optString("kind")) ? "[语音]" : face.optString("displayText", text);
    }

    private void addLocalPath(JSONObject face) throws Exception {
        face.remove("localPath");
        String key = face.optString("localKey");
        if (key.isEmpty()) return;
        String path = store.read(scope, "media:" + key);
        if (path == null && "ready".equals(face.optString("photoStatus")))
            path = ChatAttachments.generatedPath(context, scope, key);
        if (path != null) face.put("localPath", path);
    }

    void rememberAttachment(String id, String path) {
        run(() -> store.cache(new HostDatabase.Cache(scope, "media:" + id, path)));
    }

    void send(String branch, String character, String text, boolean speech, boolean interrupt) {
        send(branch, character, text, speech, interrupt, null);
    }

    void send(String branch, String character, String text, boolean speech, boolean interrupt, JSONObject presentation) {
        send(branch, character, text, speech, interrupt, presentation, null);
    }

    void send(String branch, String character, String text, boolean speech, boolean interrupt,
              JSONObject presentation, java.util.function.BiConsumer<String, String> queued) { run(() -> {
        String requestId;
        try {
            var delivery = prepare(branch, character, text, speech, interrupt, presentation, nextQueuedAt(branch));
            database.runInTransaction(() -> save(delivery));
            requestId = delivery.turn().requestId;
        } catch (Exception error) {
            if (queued == null) throw error;
            post(() -> queued.accept("", attachmentError(error)));
            return;
        }
        if (queued != null) post(() -> queued.accept(requestId, ""));
        post(() -> listener.changed(branch, character));
        pump();
    }); }

    private String attachmentError(Exception error) {
        String code = error instanceof B6Client.Failure failure ? failure.code : "";
        int message = switch (code) {
            case "chat_attachment_format" -> R.string.chat_attachment_format;
            case "chat_attachment_too_long" -> R.string.chat_attachment_too_long;
            case "chat_attachment_empty" -> R.string.chat_attachment_empty;
            case "chat_attachment_unavailable" -> R.string.host_ui_attachment_missing;
            default -> error instanceof IOException || error instanceof org.xmlpull.v1.XmlPullParserException
                    ? R.string.chat_attachment_unreadable : R.string.shell_send_queue_failed;
        };
        return context.getString(message);
    }

    record ForwardItem(String text, JSONObject presentation) {}
    private record Delivery(HostDatabase.Turn turn, JSONObject face, String path) {}

    private long nextQueuedAt(String room) {
        long time = System.currentTimeMillis();
        for (HostDatabase.Turn pending : store.turns(scope, room)) time = Math.max(time, pending.createdAt + 1);
        return time;
    }

    private Delivery prepare(String branch, String character, String text, boolean speech, boolean interrupt,
                             JSONObject presentation, long createdAt) throws Exception {
        var turn = new HostDatabase.Turn();
        turn.scope = scope;
        turn.requestId = UUID.randomUUID().toString();
        turn.branchId = branch;
        turn.characterId = character;
        turn.speech = speech;
        turn.interrupt = interrupt;
        turn.createdAt = createdAt;
        JSONObject face = presentation == null ? new JSONObject() : new JSONObject(presentation.toString());
        JSONObject world = new WorldBooks(context, scope).activeBook();
        if (world != null) face.put("world_book", world);
        String path = face.optString("localPath");
        face.remove("localPath");
        String mime = face.optString("mime");
        face.remove("mime");
        if ("file".equals(face.optString("kind"))) text = ChatDocument.prompt(text, face.optString("name"), path, mime);
        else if ("image".equals(face.optString("kind")) && !new java.io.File(path).isFile())
            throw new B6Client.Failure(422, "chat_attachment_unavailable");
        turn.text = text;
        if (!path.isEmpty() && face.optString("localKey").isEmpty()) face.put("localKey", turn.requestId);
        return new Delivery(turn, face, path);
    }

    private void save(Delivery delivery) {
        var turn = delivery.turn();
        var face = delivery.face();
        String path = delivery.path();
        if (face.length() > 0) cache("face:" + turn.requestId, face);
        if ("voice".equals(face.optString("kind")) && !path.isEmpty()) {
            String key = "transcript:" + face.optString("localKey");
            if (store.read(scope, key) == null) store.cache(new HostDatabase.Cache(scope, key, turn.text));
        }
        if (!path.isEmpty()) store.cache(new HostDatabase.Cache(scope, "media:" + face.optString("localKey"), path));
        store.save(turn);
    }

    void forward(String room, String character, List<ForwardItem> messages, boolean speech, Value<String> result) {
        run(() -> {
            try {
                var deliveries = new ArrayList<Delivery>();
                long time = nextQueuedAt(room);
                for (ForwardItem message : messages) {
                    JSONObject face = message.presentation();
                    String text = message.text();
                    if ("voice".equals(face.optString("kind"))) {
                        text = store.read(scope, "transcript:" + face.optString("localKey"));
                        if (text == null) {
                            post(() -> result.accept(context.getString(R.string.shell_voice_forward_missing)));
                            return;
                        }
                    }
                    deliveries.add(prepare(room, character, text, speech, false, face, time++));
                }
                database.runInTransaction(() -> deliveries.forEach(this::save));
            } catch (Exception error) {
                post(() -> result.accept(attachmentError(error)));
                return;
            }
            post(() -> result.accept(""));
            post(() -> listener.changed(room, character));
            pump();
        });
    }

    void rewindPoints(String room, String message, Value<JSONArray> ready) { run(() -> {
        JSONArray points = api instanceof PhoneClient
                ? api.json("/v1/branches/" + room + "/rewind-points/" + android.net.Uri.encode(message), null).getJSONArray("items")
                : new JSONArray();
        post(() -> ready.accept(points));
    }); }

    void rewind(String room, String message, String transition, Value<JSONObject> ready) { run(() -> {
        if (!store.turns(scope, room).isEmpty()) {
            post(() -> listener.status(context.getString(R.string.shell_continue_busy)));
            return;
        }
        String key = "rewind:" + room + ":" + message + ":" + transition;
        JSONObject body = cached(key);
        if (body.length() == 0) {
            long revision = cached("history:" + room).optLong("branch_revision", -1);
            if (revision < 0) revision = api.json("/v1/branches/" + room, null).getLong("revision");
            body.put("message_id", message).put("expected_revision", revision)
                    .put("client_request_id", UUID.randomUUID().toString());
            if (!transition.isEmpty()) body.put("narrative_transition_id", transition);
            cache(key, body);
        }
        JSONObject branch;
        try {
            branch = api.json("/v1/branches/" + room + "/rewind", body);
        } catch (B6Client.Failure failure) {
            if (failure.status == 409) {
                cache(key, new JSONObject());
                refreshHistory(room);
                post(() -> listener.changed(room, ""));
            }
            throw failure;
        }
        cache("presentation:" + room, new JSONObject());
        cache("history:" + room, new JSONObject());
        cache(key, new JSONObject());
        post(() -> ready.accept(branch));
    }); }

    void recall(String room, String character, ChatTimeline.Row row, Value<JSONObject> ready, Value<String> failed) {
        run(() -> {
            JSONObject view;
            boolean synced;
            try {
                synced = recallTurn(room, row);
                view = snapshot(room);
            } catch (Exception error) {
                String code = error instanceof B6Client.Failure failure ? failure.code : "";
                post(() -> failed.accept(code));
                return;
            }
            post(() -> {
                ready.accept(view);
                listener.changed(room, character);
            });
            if (synced) {
                refreshHistory(room);
                post(() -> listener.changed(room, character));
            }
        });
    }

    private boolean recallTurn(String room, ChatTimeline.Row row) throws Exception {
        var pending = store.turns(scope, room);
        String request = row.requestId();
        HostDatabase.Turn queued = pending.isEmpty() ? null : pending.get(pending.size() - 1);
        if (queued != null && !queued.requestId.equals(request))
            throw new B6Client.Failure(409, "recall_not_latest_text");

        String turn = queued != null && queued.turnId != null ? queued.turnId : row.turnId();
        JSONObject result = null;
        if (!turn.isEmpty() || queued == null || queued.revision >= 0) {
            JSONObject target = turn.isEmpty() ? new JSONObject().put("client_request_id", request)
                    : new JSONObject().put("turn_id", turn);
            try {
                result = api.json("/v1/branches/" + room + "/recall", target);
            } catch (B6Client.Failure failure) {
                if (queued == null || !turn.isEmpty() || !"recall_turn_missing".equals(failure.code)) throw failure;
            }
        }

        String recalledTurn = result == null ? turn : result.getString("turn_id");
        JSONObject history = cached("history:" + room);
        JSONArray items = history.optJSONArray("items");
        var remaining = new JSONArray();
        for (int i = 0; items != null && i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (!recalledTurn.isEmpty() && recalledTurn.equals(item.optString("turn_id"))) continue;
            remaining.put(item);
        }
        history.put("items", remaining);
        JSONObject latest = cached("presentation:" + room);
        database.runInTransaction(() -> {
            if (!request.isEmpty()) store.remove(request);
            cache("history:" + room, history);
            if (!recalledTurn.isEmpty() && recalledTurn.equals(latest.optString("turnId")))
                cache("presentation:" + room, new JSONObject());
        });
        return result != null;
    }

    void cancel(String branch) { run(() -> {
        var turns = store.turns(scope, branch);
        for (var turn : turns) {
            if (turn.state.equals("failed")) { store.remove(turn.requestId); continue; }
            if (turn.turnId != null) api.json("/v1/turns/" + turn.turnId + "/cancel", new JSONObject());
            else if (turn.revision < 0) store.remove(turn.requestId);
            else {
                submit(turn);
                api.json("/v1/turns/" + turn.turnId + "/cancel", new JSONObject());
            }
        }
        post(() -> listener.changed(branch, ""));
    }); }

    private void pump() {
        if (closed) return;
        var activeBranches = new java.util.HashSet<String>();
        for (var turn : store.pending(scope)) {
            if (closed) return;
            if (turn.turnId == null && activeBranches.contains(turn.branchId) && !turn.interrupt) continue;
            activeBranches.add(turn.branchId);
            try {
                if (turn.turnId == null) submit(turn);
                if (streaming.add(turn.requestId)) streams.execute(() -> follow(turn));
            } catch (B6Client.Failure error) {
                if (error.code.equals("revision_conflict")) {
                    turn.revision = -1;
                    store.save(turn);
                } else if (error.status >= 400 && error.status < 500 && error.status != 401 && error.status != 429
                        && !error.code.equals("branch_busy")) {
                    turn.state = "failed";
                    turn.error = error.code;
                    store.save(turn);
                    post(() -> listener.changed(turn.branchId, turn.characterId));
                }
                report(error);
            } catch (Exception error) { report(error); }
        }
    }

    private void submit(HostDatabase.Turn turn) throws Exception {
        if (turn.revision < 0) {
            turn.revision = api.json("/v1/branches/" + turn.branchId, null).getLong("revision");
            store.save(turn);
        }
        JSONObject body = new JSONObject().put("client_request_id", turn.requestId).put("text", turn.text)
                .put("expected_branch_revision", turn.revision).put("speech", turn.speech).put("interrupt", turn.interrupt);
        if (turn.speech) body.put("sentence_speech", true);
        JSONObject presentation = cached("face:" + turn.requestId);
        Object world = presentation.remove("world_book");
        if (world != null) body.put("world_book", world);
        if (presentation.length() > 0) body.put("presentation", presentation);
        if ("image".equals(presentation.optString("kind"))) {
            String path = store.read(scope, "media:" + presentation.optString("localKey"));
            try {
                if (path == null) throw new IOException("image_missing");
                if (api instanceof PhoneClient) body.put("input_image_path", path);
                else body.put("input_image", ChatImages.modelInput(path));
            } catch (IOException | RuntimeException error) {
                throw new B6Client.Failure(422, context.getString(R.string.chat_attachment_unreadable));
            }
        }
        String path = "/v1/branches/" + turn.branchId + "/turns";
        JSONObject receipt;
        try {
            receipt = api.json(path, body);
        } catch (B6Client.Failure failure) {
            if (failure.status != 422 || !"invalid_request".equals(failure.code)
                    || body.remove("sentence_speech") == null) throw failure;
            receipt = api.json(path, body);
        }
        turn.turnId = receipt.getString("turn_id");
        store.save(turn);
        post(() -> listener.accepted(turn.branchId, turn.turnId, turn.requestId));
    }

    private void follow(HostDatabase.Turn turn) {
        JSONObject status = null;
        try {
            try {
                api.events(turn.turnId, turn.cursor, (cursor, type, data) -> event(turn, cursor, type, new JSONObject(data)));
            } catch (IOException error) {
                if (closed) return;
            }
            if (!closed) status = api.json("/v1/turns/" + turn.turnId, null);
        } catch (Exception error) { report(error); }
        finally {
            var saved = status;
            if (!closed) run(() -> {
                try { if (saved != null) finishTurn(turn, saved); }
                finally { streaming.remove(turn.requestId); }
            });
        }
    }

    private boolean event(HostDatabase.Turn turn, long cursor, String type, JSONObject event) {
        if (closed) return false;
        boolean showDelta = type.equals("delta")
                && (api instanceof PhoneClient || PhoneClient.streamingReplies(context, turn.characterId));
        switch (type) {
            case "delta":
                if (showDelta) {
                    String chunk = event.optString("text");
                    turn.partial = event.optBoolean("replace") ? chunk : turn.partial + chunk;
                }
                break;
            case "behavior": if (event.optInt("version") == 1) turn.behavior = event.toString(); break;
            case "speech": turn.speechId = event.optString("job_id", null); break;
            default: break;
        }
        turn.cursor = cursor;
        if (store.update(turn) == 0) return false;
        if (type.equals("accepted") || type.equals("status")) {
            post(() -> listener.status(event.optString("status").equals("degraded") ? context.getString(R.string.shell_reply_fallback) : context.getString(R.string.shell_reply_generating)));
        }
        if (showDelta) post(() -> listener.changed(turn.branchId, turn.characterId));
        return !(type.equals("done") || type.equals("error"));
    }

    private void finishTurn(HostDatabase.Turn turn, JSONObject status) throws Exception {
        if (store.find(scope, turn.requestId) == null) return;
        var state = status.getString("status");
        if (state.equals("queued") || state.equals("running")) return;
        refreshHistory(turn.branchId);
        if (state.equals("completed") && status.getJSONArray("messages").length() > 1) {
            JSONObject reply = status.getJSONArray("messages").getJSONObject(1);
            String spoken = SpeechExpression.spokenText(reply);
            var sentences = SpeechExpression.split(spoken, 0, true);
            String speechId = status.isNull("speech_job_id") ? turn.speechId : status.getString("speech_job_id");
            var result = new JSONObject().put("characterId", turn.characterId).put("turnId", turn.turnId)
                    .put("turnSeq", status.getLong("turn_seq"))
                    .put("speechId", speechId)
                    .put("speechRequested", turn.speech && !sentences.isEmpty())
                    .put("speechMessageId", reply.optString("id"))
                    .put("speechChunked", sentences.size() > 1);
            if (turn.behavior != null) result.put("behavior", new JSONObject(turn.behavior));
            if (result.getLong("turnSeq") >= cached("presentation:" + turn.branchId).optLong("turnSeq")) {
                cache("presentation:" + turn.branchId, result);
                post(() -> listener.presentation(turn.branchId, result));
            }
        }
        store.remove(turn.requestId);
        var changes = status.optJSONArray("state_changes");
        post(() -> {
            listener.changed(turn.branchId, turn.characterId);
            if (state.equals("completed") && changes != null && changes.length() > 0)
                listener.stateChanged(turn.branchId, changes);
            if (state.equals("completed")) listener.status(context.getString(R.string.shell_synced));
            else if ("chat_attachment_model_rejected".equals(status.optString("error_code")))
                listener.status(context.getString(R.string.chat_attachment_model_rejected));
            else if ("chat_attachment_unreadable".equals(status.optString("error_code")))
                listener.status(context.getString(R.string.chat_attachment_unreadable));
            else listener.status(state.equals("failed") ? status.optString("error_code", context.getString(R.string.shell_reply_failed)) : context.getString(R.string.shell_reply_stopped));
        });
    }

    @Override public void close() {
        closed = true;
        if (api instanceof PhoneClient phone) phone.removeSelfieListener(selfieListener);
        jobs.shutdownNow();
        streams.shutdownNow();
        new Thread(() -> {
            try {
                jobs.awaitTermination(20, TimeUnit.SECONDS);
                streams.awaitTermination(20, TimeUnit.SECONDS);
                database.close();
            } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
        }, "B7 database close").start();
    }
}
