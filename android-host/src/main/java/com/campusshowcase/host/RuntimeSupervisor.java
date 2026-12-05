package com.campusshowcase.host;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Intent;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.util.UUID;
import org.json.JSONObject;

final class RuntimeSupervisor {
    static final int OPEN = 73;
    interface Listener {
        void status(String value);
        void play();
        /** On the host main thread: toggle mute, toggle speaker, or end the call. */
        default void callControl(String command) {}
        default void callInput(String command, String text) {}
        default void callReady(String outfitId) {}
        default void callActionPlayed(String action) {}
        default void storyCatalogChanged() {}
        default void stageDownload(int percent, boolean packaged) {}
    }

    private final Activity activity;
    private final Listener listener;
    private final WorldEncounter encounter;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Messenger channel;
    private int pid;
    private android.os.IBinder.DeathRecipient processDeath;
    private long started, restoreStarted;
    private boolean opening, ready, closing, restoreHadSnapshot;
    private String key, character, modelId;
    private String outfitId, callState, storyScript;
    private StoryPackageStore storyStore;
    private StoryPackageStore.Version storyVersion;
    private RollingStory rollingStory;
    private LivingWorld.CallSetting callSetting;
    private JSONObject callControls;
    private JSONObject pendingCallBehavior;
    private String presentedCallTurn;
    private String callTranscript = "";
    private boolean call, wardrobe, hangupSent, callInputWaiting;
    private WorldScenes.Group explorationPlace;
    private WorldScenes.Scene explorationScene;
    private boolean callActivityReturned;
    private Runnable afterCallClosed;
    private JSONObject behavior;
    private final Runnable deadline;
    private WorldScope presentationScope;
    private CancellationSignal stageDownload;
    private String remoteStageRelease = "";
    private String packagedStageDirectory;

    RuntimeSupervisor(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        encounter = new WorldEncounter(activity, packet -> { if (channel != null && !closing) send(packet); });
        deadline = () -> fail(storyScript != null ? activity.getString(R.string.story_unavailable)
                : wardrobe ? roomUnavailable() : "角色展台响应超时，已返回聊天");
    }

    void open(String scope, String branch, String character, String modelId, JSONObject latest) {
        launch(scope, branch, character, modelId, null, null, false, false, null, null,
                latest.optJSONObject("behavior"), null);
    }

    boolean openCall(String scope, String branch, String character, String modelId, String name, String outfitId) {
        return launch(scope, branch, character, modelId, name, outfitId, true, false, null, null, null, null);
    }

    boolean openWardrobe() {
        return launch("", "", "fktn", "fktn", null, null, false, true, null, null, null, null);
    }

    LivingWorld world() { return encounter.world(); }

    boolean prepareWorldSwitch() {
        if (!encounter.prepareWorldSwitch()) return false;
        if (cancelStageDownload()) return true;
        if (!opening) return true;
        if (call) closeCall();
        else if (!closing && channel != null) {
            closing = true;
            arm(storyVersion == null && rollingStory == null ? 3500 : 10000);
            send("close", null, null);
        }
        return false;
    }

    boolean openExploration(WorldScenes.Group place, WorldScenes.Scene scene) {
        return openExploration(place, scene, null);
    }

    boolean openExploration(WorldScenes.Group place, WorldScenes.Scene scene, java.time.ZonedDateTime previewTime) {
        if (opening) return false;
        encounter.prepareScene(place, scene, previewTime);
        return launch("", "", "fktn", "fktn", null, null, false, true, place, scene, null, null);
    }

    boolean openNarrativeExploration(WorldScenes.Group place, WorldScenes.Scene scene, String lead,
                                     java.util.Set<String> cast) {
        if (opening || !encounter.prepareScene(place, scene, lead, cast)) return false;
        return launch("", "", lead, lead, null, null, false, true, place, scene, null, null);
    }

    boolean openStory(String scriptId) {
        return launch("", "", "fktn", "fktn", null, null, false, false, null, null, null, scriptId);
    }

    boolean openGeneratedStory(StoryPackageStore store, StoryPackageStore.Version version) {
        if (opening) return false;
        try { store.markPlaying(version); }
        catch (IOException error) {
            listener.status(activity.getString(R.string.generated_story_load_failed, error.getMessage()));
            return false;
        }
        storyStore = store;
        storyVersion = version;
        return openStory(version.scriptId);
    }

    boolean openRollingStory(StoryPackageStore store, RollingStory rolling) {
        if (opening) return false;
        storyStore = store;
        rollingStory = rolling;
        rollingStorySaved(rolling);
        return openStory(rolling.scriptId());
    }

    void rollingStorySaved(RollingStory rolling) {
        if (rolling != rollingStory || storyVersion != null || rolling.version() == null) return;
        var version = rolling.version();
        try {
            storyStore.markPlaying(version);
            storyVersion = version;
        } catch (IOException error) {
            listener.status(activity.getString(R.string.generated_story_store_failed, error.getMessage()));
        }
    }

    private boolean launch(String scope, String branch, String character, String modelId, String name, String outfitId,
                        boolean call, boolean wardrobe, WorldScenes.Group explorationPlace,
                        WorldScenes.Scene explorationScene,
                        JSONObject latestBehavior, String storyScript) {
        if (!BuildConfig.UNITY_PRESENTATION) {
            listener.status(activity.getString(R.string.presentation_content_required));
            return false;
        }
        if (opening) return false;
        WorldScope scopeAtLaunch = WorldScope.capture(activity);
        presentationScope = scopeAtLaunch;
        key = scope + ":" + branch;
        this.character = character;
        this.modelId = modelId == null || modelId.isEmpty() ? character : modelId;
        this.outfitId = outfitId;
        this.call = call;
        callSetting = call ? world().callSetting(character, scopeAtLaunch.worldId()) : null;
        this.wardrobe = wardrobe;
        this.storyScript = storyScript;
        this.explorationPlace = explorationPlace;
        this.explorationScene = explorationScene;
        callState = "connecting";
        callInputWaiting = false;
        callControls = null;
        callTranscript = "";
        hangupSent = false;
        behavior = latestBehavior;
        opening = true;
        restoreHadSnapshot = false;
        started = SystemClock.elapsedRealtime();
        long launch = started;
        var intent = new Intent().setClassName(activity, RuntimeSupervisor.class.getPackage().getName()
                + (wardrobe ? ".WardrobeActivity" : ".PresentationActivity"));
        intent.putExtra("call", call);
        intent.putExtra("wardrobe", wardrobe);
        if (storyScript != null) intent.putExtra("storyScript", storyScript);
        if (explorationPlace != null) {
            intent.putExtra("explorationPlace", explorationPlace.id());
            intent.putExtra("livingWorld", encounter.isActiveScene());
            intent.putExtra("stagedBackground", encounter.stagedBackground());
            intent.putExtra("explorationScene", explorationScene.slug());
            intent.putExtra("explorationTitle", explorationPlace.defaultScene().title());
            intent.putExtra("explorationTimeLabel", explorationScene.timeLabel());
        }
        intent.putExtra("characterId", character);
        intent.putExtra("worldId", scopeAtLaunch.worldId());
        intent.putExtra("worldRuntimeEpoch", scopeAtLaunch.epoch());
        if (call) intent.putExtra("characterName", name);
        intent.putExtra("host", new ResultReceiver(main) {
            @Override protected void onReceiveResult(int code, Bundle data) {
                if (opening && started == launch && presentationScope == scopeAtLaunch && scopeAtLaunch.current(activity))
                    receive(code, data);
            }
        });
        if ((storyScript != null || explorationPlace != null) && RemoteStageContent.available(activity)) {
            try {
                var remote = new RemoteStageContent(activity);
                remoteStageRelease = remote.release;
                if (remote.packaged) packagedStageDirectory = remote.stageFolder().getAbsolutePath();
                var stages = java.util.List.<RemoteStageContent.Stage>of();
                if (storyScript != null) {
                    JSONObject script;
                    if (rollingStory != null) script = rollingStory.playbackScript();
                    else if (storyVersion != null) script = storyStore.readPlaybackScript(storyVersion);
                    else {
                        try {
                            script = RemoteStageContent.asset(activity, "remote-story-scripts/" + storyScript + ".json");
                        } catch (java.io.FileNotFoundException missingScript) {
                            script = null;
                        }
                    }
                    stages = remote.story(script);
                } else if (!encounter.stagedBackground()) {
                    stages = remote.exploration(explorationPlace.id(), explorationScene.slug());
                }
                boolean missing = remote.needsDownload(stages);
                if (!stages.isEmpty()) Log.i("CampusB7", "STAGE_ENTRY_CACHE hit=" + !missing + " stages=" + stages.size());
                if (missing) {
                    if (!remote.packaged && RemoteStageContent.baseAddress(activity).isEmpty()) {
                        fail(activity.getString(R.string.stage_download_address_required));
                        return false;
                    }
                    downloadStages(remote, stages, intent, wardrobe, scopeAtLaunch);
                    return true;
                }
            } catch (Exception error) {
                Log.w("CampusB7", "Could not resolve scene content", error);
                fail(activity.getString(packagedStageDirectory == null ? R.string.stage_download_failed : R.string.stage_prepare_failed));
                return false;
            }
        }
        return startPresentation(intent, wardrobe);
    }

    private boolean startPresentation(Intent intent, boolean wardrobe) {
        try {
            arm(45000);
            if (wardrobe) {
                var options = ActivityOptions.makeCustomAnimation(activity, 0, 0);
                activity.startActivityForResult(intent, OPEN, options.toBundle());
            } else activity.startActivityForResult(intent, OPEN);
            return true;
        } catch (RuntimeException error) {
            fail(storyScript != null ? activity.getString(R.string.story_unavailable)
                    : wardrobe ? roomUnavailable() : "无法打开角色展台");
            return false;
        }
    }

    private void downloadStages(RemoteStageContent remote, java.util.List<RemoteStageContent.Stage> stages,
                                Intent intent, boolean wardrobe, WorldScope scope) {
        var request = new CancellationSignal();
        stageDownload = request;
        listener.stageDownload(0, remote.packaged);
        new Thread(() -> {
            try {
                remote.download(stages, percent -> main.post(() -> {
                    if (stageDownload == request) listener.stageDownload(percent, remote.packaged);
                }), request::isCanceled);
                main.post(() -> {
                    if (stageDownload != request) return;
                    stageDownload = null;
                    listener.stageDownload(-1, remote.packaged);
                    if (scope.current(activity) && !activity.isFinishing()) startPresentation(intent, wardrobe);
                    else returned();
                });
            } catch (Exception error) {
                if (request.isCanceled()) return;
                Log.w("CampusB7", "Scene preparation failed", error);
                main.post(() -> {
                    if (stageDownload == request) fail(activity.getString(remote.packaged
                            ? R.string.stage_prepare_failed : R.string.stage_download_failed));
                });
            }
        }, "campus-scene-download").start();
    }

    boolean cancelStageDownload() {
        if (stageDownload == null) return false;
        returned();
        return true;
    }

    boolean isReady() { return opening && ready && !closing; }

    boolean deferWhileCallCloses(Runnable next) {
        if (!call || !closing) return false;
        afterCallClosed = next;
        return true;
    }

    void behavior(JSONObject result) {
        if (call || wardrobe || storyScript != null) return;
        behavior = result.optJSONObject("behavior");
        if (isReady() && behavior != null && character.equals(result.optString("characterId"))) sendBehavior();
    }

    void audio(String path) { if (!call && !wardrobe && storyScript == null && isReady()) send("playAudio", "path", path); }
    void stopAudio() { if (!call && !wardrobe && storyScript == null && isReady()) send("stopAudio", null, null); }

    void callState(String state) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(() -> callState(state)); return; }
        if (!call || closing || state == null) return;
        callState = state;
        if (channel != null) send("callState", "state", state);
    }

    void callControls(boolean available, boolean muted, boolean speaker) {
        if (!call || closing) return;
        try {
            callControls = packet("callControls").put("available", available).put("muted", muted).put("speaker", speaker);
            if (channel != null) send(callControls);
        } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }

    void callInputWaiting(boolean waiting) {
        if (!call || closing || callInputWaiting == waiting) return;
        callInputWaiting = waiting;
        if (isReady()) sendCallInputWaiting();
    }

    private void sendCallInputWaiting() {
        try { send(packet("callInputWaiting").put("waitingForInput", callInputWaiting)); }
        catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }

    void callTranscript(String reply) {
        if (!call || closing) return;
        callTranscript = reply;
        if (channel != null) send("callTranscript", "text", reply);
    }

    void callDictation(boolean active, String text) {
        if (!call || closing || channel == null) return;
        try { send(packet("callDictation").put("active", active).put("text", text)); }
        catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }

    void presentCallBehavior(String turnId, String phase, JSONObject update, boolean textOnly) {
        if (!call || closing) return;
        try {
            if (pendingCallBehavior == null || !turnId.equals(pendingCallBehavior.optString("turnId")))
                pendingCallBehavior = packet("behavior").put("turnId", turnId);
            pendingCallBehavior.put("phase", phase).put("textOnly", textOnly);
            for (String track : VideoCallPerformance.TRACKS) {
                if (update.opt(track) instanceof String value && !("action".equals(track) && "idle".equals(value)))
                    pendingCallBehavior.put(track, value);
            }
            deliverCallBehavior();
        } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }

    private void deliverCallBehavior() {
        if (!isReady() || pendingCallBehavior == null) return;
        JSONObject plan = pendingCallBehavior;
        presentedCallTurn = plan.optString("turnId");
        pendingCallBehavior = null;
        send(plan);
        if (plan.optBoolean("textOnly")) {
            String turnId = plan.optString("turnId");
            main.postDelayed(() -> finishCallBehavior(turnId), 2000);
        }
    }

    void finishCallBehavior(String turnId) {
        if (pendingCallBehavior != null && turnId.equals(pendingCallBehavior.optString("turnId")))
            pendingCallBehavior = null;
        if (turnId.equals(presentedCallTurn) && call && !closing && channel != null)
            send("finishCallBehavior", "turnId", turnId);
    }

    void clearCallBehavior() {
        pendingCallBehavior = null;
        String turnId = presentedCallTurn;
        presentedCallTurn = null;
        if (turnId != null && call && channel != null) send("clearCallBehavior", "turnId", turnId);
    }

    /** Normalized energy of the character's currently playing audio. Send zero at EOF or interruption. */
    void callLevel(float level) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(() -> callLevel(level)); return; }
        if (!call || !isReady()) return;
        try {
            send(new JSONObject().put("version", 1).put("type", "callLevel")
                    .put("level", Float.isFinite(level) ? Math.max(0f, Math.min(1f, level)) : 0f));
        } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }

    void closeCall() {
        if (!call || closing) return;
        clearCallBehavior();
        if (!call) return;
        closing = true;
        hangupSent = true;
        if (channel != null) requestCallExit();
    }

    private void requestCallExit() {
        arm(3500);
        send("closeCall", null, null);
    }

    private void receive(int code, Bundle data) {
        if (code == 0) {
            pid = data.getInt("pid");
            channel = data.getParcelable("channel");
            long launch = started;
            processDeath = () -> main.post(() -> {
                if (!opening || started != launch) return;
                boolean expected = closing;
                String status = wardrobe ? roomUnavailable() : "角色进程已退出，可从存档重新打开";
                if (expected && (call || storyVersion != null || rollingStory != null) && !callActivityReturned) return;
                returned();
                if (!expected) listener.status(status);
            });
            try { channel.getBinder().linkToDeath(processDeath, 0); }
            catch (android.os.RemoteException error) { processDeath = null; fail("角色展台启动失败，已返回聊天"); return; }
            if (call && closing) requestCallExit();
            else if (call) {
                send("callState", "state", callState);
                if (channel != null && callControls != null) send(callControls);
                if (channel != null && !callTranscript.isEmpty()) send("callTranscript", "text", callTranscript);
            }
            return;
        }
        if (code == 2) {
            String action = data.getString("action");
            if ("closing".equals(action) || "quitting".equals(action)) {
                closing = true;
                arm(storyVersion == null && rollingStory == null ? 3500 : 10000);
            }
            else if ("playRequested".equals(action) && isReady()) listener.play();
            else if (call && !closing) {
                if ("hangup".equals(action)) {
                    if (!hangupSent) {
                        hangupSent = true;
                        listener.callControl(action);
                    }
                } else if ("mute".equals(action) || "speaker".equals(action)) listener.callControl(action);
                else if ("message".equals(action) || "file".equals(action) || "dictation".equals(action))
                    listener.callInput(action, data.getString("text", ""));
            }
            return;
        }
        try {
            var packet = new JSONObject(data.getString("packet", "{}"));
            if (packet.optInt("version") != 1) return;
            String type = packet.getString("type");
            if (explorationPlace != null) encounter.receive(packet);
            var snapshot = packet.optJSONObject("snapshot");
            if (!call && !wardrobe && storyScript == null && snapshot != null
                    && modelId.equals(packet.optString("characterId"))) {
                var preferences = activity.getSharedPreferences("presentation", Activity.MODE_PRIVATE);
                if (!snapshot.toString().equals(preferences.getString(key, ""))) {
                    var change = preferences.edit().putString(key, snapshot.toString());
                    if (type.equals("closed")) change.commit(); else change.apply();
                }
            }
            switch (type) {
                case "hello":
                    if (closing) break;
                    restoreStarted = SystemClock.elapsedRealtime();
                    var performance = PerformanceSettings.load(activity);
                    var restore = packet("restore").put("renderQuality", new JSONObject()
                            .put("sceneQuality", performance.sceneQuality())
                            .put("lightingQuality", performance.lightingQuality())
                            .put("characterQuality", performance.characterQuality()))
                            .put("remoteStageRelease", remoteStageRelease)
                            .put("packagedStageDirectory", packagedStageDirectory);
                    if (storyScript != null) {
                        AppTheme theme = AppTheme.load(activity);
                        boolean liquid = theme.experimentalGlass && android.os.Build.VERSION.SDK_INT >= 33;
                        restore.put("scriptId", storyScript)
                                .put("liquidControls", liquid)
                                .put("liquidCaptions", liquid && theme.allGlassSurfaces)
                                .put("glassMaterial", new JSONObject()
                                        .put("transparency", theme.settingsGlassTransparency)
                                        .put("blur", theme.settingsGlassBlur))
                                .put("darkCaptions", AppTheme.darkBackground(AppTheme.resolvedBackground(activity, theme.background)));
                        if (rollingStory != null) {
                            restore.put("storyInstanceId", rollingStory.instanceId())
                                    .put("scriptRevisionId", rollingStory.revisionId()).put("rollingStory", true);
                        } else if (storyVersion == null) {
                            String storyWorld = presentationScope.worldId();
                            String instance = storyWorld.equals(LivingWorld.DEFAULT_WORLD)
                                    ? "world_" + storyScript : "world_" + storyWorld + "_" + storyScript;
                            restore.put("storyInstanceId", instance);
                        }
                        else {
                            restore.put("storyInstanceId", storyVersion.storyInstanceId)
                                    .put("scriptRevisionId", storyVersion.revisionId);
                            Log.i("CampusB7", "STORY_ANDROID_RESTORE script=" + storyScript +
                                    " revision=" + storyVersion.revisionId + " instance=" + storyVersion.storyInstanceId);
                        }
                        send(restore);
                        break;
                    }
                    restore.put("characterId", modelId);
                    if (call) {
                        Log.i("CampusB7", "CALL_ANDROID_BACKDROP character=" + character + " place=" + callSetting.place()
                                + " time=" + callSetting.time() + " background=" + callSetting.backgroundId());
                        send(restore.put("call", true).put("outfitId", outfitId)
                                .put("callPlace", callSetting.place()).put("callTime", callSetting.time())
                                .put("callBackgroundId", callSetting.backgroundId()));
                        break;
                    }
                    if (wardrobe) {
                        restore.put("wardrobe", true);
                        if (explorationPlace != null) {
                            String slug = explorationScene.slug();
                            restore.put("exploration", true).put("explorationPlace", explorationPlace.id())
                                    .put("explorationScene", slug)
                                    .put("explorationTime", slug.substring(slug.lastIndexOf('-') + 1));
                            AppTheme theme = AppTheme.load(activity);
                            encounter.restore(restore, theme, theme.experimentalGlass && android.os.Build.VERSION.SDK_INT >= 33);
                        }
                        send(restore);
                        break;
                    }
                    String saved = activity.getSharedPreferences("presentation", Activity.MODE_PRIVATE).getString(key, null);
                    restoreHadSnapshot = saved != null;
                    if (saved != null) restore.put("snapshot", new JSONObject(saved));
                    send(restore);
                    break;
                case "ready":
                    if (ready || closing) break;
                    ready = true;
                    main.removeCallbacks(deadline);
                    Log.i("CampusB7", "ready_ms=" + (SystemClock.elapsedRealtime() - started)
                            + " restore_ms=" + (SystemClock.elapsedRealtime() - restoreStarted));
                    if (call) {
                        listener.callReady(snapshot == null ? "" : snapshot.optString("outfitId"));
                        deliverCallBehavior();
                        sendCallInputWaiting();
                        break;
                    }
                    if (explorationPlace != null && encounter.isActiveScene()) encounter.ready();
                    if (wardrobe || storyScript != null) break;
                    send("query", null, null);
                    if (behavior != null) sendBehavior(!restoreHadSnapshot);
                    break;
                case "storyProgress":
                    storeStoryProgress(packet);
                    break;
                case "closed":
                    storeStoryProgress(packet);
                    if (storyVersion != null || rollingStory != null) {
                        closing = true;
                        arm(10000);
                    }
                    break;
                case "state":
                    Log.i("CampusB7", "state character=" + packet.optString("characterId") + " scene=" + snapshot.optString("scene")
                            + " distance=" + snapshot.optDouble("distance"));
                    break;
                case "behaviorApplied":
                    String action = packet.optString("action");
                    if (call && !closing && packet.optString("turnId").equals(presentedCallTurn)
                            && !action.isEmpty() && !"idle".equals(action)) listener.callActionPlayed(action);
                    Log.i("CampusB7", "behavior action=" + action
                            + " expression=" + packet.optString("expression", snapshot == null ? "" : snapshot.optString("expression"))
                            + " phase=" + packet.optString("phase", "start")
                            + " gaze=" + packet.optString("gaze") + " turn=" + packet.optString("turnId")
                            + (packet.has(VideoCallPerformance.FACE_ANIMATION)
                                    ? " faceAnimationId=" + packet.optString(VideoCallPerformance.FACE_ANIMATION) : "")
                            + (packet.has("effect") ? " effect=" + packet.optString("effect") : ""));
                    break;
                case "audioStarted": Log.i("CampusB7", "audio_started"); break;
                case "error":
                    Log.w("CampusB7", "presentation error=" + packet.optString("error"));
                    if (!ready) fail(storyVersion != null ? activity.getString(R.string.generated_story_load_failed,
                            packet.optString("error", activity.getString(R.string.story_unavailable)))
                            : storyScript != null ? activity.getString(R.string.story_unavailable)
                            : wardrobe ? roomUnavailable() : "无法载入角色，已返回聊天");
                    else listener.status(packet.optString("error"));
                    break;
                default: break;
            }
        } catch (Exception error) { fail("角色展台通信中断"); }
    }

    private void storeStoryProgress(JSONObject packet) {
        if (rollingStory != null) rollingStorySaved(rollingStory);
        var version = storyVersion;
        if (version == null || !version.scriptId.equals(packet.optString("scriptId")) ||
                !version.revisionId.equals(packet.optString("scriptRevisionId")) ||
                !version.storyInstanceId.equals(packet.optString("storyInstanceId"))) return;
        double seconds = packet.optDouble("currentSeconds", -1);
        String state = packet.optString("playbackState");
        if (!Double.isFinite(seconds) || seconds < 0 || state.isEmpty()) return;
        try {
            storyStore.updateProgress(version, seconds, state);
            Log.i("CampusB7", "STORY_ANDROID_PROGRESS script=" + version.scriptId + " revision=" +
                    version.revisionId + " status=" + state + " seconds=" + seconds);
        } catch (IOException error) {
            listener.status(activity.getString(R.string.generated_story_store_failed, error.getMessage()));
        }
    }

    private void sendBehavior() { sendBehavior(true); }

    private void sendBehavior(boolean animate) {
        try {
            send(packet("behavior").put("action", animate ? behavior.optString("action") : "idle")
                    .put("expression", behavior.optString("expression")).put("gaze", behavior.optString("gaze")));
        } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }

    private static JSONObject packet(String type) throws org.json.JSONException {
        return new JSONObject().put("version", 1).put("type", type).put("requestId", UUID.randomUUID().toString());
    }

    private void send(String type, String field, String value) {
        try {
            var packet = packet(type);
            if (field != null) packet.put(field, value);
            send(packet);
        } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }

    private void send(JSONObject packet) {
        try {
            var data = new Bundle();
            data.putString("packet", packet.toString());
            var message = Message.obtain();
            message.setData(data);
            channel.send(message);
        } catch (Exception error) { fail("角色展台通信中断"); }
    }

    private void arm(long timeout) { main.removeCallbacks(deadline); main.postDelayed(deadline, timeout); }

    private String roomUnavailable() {
        return activity.getString(explorationPlace != null && !"dressing_room".equals(explorationPlace.id())
                ? R.string.campus_map_unavailable : R.string.wardrobe_unavailable);
    }

    private void fail(String status) {
        if (pid > 0 && pid != Process.myPid()) Process.killProcess(pid);
        returned();
        listener.status(status);
    }

    void activityReturned() {
        callActivityReturned = true;
        if ((storyVersion != null || rollingStory != null || wardrobe) && channel != null && channel.getBinder().isBinderAlive()) {
            // Unity destroys its process after the activity returns to the host.
            closing = true;
            arm(storyVersion == null && rollingStory == null ? 3500 : 10000);
            return;
        }
        if (!call || !closing || channel == null || !channel.getBinder().isBinderAlive()) returned();
    }

    private void returned() {
        if (stageDownload != null) {
            stageDownload.cancel();
            stageDownload = null;
            listener.stageDownload(-1, packagedStageDirectory != null);
        }
        remoteStageRelease = "";
        packagedStageDirectory = null;
        encounter.closeScene();
        boolean notifyHangup = call && !hangupSent;
        var endedVersion = storyVersion;
        var endedStore = storyStore;
        var endedRolling = rollingStory;
        if (!call && !wardrobe && storyScript == null && opening && !closing && ready) listener.status("已返回原生聊天");
        main.removeCallbacks(deadline);
        if (channel != null && processDeath != null) channel.getBinder().unlinkToDeath(processDeath, 0);
        processDeath = null;
        opening = ready = closing = call = wardrobe = false;
        presentationScope = null;
        explorationPlace = null;
        explorationScene = null;
        storyScript = null;
        storyVersion = null;
        storyStore = null;
        rollingStory = null;
        callActivityReturned = false;
        callSetting = null;
        callControls = null;
        pendingCallBehavior = null;
        presentedCallTurn = null;
        callTranscript = "";
        channel = null;
        pid = 0;
        if (notifyHangup) listener.callControl("hangup");
        if (endedVersion != null) {
            try { endedStore.markStopped(endedVersion); }
            catch (IOException error) {
                listener.status(activity.getString(R.string.generated_story_store_failed, error.getMessage()));
            }
            listener.storyCatalogChanged();
        }
        if (endedRolling != null) endedRolling.releasePlayer();
        Runnable next = afterCallClosed;
        afterCallClosed = null;
        if (next != null) main.post(next);
    }

    void dispose() {
        afterCallClosed = null;
        if (opening && pid > 0 && pid != Process.myPid()) Process.killProcess(pid);
        returned();
        encounter.dispose();
    }
}
