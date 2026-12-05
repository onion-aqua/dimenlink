package com.campusshowcase.host;

import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class CallSession implements AutoCloseable {
    interface Listener {
        void status(String text);
        void transcript(String user, String reply);
        void play(File wav, Runnable started);
        /** Detach the stopped player's completion listener before starting another clip. */
        void stopAudio();
        void branch(String roomId);
        default void behavior(String turnId, String phase, JSONObject behavior) {}
        default void textBehavior(String turnId, JSONObject behavior) { behavior(turnId, VideoCallPerformance.START, behavior); }
        default void clearBehavior() {}
        default void finishBehavior(String turnId) {}
        default void inputWaiting(boolean waiting) {}
    }

    private static final class Clip {
        final int sourceStart, sourceEnd;
        File wav;
        boolean playing;
        boolean started;

        Clip(int sourceStart, int sourceEnd) {
            this.sourceStart = sourceStart;
            this.sourceEnd = sourceEnd;
        }
    }

    private record Input(String text, JSONObject presentation, String attachmentPath) {}

    private static final class Turn {
        final String text, voice, outfit;
        final Input input;
        final boolean video;
        final java.util.List<String> recentActions;
        final ArrayDeque<SpeechExpression.Segment> sentences = new ArrayDeque<>();
        final ArrayDeque<Clip> window = new ArrayDeque<>();
        final Set<String> speechJobs = ConcurrentHashMap.newKeySet();
        String id;
        String spoken;
        int spokenLength;
        JSONObject behavior;
        boolean playbackStarted, behaviorDispatched;
        boolean middleReached, endReached;
        boolean positionedSpeech;
        int firstSpeechEnd;
        long cursor;
        int nextSegment;
        boolean degraded, streamDone;

        Turn(Input input, String voice, boolean video, String outfit, java.util.List<String> recentActions) {
            this.input = input;
            this.text = input.text();
            this.voice = voice;
            this.video = video;
            this.outfit = outfit;
            this.recentActions = recentActions;
        }
    }

    private final B6Client api;
    private final String characterId, label;
    private boolean video;
    private final String createId = UUID.randomUUID().toString();
    private final File cacheDir;
    private final Listener listener;
    private final Executor main;
    // Serialize remote mutations so cancel includes late POST receipts and precedes the next turn.
    private final ExecutorService commands = Executors.newSingleThreadExecutor();
    private final ExecutorService reads = Executors.newCachedThreadPool();
    private final ArrayDeque<Input> pending = new ArrayDeque<>();
    private final Set<String> playedActions = new java.util.LinkedHashSet<>();
    private String branchId, voice, videoOutfit = "";
    private boolean callRequest = true;
    private org.json.JSONObject worldBook;
    private volatile Turn active;
    private boolean closed;

    CallSession(B6Client api, String characterId, String branchId, String label, boolean video, File cacheDir, Listener listener) {
        this(api, characterId, branchId, label, video, cacheDir, listener, new Handler(Looper.getMainLooper())::post);
    }

    CallSession(B6Client api, String characterId, String branchId, String label, boolean video, File cacheDir, Listener listener,
                Executor main) {
        this.api = api;
        this.characterId = characterId;
        this.branchId = branchId == null ? "" : branchId.trim();
        this.label = label == null || label.trim().isEmpty() ? "日常对话" : label;
        this.video = video;
        this.cacheDir = cacheDir;
        this.listener = listener;
        this.main = main;
    }

    void setWorldBook(JSONObject book) { worldBook = book; }

    synchronized void utterance(String text) {
        utterance(text, null, null);
    }

    synchronized void upgradeToVideo() { video = true; }

    synchronized void videoOutfitReady(String outfit) { videoOutfit = outfit; }

    synchronized boolean isWaitingForInput() { return !closed && active == null && pending.isEmpty(); }

    synchronized void utterance(String text, JSONObject presentation, String attachmentPath) {
        if (closed || text == null || text.trim().isEmpty()) return;
        pending.add(new Input(text.trim(), presentation, attachmentPath));
        nextTurn();
    }

    private void nextTurn() {
        if (closed || active != null || pending.isEmpty()) return;
        Turn turn = new Turn(pending.remove(), voice, video, videoOutfit, java.util.List.copyOf(playedActions));
        playedActions.clear();
        active = turn;
        onTurn(turn, () -> {
            listener.inputWaiting(false);
            listener.status("正在回复…");
        });
        work(commands, turn, () -> submit(turn));
    }

    private void submit(Turn turn) throws Exception {
        if (branchId.isEmpty()) {
            var branch = api.json("/v1/branches", new JSONObject().put("character_id", characterId)
                    .put("label", label).put("client_request_id", createId));
            String room = branchId = branch.getString("id");
            main.execute(() -> {
                synchronized (this) { if (!closed) listener.branch(room); }
            });
        }
        if (active != turn) return;
        String path = "/v1/branches/" + branchId;
        long revision = api.json(path, null).getLong("revision");
        if (active != turn) return;
        var body = new JSONObject().put("client_request_id", UUID.randomUUID().toString()).put("text", turn.text)
                .put("expected_branch_revision", revision).put("speech", turn.voice == null)
                .put("sentence_speech", true);
        if (callRequest) body.put("call", true);
        if (worldBook != null) body.put("world_book", worldBook);
        if (turn.input.presentation() != null) {
            var face = new JSONObject(turn.input.presentation().toString());
            String mime = face.optString("mime");
            face.remove("mime");
            body.put("presentation", face);
            String location = turn.input.attachmentPath();
            if (location != null && "file".equals(face.optString("kind"))) {
                body.put("text", ChatDocument.prompt(turn.text, face.optString("name"), location, mime));
            } else if (location != null && "image".equals(face.optString("kind"))) {
                if (api instanceof PhoneClient) body.put("input_image_path", location);
                else body.put("input_image", ChatImages.modelInput(location));
            }
        }
        if (turn.video) {
            body.put("call_type", VideoCallPerformance.CALL_TYPE);
            if (api instanceof PhoneClient && !turn.outfit.isEmpty()) body.put("call_outfit_id", turn.outfit);
            if (!turn.recentActions.isEmpty()) body.put("recent_call_actions", new JSONArray(turn.recentActions));
        }
        while (true) {
            try {
                turn.id = postWithReceiptRetry(path + "/turns", body).getString("turn_id");
                break;
            } catch (B6Client.Failure failure) {
                if (failure.status != 422 || !"invalid_request".equals(failure.code) || active != turn) throw failure;
                if (body.remove("sentence_speech") != null) continue;
                if (body.remove("call") == null) throw failure;
                callRequest = false;
            }
        }
        onTurn(turn, () -> work(reads, turn, () -> follow(turn)));
    }

    synchronized void actionPlayed(String action) {
        playedActions.add(action);
        if (playedActions.size() > 3) playedActions.remove(playedActions.iterator().next());
    }

    private JSONObject postWithReceiptRetry(String path, JSONObject body) throws Exception {
        try {
            return api.json(path, body);
        } catch (B6Client.Failure rejected) {
            throw rejected;
        } catch (IOException | JSONException lostReceipt) {
            return api.json(path, body);
        }
    }

    private void follow(Turn turn) throws Exception {
        readEvents(turn);
        JSONObject result = poll(turn, "/v1/turns/" + turn.id, null);
        if (result == null || active != turn) return;
        JSONObject assistant = assistantMessage(result.getJSONArray("messages"));
        if (turn.video) turn.behavior = result.optJSONObject("behavior");
        String reply = assistant.getString("content");
        JSONObject presentation = assistant.optJSONObject("presentation");
        ReplyLanguages languages = ReplyLanguages.read(result.optJSONObject("reply_languages"));
        String caption = languages.callCaption(reply, presentation);
        String ttsText = ReplyLanguages.text(presentation, "tts_text");
        String spoken = SpeechExpression.spokenText(assistant);
        if (ttsText.isEmpty() && languages.separateSpeech()) spoken = "";
        int firstEnd = result.optInt("speech_first_end", 0);
        turn.firstSpeechEnd = firstEnd > 0 && firstEnd <= spoken.codePointCount(0, spoken.length())
                ? spoken.offsetByCodePoints(0, firstEnd) : VideoCallPerformance.firstSpeechEnd(spoken, turn.behavior);
        turn.positionedSpeech = api instanceof PhoneClient
                || firstEnd > 0
                || hasSentenceTimeline(turn)
                || !ttsText.isEmpty()
                || presentation != null && presentation.optJSONArray("speech_cues") != null;
        String jobId = result.isNull("speech_job_id") ? null : result.getString("speech_job_id");
        if (turn.voice != null && !turn.streamDone && !turn.degraded) readEvents(turn);
        String spokenText = spoken;
        onTurn(turn, () -> prepareReply(turn, caption, spokenText, jobId));
    }

    private void readEvents(Turn turn) throws Exception {
        try {
            api.events(turn.id, turn.cursor, (cursor, type, data) -> {
                if (active != turn) return false;
                if ("status".equals(type) && new JSONObject(data).has("degraded")) turn.degraded = true;
                turn.cursor = cursor;
                turn.streamDone = "done".equals(type);
                return !turn.streamDone && !"error".equals(type);
            });
        } catch (IOException streamEnded) {
            // The turn endpoint retains the committed transcript after a stream disconnect.
        }
    }

    private void prepareReply(Turn turn, String caption, String spoken, String jobId) {
        listener.transcript(turn.text, caption);
        if (active != turn) return;
        turn.spoken = spoken;
        turn.spokenLength = spoken.codePointCount(0, spoken.length());
        if (jobId != null) {
            turn.speechJobs.add(jobId);
            work(reads, turn, () -> loadLinkedSpeech(turn, spoken, jobId));
        } else if (turn.voice != null && turn.streamDone && !turn.degraded && !spoken.isEmpty()) {
            queueSpeechSegments(turn, 0);
            fillWindow(turn);
        } else {
            if (video && turn.behavior != null) listener.textBehavior(turn.id, turn.behavior);
            finish("本轮仅显示文字");
        }
    }

    private void loadLinkedSpeech(Turn turn, String spoken, String jobId) throws Exception {
        JSONObject first = api.json("/v1/speech/jobs/" + jobId, null);
        String selectedVoice = first.isNull("voice_profile_id") ? null : first.getString("voice_profile_id");
        String status = first.getString("status");
        if ("failed".equals(status) || "cancelled".equals(status)) throw new IOException("语音生成未完成");
        onTurn(turn, () -> {
            voice = selectedVoice;
            turn.nextSegment = 1;
            queueSpeechSegments(turn, turn.firstSpeechEnd);
            Clip clip = new Clip(0, spoken.codePointCount(0, turn.firstSpeechEnd));
            turn.window.add(clip);
            fetch(turn, clip, jobId, first);
            fillWindow(turn);
        });
    }

    private static boolean hasSentenceTimeline(Turn turn) {
        return turn.behavior != null && turn.behavior.optJSONArray(VideoCallPerformance.SENTENCE_TIMELINE) != null;
    }

    private static void queueSpeechSegments(Turn turn, int offset) {
        turn.sentences.addAll(VideoCallPerformance.speechSegments(turn.spoken, offset, turn.behavior));
    }

    private static JSONObject assistantMessage(JSONArray messages) throws Exception {
        for (int i = 0; i < messages.length(); i++) {
            JSONObject message = messages.getJSONObject(i);
            if ("assistant".equals(message.optString("role")) && !message.optBoolean("deleted")
                    && !message.getString("content").trim().isEmpty()) return message;
        }
        throw new IOException("本轮没有可读回复");
    }

    private void fillWindow(Turn turn) {
        Clip head = turn.window.peek();
        int capacity = SpeechExpression.START_BUFFER + (head != null && head.playing ? 1 : 0);
        while (turn.window.size() < capacity && !turn.sentences.isEmpty()) {
            var sentence = turn.sentences.remove();
            int segmentIndex = turn.nextSegment++;
            String selectedVoice = voice;
            int sourceStart = turn.spoken.codePointCount(0, sentence.start());
            Clip clip = new Clip(sourceStart, sourceStart + sentence.text().codePointCount(0, sentence.text().length()));
            turn.window.add(clip);
            work(commands, turn, () -> {
                var body = new JSONObject().put("text", sentence.text())
                        .put("voice_profile_id", selectedVoice).put("turn_id", turn.id)
                        .put("segment_index", segmentIndex);
                if (turn.positionedSpeech) body.put("source_start", clip.sourceStart);
                JSONObject job = postWithReceiptRetry("/v1/speech/jobs", body);
                String id = job.getString("id");
                if (!"completed".equals(job.getString("status"))) turn.speechJobs.add(id);
                onTurn(turn, () -> fetch(turn, clip, id, job));
            });
        }
    }

    private void fetch(Turn turn, Clip clip, String jobId, JSONObject receipt) {
        work(reads, turn, () -> {
            JSONObject state = api instanceof PhoneClient phone && PhoneClient.pending(receipt)
                    ? phone.awaitSpeech(jobId) : receipt;
            JSONObject job = poll(turn, "/v1/speech/jobs/" + jobId, state);
            if (job == null || active != turn) return;
            turn.speechJobs.remove(jobId);
            String asset = job.getString("asset_id");
            File file = File.createTempFile("call-", ".wav", cacheDir);
            try {
                api.audio(asset, file);
                VoiceNoteWav.finishStreamedHeader(file);
                main.execute(() -> {
                    synchronized (this) {
                        if (active != turn) { file.delete(); return; }
                        clip.wav = file;
                        playHead(turn);
                    }
                });
            } catch (Exception error) {
                file.delete();
                throw error;
            }
        });
    }

    private JSONObject poll(Turn turn, String path, JSONObject state) throws Exception {
        while (active == turn) {
            if (state == null) state = api.json(path, null);
            switch (state.getString("status")) {
                case "queued": case "running":
                    Thread.sleep(300);
                    state = null;
                    break;
                case "completed": return state;
                default: throw new IOException(state.optString("error_code", "生成未完成"));
            }
        }
        return null;
    }

    private void playHead(Turn turn) {
        Clip head = turn.window.peek();
        if (head == null || head.wav == null || head.playing) return;
        if (!turn.playbackStarted) {
            int needed = Math.min(SpeechExpression.START_BUFFER, turn.window.size() + turn.sentences.size());
            for (Clip clip : turn.window) {
                if (clip.wav == null) return;
                if (--needed == 0) break;
            }
            if (needed > 0) return;
        }
        listener.status("正在播放");
        if (active != turn) return;
        turn.playbackStarted = true;
        head.playing = true;
        fillWindow(turn);
        listener.play(head.wav, () -> {
            synchronized (this) {
                if (active != turn || turn.window.peek() != head || head.started) return;
                head.started = true;
                if (!turn.behaviorDispatched) dispatchBehavior(turn);
                else if (hasSentenceTimeline(turn)) dispatchSentence(turn, head.sourceStart);
            }
        });
    }

    synchronized void playbackDone() {
        Turn turn = active;
        if (turn == null || turn.window.isEmpty() || !turn.window.peek().playing) return;
        turn.window.remove().wav.delete();
        fillWindow(turn);
        onTurn(turn, () -> {
            if (turn.window.isEmpty()) {
                if (video) listener.finishBehavior(turn.id);
                finish("正在聆听");
            } else playHead(turn);
        });
    }

    private void finish(String status) {
        active = null;
        listener.status(status);
        nextTurn();
        if (isWaitingForInput()) listener.inputWaiting(true);
    }

    private void dispatchBehavior(Turn turn) {
        if (!video || turn.behavior == null || turn.behaviorDispatched) return;
        turn.behaviorDispatched = true;
        listener.behavior(turn.id, VideoCallPerformance.START, turn.behavior);
    }

    synchronized void playbackProgress(int positionMs, int durationMs) {
        Turn turn = active;
        if (!video || turn == null || !turn.behaviorDispatched || hasSentenceTimeline(turn)
                || durationMs <= 0 || turn.spokenLength == 0 || turn.endReached) return;
        Clip head = turn.window.peek();
        if (head == null || !head.started) return;
        if (head.sourceStart == 0 && head.sourceEnd == turn.spokenLength && durationMs < 2000) return;
        double clipProgress = (double) positionMs / durationMs;
        double progress = (head.sourceStart + clipProgress * (head.sourceEnd - head.sourceStart)) / turn.spokenLength;
        if (!turn.middleReached && progress >= .40) {
            turn.middleReached = true;
            dispatchPhase(turn, VideoCallPerformance.MIDDLE);
        }
        if (active == turn && progress >= .75) {
            turn.endReached = true;
            dispatchPhase(turn, VideoCallPerformance.END);
        }
    }

    private void dispatchSentence(Turn turn, int sourceStart) {
        JSONArray events = turn.behavior.optJSONArray(VideoCallPerformance.SENTENCE_TIMELINE);
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.optJSONObject(i);
            if (event != null && event.optInt("source_start", -1) == sourceStart) {
                listener.behavior(turn.id, "sentence:" + sourceStart, event);
                return;
            }
        }
    }

    private void dispatchPhase(Turn turn, String phase) {
        JSONArray events = turn.behavior.optJSONArray("timeline");
        for (int i = 0; events != null && i < events.length(); i++) {
            JSONObject event = events.optJSONObject(i);
            if (event != null && phase.equals(event.optString("at"))) {
                listener.behavior(turn.id, phase, event);
                return;
            }
        }
    }

    synchronized void interrupt() {
        if (closed) return;
        pending.clear();
        boolean hadActive = active != null;
        discard(true);
        main.execute(() -> {
            synchronized (this) {
                if (!closed && active == null) {
                    if (video && !hadActive) listener.clearBehavior();
                    listener.status("正在聆听");
                    listener.inputWaiting(true);
                }
            }
        });
    }

    private void discard(boolean interrupted) {
        Turn turn = active;
        if (turn == null) return;
        active = null;
        commands.execute(() -> {
            if (turn.id != null) cancel("/v1/turns/" + turn.id);
            for (String job : turn.speechJobs) cancel("/v1/speech/jobs/" + job);
        });
        main.execute(() -> {
            if (video && (interrupted || turn.behaviorDispatched)) listener.clearBehavior();
            listener.stopAudio();
            for (Clip clip : turn.window) if (clip.wav != null) clip.wav.delete();
            if (isWaitingForInput()) listener.inputWaiting(true);
        });
    }

    private void cancel(String path) {
        try { api.json(path + "/cancel", new JSONObject()); }
        catch (Exception error) {
            main.execute(() -> {
                synchronized (this) { if (!closed && active == null) listener.status("服务端取消未确认"); }
            });
        }
    }

    private void onTurn(Turn turn, Runnable task) {
        main.execute(() -> {
            synchronized (this) { if (active == turn) task.run(); }
        });
    }

    private interface Work { void run() throws Exception; }

    private void work(Executor executor, Turn turn, Work task) {
        executor.execute(() -> {
            if (active != turn) return;
            try { task.run(); }
            catch (Exception error) {
                onTurn(turn, () -> {
                    // Speech work starts after prepareReply has published the transcript.
                    boolean textOnly = video && turn.spoken != null && turn.behavior != null && !turn.behaviorDispatched;
                    discard(false);
                    if (textOnly) {
                        listener.textBehavior(turn.id, turn.behavior);
                        listener.status("本轮仅显示文字");
                    } else {
                        listener.status(error instanceof B6Client.Failure failure ? failure.code : "通话请求未完成");
                    }
                    nextTurn();
                });
            }
        });
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        pending.clear();
        discard(true);
        commands.shutdown();
        reads.shutdownNow();
    }
}
