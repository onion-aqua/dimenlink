package com.campusshowcase.host;

import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

final class RollingStory implements AutoCloseable {
    interface Synthesize { StorySpeech.Voice line(String scriptId, JSONObject node) throws Exception; }

    private static final int SPEECH_WORKERS = 3;
    private final Path storage;
    private final AgentHttp.Control control;
    private final Synthesize synthesize;
    private final Consumer<RollingStory> startPlayer;
    private final long started = SystemClock.elapsedRealtime();
    private final java.util.concurrent.ExecutorService speech = Executors.newFixedThreadPool(SPEECH_WORKERS);
    private final ArrayList<Line> lines = new ArrayList<>();
    private OnDeviceStoryCompiler.Result draft;
    private Path directory;
    private String scriptId, revisionId;
    private int openingTarget = Integer.MAX_VALUE, publishedLines;
    private boolean handedOff, playerReleased, writerClosed, sourceComplete;
    private Exception writeFailure;
    private volatile StoryPackageStore.Version version;

    private static final class Line {
        final JSONObject node;
        Future<?> job;
        boolean ready;
        StorySpeech.Voice voice;

        Line(JSONObject node) { this.node = node; }
    }

    RollingStory(Path storage, AgentHttp.Control control, Synthesize synthesize, Consumer<RollingStory> startPlayer) {
        this.storage = storage;
        this.control = control;
        this.synthesize = synthesize;
        this.startPlayer = startPlayer;
    }

    long elapsedMs() { return SystemClock.elapsedRealtime() - started; }
    String scriptId() { return scriptId; }
    String revisionId() { return revisionId; }
    String instanceId() { return scriptId + "_" + revisionId; }
    StoryPackageStore.Version version() { return version; }

    JSONObject playbackScript() throws Exception {
        return StoryPackageValidation.json(directory.resolve("story.json")).getJSONObject("script");
    }

    synchronized boolean resetBeforePlayback() {
        if (handedOff) return false;
        for (Line line : lines)
            if (line.job != null) line.job.cancel(true);
        lines.clear();
        draft = null;
        openingTarget = Integer.MAX_VALUE;
        return true;
    }

    synchronized void offer(OnDeviceStoryCompiler.Result next, int plannedLines, boolean complete) throws Exception {
        control.check();
        if (writeFailure != null) throw writeFailure;
        var nodes = next.script().getJSONArray("nodes");
        int count = nodes.length() - 1;
        if (count < lines.size()) throw new IOException("剧情前段发生变化");
        if (scriptId == null) {
            scriptId = next.script().getString("scriptId");
            revisionId = next.generation().getString("revisionId");
        }
        next.script().put("scriptId", scriptId);
        next.generation().put("scriptId", scriptId).put("revisionId", revisionId);
        if (lines.isEmpty()) Log.i("CampusB7", "STORY_ROLLING_FIRST_LINE ms=" + elapsedMs());
        draft = next;
        sourceComplete = complete;
        if (complete) openingTarget = Math.min(openingTarget, count);
        else if (plannedLines >= count && plannedLines <= 24)
            openingTarget = (plannedLines * 7 + 9) / 10;
        for (int i = lines.size(); i < count; i++) {
            var line = new Line(nodes.getJSONObject(i));
            lines.add(line);
            if (!"dialogue".equals(line.node.optString("type"))) line.ready = true;
            else line.job = speech.submit(() -> prepare(line));
        }
        publishReady();
    }

    private void prepare(Line line) {
        StorySpeech.Voice voice;
        try { voice = synthesize.line(scriptId, line.node); }
        catch (Exception error) {
            if (control.isCancelled() || Thread.currentThread().isInterrupted()) return;
            Log.w("CampusB7", "STORY_ROLLING_VOICE_FAILED " + error.getClass().getSimpleName());
            voice = null;
        }
        synchronized (this) {
            if (writerClosed || !lines.contains(line) || control.isCancelled()) return;
            line.voice = voice;
            line.ready = true;
            try { publishReady(); }
            catch (Exception error) { writeFailure = error; }
            notifyAll();
        }
    }

    private void publishReady() throws Exception {
        if (playerReleased || draft == null || lines.size() < openingTarget) return;
        int count = 0;
        while (count < lines.size() && lines.get(count).ready) count++;
        if (count <= publishedLines || !handedOff && count < openingBuffer()) return;
        if (handedOff && sourceComplete && count == lines.size()) return;
        write(count, false, false);
        if (handedOff) return;
        handedOff = true;
        Log.i("CampusB7", "STORY_ROLLING_OPEN ms=" + elapsedMs() + " controls=" + lines.size() +
                " buffer=" + count + " target=" + openingTarget);
        startPlayer.accept(this);
    }

    private int openingBuffer() {
        int spoken = 0;
        for (int i = 0; i < lines.size(); i++)
            if ("dialogue".equals(lines.get(i).node.optString("type")) && ++spoken == 2) return i + 1;
        return lines.size();
    }

    synchronized StoryPackageStore.Version finish(StoryPackageStore store, boolean shortened) throws Exception {
        if (draft == null || shortened && !handedOff) return null;
        while (lines.stream().anyMatch(line -> !line.ready)) {
            control.check();
            if (writeFailure != null) throw writeFailure;
            wait(250);
        }
        control.check();
        if (writeFailure != null) throw writeFailure;
        Log.i("CampusB7", "STORY_ROLLING_VOICE_DONE ms=" + elapsedMs() + " lines=" + lines.size());
        var complete = copy(lines.size(), true);
        var waves = StorySpeech.attach(complete, voices(lines.size()), false);
        if (shortened) complete.generation().put("continuationIncomplete", true);
        version = store.saveGenerated(complete.script(), complete.generation(), waves);
        if (handedOff && !playerReleased) write(complete, waves, lines.size(), true, shortened);
        Log.i("CampusB7", "STORY_ROLLING_SAVED ms=" + elapsedMs() + " voices=" + version.audioCount);
        return version;
    }

    synchronized void endWithAvailableLines() {
        if (!handedOff || playerReleased || publishedLines == 0) return;
        try { write(publishedLines, true, true); }
        catch (Exception error) { Log.w("CampusB7", "STORY_ROLLING_FINISH_FAILED " + error.getClass().getSimpleName()); }
    }

    private Map<String, StorySpeech.Voice> voices(int count) {
        var voices = new HashMap<String, StorySpeech.Voice>();
        for (int i = 0; i < count; i++) {
            var line = lines.get(i);
            if (line.voice != null) voices.put(line.node.optString("nodeId"), line.voice);
        }
        return voices;
    }

    private OnDeviceStoryCompiler.Result copy(int count, boolean complete) throws Exception {
        var script = new JSONObject(draft.script().toString());
        var metadata = new JSONObject(draft.generation().toString());
        var nodes = script.getJSONArray("nodes");
        if (count < lines.size() || !complete) {
            var prefix = new JSONArray();
            var ids = new HashSet<String>();
            for (int i = 0; i < count; i++) {
                var node = nodes.getJSONObject(i);
                prefix.put(node);
                ids.add(node.getString("nodeId"));
            }
            var last = prefix.getJSONObject(count - 1);
            if (complete) {
                last.put("nextNodeId", "generated:end");
                double end = last.getDouble("sourceTimeSeconds") + last.getDouble("durationSeconds") + .74
                        + last.getJSONObject("data").optInt("directorPauseAfterMs") / 1000.0;
                prefix.put(new JSONObject().put("nodeId", "generated:end").put("type", "end")
                        .put("branchScope", "root").put("sourceTimeSeconds", end));
            } else last.remove("nextNodeId");
            script.put("nodes", prefix);
            var tracks = script.getJSONArray("tracks");
            var prefixTracks = new JSONArray();
            for (int i = 0; i < tracks.length(); i++) {
                var track = tracks.getJSONObject(i);
                var event = track.getJSONArray("events").getJSONObject(0);
                var data = event.optJSONObject("data");
                String anchor = data == null ? "" : data.optString("dialogueAnchorNodeId");
                if (anchor.isEmpty() || ids.contains(anchor)) prefixTracks.put(track);
                if (complete && anchor.equals(last.optString("nodeId")) && "story_exit".equals(event.optString("operation"))) {
                    var end = prefix.getJSONObject(prefix.length() - 1);
                    end.put("sourceTimeSeconds", Math.max(end.getDouble("sourceTimeSeconds"),
                            event.getDouble("startSeconds") + event.getDouble("durationSeconds") + .25));
                }
            }
            script.put("tracks", prefixTracks);
        }
        return new OnDeviceStoryCompiler.Result(script, metadata, draft.languages());
    }

    private void write(int count, boolean complete, boolean shortened) throws Exception {
        var snapshot = copy(count, complete);
        var audio = StorySpeech.attach(snapshot, voices(count), false);
        write(snapshot, audio, count, complete, shortened);
    }

    private void write(OnDeviceStoryCompiler.Result snapshot, Map<String, byte[]> audio, int count,
                       boolean complete, boolean shortened) throws Exception {
        if (directory == null) {
            directory = storage.resolve(".rolling-" + revisionId);
            Files.createDirectories(directory.resolve("voice"));
        }
        for (var wave : audio.entrySet()) {
            Path file = directory.resolve("voice").resolve(wave.getKey() + ".wav");
            if (!Files.exists(file)) Files.write(file, wave.getValue());
        }
        var document = new JSONObject().put("script", snapshot.script()).put("complete", complete)
                .put("shortened", shortened);
        Path writing = directory.resolve("story.next");
        Files.write(writing, document.toString().getBytes(StandardCharsets.UTF_8));
        Files.move(writing, directory.resolve("story.json"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        publishedLines = count;
    }

    synchronized void releasePlayer() {
        playerReleased = true;
        if (writerClosed) cleanDirectory();
    }

    @Override public synchronized void close() {
        writerClosed = true;
        speech.shutdownNow();
        if (!handedOff || playerReleased) cleanDirectory();
    }

    private void cleanDirectory() {
        if (directory == null) return;
        try { StoryPackageStore.deleteTree(directory); }
        catch (IOException error) { Log.w("CampusB7", "STORY_ROLLING_CLEANUP_FAILED"); }
    }
}
