package com.campusshowcase.host;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.widget.FrameLayout;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.campusshowcase.chat.CampusChatSecrets;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONObject;

public final class MainActivity extends Activity {
    private static final int MUTED = 0xff53665f;
    private static final int CHAT_SPEECH_RETRIES = 3;
    private static final int MAX_PINNED_CONTACTS = 4;
    private static final int PICK_STORY_PACKAGE = 714;
    private static final int PICK_GROUP_AVATAR = 717;
    private static final int EXPORT_WORLD_BACKUP = 715;
    private static final int IMPORT_WORLD_BACKUP = 716;
    private final java.util.concurrent.ExecutorService audioWorker = Executors.newFixedThreadPool(2);
    private final java.util.concurrent.ExecutorService storyWorker = Executors.newSingleThreadExecutor();
    private SharedPreferences preferences;
    private Conversation conversation;
    private B6Client api;
    private RuntimeSupervisor runtime;
    private StoryPackageStore storyPackages;
    private ChatPlayback chatPlayback;
    private File audioFile;
    private volatile int audioGeneration;
    private int speechLookup;
    private String audioTurn = "";
    private String scope = "", branch = "", character = "";
    private JSONArray branches = new JSONArray(), characters = new JSONArray();
    private JSONObject latest = new JSONObject();
    private enum Screen { HOME, CHAT, FIND, PROFILE, WORLD, SETTINGS, THEME, PERFORMANCE, ABOUT, LOGS, ASR_SETTINGS, FAVORITES, DETAILS,
        CONNECTION, RESOURCES, LIFE, LIFE_ROLE, LIFE_ROLE_PICKER, LIFE_ROLE_SETTINGS, LIFE_EVENT, LLM_SERVICE, TTS_SERVICE, SELFIE_SERVICE, AGENT_LLM, AGENT_SETTINGS, AGENT_TASKS, AGENT_TASK,
        AGENT_SEARCH, AGENT_SKILLS, AGENT_MCP, AGENT_LINUX, AGENT_FILES, AGENT_ROLE, CHARACTER_VOICE, REPLY_LANGUAGES, DIALOGUE_ATTENTION, CHARACTER_STATE_DETAIL, CHARACTER_STATE_HISTORY, SESSIONS, NEW_SESSION, CALL, MEMORY_TREE, FORWARD, CHARACTER_CARDS, WORLD_BOOKS,
        GROUP_CHAT, GROUP_INFO, GROUP_HISTORY, GROUP_EDITOR, GENERATED_STORIES, GENERATE_STORY, NARRATIVE_ARCHIVE, NARRATIVE_BOOKING,
        RELATIONSHIPS, AGENT_TERMINAL }
    private String groupId = "", editingGroupId = "";
    private String groupMessageTarget;
    private GroupHistoryPage groupHistory;
    private List<GroupChats.Group> homeGroups = List.of();
    private String memoryCharacter = "";
    private String lifeCharacter = "";
    private java.time.LocalDate lifeDate;
    private String lifeAppointment = "";
    private boolean editingChatAppointment;
    private String narrativeActor = "";
    private JSONObject narrativeArc, narrativeChoice;
    private final android.content.BroadcastReceiver lifeMessages = new android.content.BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!(api instanceof PhoneClient)) return;
            refreshLists();
            if (screen == Screen.CHAT && branch.equals(intent.getStringExtra("room"))) {
                loadChat();
                refreshNarrativeCard(chat, character, branch);
            }
        }
    };
    private String agentTaskId;
    private String agentOwner = "";
    private String voiceCharacter = "";
    private String languageCharacter = "";
    private String attentionRoom = "", attentionCharacter = "";
    private String stateCharacter = "", stateBranch = "";
    private CharacterState.Dimension stateDimension;
    private int stateValue;
    private JSONObject stateChange;
    private List<ChatTimeline.Row> forwardSelection = Collections.emptyList();
    private static final int CALL_MICROPHONE = 77;
    private VoiceCallPage callPage;
    private CallAudio callAudio;
    private CallSession callSession;
    private int callGeneration;
    private boolean videoCall, muted, speaker, videoLaunched;
    private boolean callDictating;
    private final Runnable callDictationTimeout = () -> finishCallDictation("");
    private String videoState = "connecting";
    private final java.util.ArrayDeque<Screen> history = new java.util.ArrayDeque<>();
    private static final int PICK_WALLPAPER = 76;
    private AppTheme appearance;
    private AppTheme themeDraft;
    private ThemePage themePage;
    private String temporaryWallpaper = "";
    private android.net.Uri pendingWallpaper;
    private boolean importingWallpaper;
    private Screen screen = Screen.HOME, profileFrom = Screen.FIND;
    private String profileId = "";
    private String chatOrigin = "";
    private GlassUi glass;
    private ContactPages pages;
    private View friendSearch;
    private ChatPage chat;
    private boolean recalling;
    private ChatMessageActions messageActions;
    private ChatAttachments attachments;
    private VoiceNotes voiceNotes;
    private boolean reviewVoice;
    private String voiceTranscript, voicePath;
    private long voiceDuration;
    private int voiceTranslationRequest;
    private PageFeedback feedback;
    private ChatPage voiceTarget;
    private static final int NOTE_MICROPHONE = 78;
    private FrameLayout content, dock, overlayHost;
    private ModelLoadingView stageDownloadOverlay;
    private FrameLayout standardDock;
    private GlassScene worldDockBackdrop;
    private GlassScene glassScene;
    private CharacterOptionsMenu characterMenu;
    private View imagePreview;
    private CharacterDetailsPage.Position detailsPosition;
    private final Map<String,String> previews = new LinkedHashMap<>();
    private final Map<String,String> incoming = new LinkedHashMap<>();
    private final Map<String,Long> incomingTimes = new LinkedHashMap<>();
    private boolean creating;
    private ChatPage queueingChat;
    private String statusText = "";
    private boolean worldDockHidden;
    private boolean pageShown;
    private boolean firstSetupOpen;

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(AppLocale.wrap(AppTheme.interfaceContext(base, AppTheme.load(base).uiScale)));
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        preferences = getSharedPreferences("host", MODE_PRIVATE);
        storyPackages = new StoryPackageStore(this);
        chatPlayback = new ChatPlayback((key, fraction) -> {
            if (chat != null) chat.audioProgress(key, fraction);
        }, () -> showStatus(getString(R.string.host_ui_playback_error)));
        runtime = new RuntimeSupervisor(this, new RuntimeSupervisor.Listener() {
            @Override public void stageDownload(int percent, boolean packaged) { showStageDownload(percent, packaged); }
            @Override public void status(String value) {
                if (content != null && content.getChildAt(0) instanceof GeneratedStoryPage stories)
                    stories.showNotice(value);
                else showStatus(value);
            }
            @Override public void play() { playLatest(); }
            @Override public void callControl(String command) {
                if (screen != Screen.CALL) return;
                switch (command) {
                    case "hangup": hangup(); break;
                    case "mute": muteCall(); break;
                    case "speaker": routeCall(); break;
                }
            }
            @Override public void callReady(String outfitId) {
                if (callSession != null) callSession.videoOutfitReady(outfitId);
                runtime.callState(videoState);
            }
            @Override public void callInput(String command, String text) {
                if (screen != Screen.CALL || !videoLaunched || !muted || callSession == null) return;
                switch (command) {
                    case "message" -> callSession.utterance(text);
                    case "file" -> sendCallFile(Uri.parse(text));
                    case "dictation" -> toggleCallDictation();
                }
            }
            @Override public void callActionPlayed(String action) {
                if (callSession != null) callSession.actionPlayed(action);
            }
            @Override public void storyCatalogChanged() {
                if (content != null && content.getChildAt(0) instanceof GeneratedStoryPage stories)
                    loadGeneratedStories(stories);
            }
        });
        attachments = new ChatAttachments(this, saved, this::attachmentImported, this::notice);
        voiceNotes = new VoiceNotes(this, new VoiceNotes.Listener() {
            public void onReady(String text, String path, long duration) {
                ChatPage target = voiceTarget;
                if (target == null || target != chat) {
                    if (path != null) new File(path).delete();
                    return;
                }
                voiceTranscript = text;
                voicePath = path;
                voiceDuration = duration;
                if (reviewVoice || text.isEmpty()) target.voiceReady(text, path != null);
                else if (!submitVoiceReview(true, text)) cancelNote();
            }
            public void onError(String error) {
                cancelNote();
                notice(error);
            }
            public void onStatus(String message) { notice(message); }
        });
        prepareAppearance();
        buildShell();
        connect();
        if (saved != null && saved.containsKey("themeScale")) {
            themeDraft = new AppTheme(saved.getFloat("themeScale"), saved.getInt("themeBackground"),
                    saved.getInt("themeForeground"), saved.getString("themeWallpaper", ""),
                    saved.getBoolean("themeExperimentalGlass", appearance.experimentalGlass),
                    saved.getBoolean("themeAllGlassSurfaces", false), saved.getFloat("themeUiScale", appearance.uiScale),
                    saved.getFloat("themeFrostTransparency", appearance.frostTransparency),
                    saved.getFloat("themeWallpaperGray", appearance.wallpaperGray),
                    saved.getFloat("themeSettingsGlassTransparency", appearance.settingsGlassTransparency),
                    saved.getFloat("themeSettingsGlassBlur", appearance.settingsGlassBlur),
                    saved.getFloat("themeWallpaperBlur", appearance.wallpaperBlur),
                    saved.getFloat("themeWallpaperBrightness", appearance.wallpaperBrightness));
            temporaryWallpaper = saved.getString("temporaryWallpaper", "");
            pendingWallpaper = saved.getParcelable("pendingWallpaper");
            history.push(Screen.SETTINGS);
            screen = Screen.THEME;
            pageShown = true;
            show(screen);
            importWallpaper();
        } else if (saved != null && saved.getBoolean("generatedStoryPage")) {
            history.push(Screen.WORLD);
            screen = Screen.GENERATED_STORIES;
            pageShown = true;
            show(screen);
        } else {
            screen = saved != null && saved.getBoolean("settingsTab") ? Screen.SETTINGS : Screen.HOME;
            pageShown = saved != null;
            if (phoneMode() && !preferences.getBoolean("serviceSetupSeen", false)) {
                if (new PhoneProviders(this).hasChat()) preferences.edit().putBoolean("serviceSetupSeen", true).apply();
                else {
                    history.push(Screen.HOME);
                    screen = Screen.CONNECTION;
                    firstSetupOpen = true;
                }
            }
            show(screen);
        }
    }

    private void prepareAppearance() {
        appearance = AppTheme.load(this);
        glass = new GlassUi(this, appearance);
        setTheme(glass.dark ? R.style.HostDark : R.style.HostLight);
        pages = new ContactPages(this, glass, new ContactPages.Actions() {
            public void chat(String id) { openChat(id); }
            public void profile(String id) { openProfile(id); }
            public void addFriends() { enter(Screen.FIND); }
            public boolean groupChatsAvailable() { return phoneMode(); }
            public void createGroup() {
                editingGroupId = "";
                enter(Screen.GROUP_EDITOR);
            }
            public void openGroup(String id) {
                groupId = id;
                groupMessageTarget = null;
                groupHistory = null;
                enter(Screen.GROUP_CHAT);
            }
            public void timeline() {
                String last = preferences.getString(scope + ":lastChat",
                        preferences.getString(scope + ":character", ""));
                lifeCharacter = person(last) == null ? ModelContacts.ALL.get(0).id : last;
                lifeDate = null;
                enter(Screen.LIFE_ROLE);
            }
            public void back() { onBackPressed(); }
            public boolean unread(String id) {
                String message = incoming.getOrDefault(id,"");
                return !message.isEmpty() && !message.equals(preferences.getString(scope + ":read:" + id,""));
            }
            public boolean pinned(String id) { return pinnedContacts().contains(id); }
            public void setPinned(String id, boolean value) {
                var pinned = new HashSet<>(pinnedContacts());
                if (value && !pinned.contains(id) && pinned.size() >= MAX_PINNED_CONTACTS) {
                    notice(getString(R.string.inbox_pin_limit, MAX_PINNED_CONTACTS));
                    return;
                }
                if (value) pinned.add(id);
                else pinned.remove(id);
                preferences.edit().putStringSet(scope + ":pinned", pinned).apply();
                updateInbox();
            }
        });
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (appearance == null) return;
        int resolved = AppTheme.resolvedBackground(this, appearance.background);
        if (glass.systemBar() == (resolved == 0 ? 0xffe4f1ed : resolved) && screen != Screen.THEME) return;

        android.util.SparseArray<android.os.Parcelable> fields = new android.util.SparseArray<>();
        content.saveHierarchyState(fields);
        if (themePage != null) themeDraft = themePage.draft();
        boolean hidden = worldDockHidden;
        VoiceCallPage previousCall = callPage;
        friendSearch = null;
        prepareAppearance();
        buildShell();
        show(screen);
        content.restoreHierarchyState(fields);
        if (screen == Screen.CALL && previousCall != null) {
            callPage.restoreConversation(previousCall);
            refreshCallControls();
        }
        if (screen == Screen.WORLD && hidden) hideDock();
    }

    private void buildShell() {
        removeCharacterMenu();
        closeImagePreview();
        int bar = glass.systemBar();
        getWindow().setStatusBarColor(bar);
        getWindow().setNavigationBarColor(bar);
        getWindow().getDecorView().setSystemUiVisibility(android.graphics.Color.luminance(bar) > .4f
                ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
        var root = new FrameLayout(this);
        glassScene = glass.experimentalGlass() ? new GlassScene(this, glass) : null;
        FrameLayout page = glassScene != null ? glassScene : root;
        if (glassScene != null) root.addView(glassScene);
        page.addView(glass.backdrop(), new FrameLayout.LayoutParams(-1,-1));
        var surface = insetSurface(page);
        LinearLayout pageColumn = column();
        surface.addView(pageColumn, new FrameLayout.LayoutParams(-1, -1));
        feedback = new PageFeedback(this, glass);
        pageColumn.addView(feedback, -1, -2);
        content = new FrameLayout(this);
        content.setFocusableInTouchMode(true);
        pageColumn.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        dock = glass.dock(glassScene);
        standardDock = dock;
        worldDockBackdrop = null;
        dock.setClickable(true);
        var params = new FrameLayout.LayoutParams(-1, dp(64), Gravity.BOTTOM);
        params.leftMargin = dp(15);
        params.rightMargin = dp(15);
        overlayHost = glassScene == null ? surface : insetSurface(root);
        overlayHost.addView(dock, params);
        root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            if (screen != Screen.HOME) return;
            boolean keyboard;
            if (Build.VERSION.SDK_INT >= 30 && root.getRootWindowInsets() != null) {
                keyboard = root.getRootWindowInsets().isVisible(WindowInsets.Type.ime());
            } else {
                android.graphics.Rect visible = new android.graphics.Rect();
                root.getWindowVisibleDisplayFrame(visible);
                keyboard = root.getRootView().getHeight() - visible.bottom > dp(110);
            }
            int visibility = keyboard ? View.GONE : View.VISIBLE;
            if (dock.getVisibility() != visibility) {
                dock.setVisibility(visibility);
                content.setPadding(0, 0, 0, keyboard || glass.experimentalGlass() ? 0 : glass.dockInset());
            }
        });
        setContentView(root);
    }

    private FrameLayout insetSurface(FrameLayout parent) {
        var surface = new FrameLayout(this);
        parent.addView(surface);
        surface.setPadding(0,0,0,dp(12));
        if (Build.VERSION.SDK_INT >= 35) {
            surface.setOnApplyWindowInsetsListener((view,insets) -> {
                var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom + dp(12));
                return insets;
            });
        }
        return surface;
    }

    private void show(Screen next) {
        if (firstSetupOpen && screen == Screen.CONNECTION && next != Screen.CONNECTION) {
            firstSetupOpen = false;
            preferences.edit().putBoolean("serviceSetupSeen", true).apply();
        }
        boolean entering = !pageShown || screen != next;
        if (next != Screen.FORWARD) forwardSelection = Collections.emptyList();
        if (messageActions != null) messageActions.dismiss();
        feedback.clear();
        if (chat != null) { cancelNote(); stopAudio(); }
        removeCharacterMenu();
        closeImagePreview();
        if (content.getChildAt(0) instanceof CharacterDetailsPage page) detailsPosition = page.position();
        settingsKeyboard();
        if (screen == Screen.THEME && next != Screen.THEME) {
            pendingWallpaper = null;
            AppTheme.discard(this, temporaryWallpaper);
            temporaryWallpaper = "";
            themePage = null;
            themeDraft = null;
        }
        if (next == Screen.HOME || next == Screen.SETTINGS || next == Screen.CHAT || next == Screen.WORLD) {
            history.clear();
            detailsPosition = null;
            friendSearch = null;
        }
        if (chat != null) {
            preferences.edit().putString(scope + ":draft:" + chatOrigin, chat.input.getText().toString()).apply();
            chat = null;
        }
        screen = next;
        glass.setClearPage(next == Screen.HOME || next == Screen.SETTINGS);
        useWorldDock(null);
        content.removeAllViews();
        boolean fixedDock = next == Screen.HOME || next == Screen.SETTINGS;
        boolean tabs = fixedDock || next == Screen.WORLD;
        content.setPadding(0,0,0, fixedDock && !glass.experimentalGlass() ? glass.dockInset() : 0);
        dock.animate().cancel();
        worldDockHidden = false;
        dock.setTranslationY(0);
        dock.setVisibility(tabs ? View.VISIBLE : View.GONE);
        if (tabs) buildDock();
        switch (next) {
            case HOME:
                groupHistory = null;
                groupMessageTarget = null;
                homeGroups = readHomeGroups();
                content.addView(pages.inbox(contacts(), previews, incomingTimes, homeGroups));
                break;
            case GROUP_CHAT: content.addView(groupChatPage()); break;
            case GROUP_INFO: content.addView(groupInfoPage()); break;
            case GROUP_HISTORY: content.addView(groupHistoryPage()); break;
            case GROUP_EDITOR: content.addView(groupEditorPage()); break;
            case FIND:
                if (friendSearch == null) friendSearch = pages.discover(discoverableContacts(), discoverySummaries());
                content.addView(friendSearch);
                break;
            case PROFILE:
                content.addView(characterDetails(profileId));
                break;
            case CHAT:
                chatOrigin = character;
                chat = new ChatPage(this,glass,person(character),name(character),new ChatPage.Actions() {
                    public void back() { show(Screen.HOME); }
                    public void profile() { openProfile(character); }
                    public void more() { enter(Screen.DETAILS); }
                    public void call(boolean video) { beginCall(video); }
                    public void send() { MainActivity.this.send(); }
                    public boolean sendSticker(ChatStickers.Sticker sticker) { return MainActivity.this.sendSticker(sticker); }
                    public void messageAction(ChatPage.MessageAction op, List<ChatTimeline.Row> rows) { actOnMessages(op, rows); }
                    public void plusAction(ChatPage.PlusAction op) { composerAction(op); }
                    public boolean startVoice() { return startNote(); }
                    public float voiceLevel() { return voiceNotes.level(); }
                    public void finishVoice(boolean convert) {
                        if (voiceTarget == null || voiceTarget != chat) return;
                        reviewVoice = convert;
                        voiceNotes.finishCapture();
                    }
                    public void cancelVoice() { cancelNote(); }
                    public void submitVoiceReview(boolean original, String edited) { MainActivity.this.submitVoiceReview(original, edited); }
                    public void translateVoiceReview(String text) { translateReview(text); }
                    public void openAttachment(ChatTimeline.Row row) { openMedia(row); }
                    public boolean beginAudioSeek(String bubble) { return chatPlayback.beginSeek(bubble); }
                    public void seekAudio(String bubble, float fraction) { chatPlayback.seek(bubble, fraction); }
                    public void cancelAudioSeek(String bubble) { chatPlayback.cancelSeek(bubble); }
                    public void appointmentAction(ChatPage.AppointmentAction action, String id) {
                        handleAppointment(action, id);
                    }
                });
                content.addView(chat);
                chat.setAssistClient(api);
                chat.setShowNarration(preferences.getBoolean(narrationKey(character), false));
                chat.input.setText(preferences.getString(scope + ":draft:" + character,""));
                chat.input.setSelection(chat.input.length());
                showPendingAttachment();
                loadReplyLanguages(character, chat);
                refreshControls();
                render();
                refreshNarrativeCard(chat, character, branch);
                break;
            case WORLD:
                content.addView(worldView());
                revealDock();
                break;
            case GENERATED_STORIES:
                var stories = new GeneratedStoryPage(this, glass, this::onBackPressed, this::pickStoryPackage,
                        () -> enter(Screen.GENERATE_STORY), this::playGeneratedStory, this::deleteGeneratedStory, this::name);
                content.addView(stories);
                stories.startLoading(R.string.shell_loading);
                loadGeneratedStories(stories);
                break;
            case NARRATIVE_ARCHIVE:
                var archive = new NarrativeArchivePage(this, glass, this::onBackPressed, this::chooseNarrative,
                        this::loadNarrativeDetails);
                content.addView(archive);
                archive.startLoading(R.string.shell_loading);
                loadNarrativeArchive(archive);
                break;
            case NARRATIVE_BOOKING:
                var bookingArc = narrativeArc;
                var bookingChoice = narrativeChoice;
                boolean reconfirm = bookingArc.has("appointmentRecovery");
                var booking = new LifeEventPage.NarrativeBooking(bookingArc.optString("title"), bookingArc.optString("sceneId"),
                        reconfirm ? null : narrativeTime(bookingArc, "startAtUtc", "suggestedStartAtUtc"),
                        reconfirm ? null : narrativeTime(bookingArc, "endAtUtc", "suggestedEndAtUtc"),
                        reconfirm,
                        (scene, start, end) -> applyNarrativeChoice(bookingArc, bookingChoice, scene, start, end));
                content.addView(new LifeEventPage(this, glass, PhoneClient.open(this).proactive(),
                        bookingArc.optString("ownerId"), null, this::onBackPressed, date -> onBackPressed(), "", null, booking)
                        .checkpointBoundary(runtime::prepareWorldSwitch));
                break;
            case GENERATE_STORY:
                showStoryGeneration();
                break;
            case SETTINGS:
                content.addView(new SettingsPage(this, glass, this::settings, () -> enter(Screen.AGENT_SETTINGS),
                        () -> ProfileEditor.open(this, false), () -> ProfileEditor.open(this, true),
                        () -> enter(Screen.THEME), () -> enter(Screen.LOGS), () -> enter(Screen.FAVORITES),
                        () -> enter(Screen.CHARACTER_CARDS), () -> enter(Screen.WORLD_BOOKS),
                        () -> enter(Screen.ASR_SETTINGS),
                        () -> enter(Screen.RESOURCES), () -> enter(Screen.LIFE), () -> enter(Screen.RELATIONSHIPS), () -> enter(Screen.ABOUT),
                        () -> enter(Screen.PERFORMANCE)));
                break;
            case RELATIONSHIPS:
                try {
                    var map = PhoneClient.open(this).relationshipMap();
                    content.addView(new RelationshipMapPage(this, glass, map, conversation == null ? null : api, this::onBackPressed));
                } catch (Exception error) {
                    content.addView(new SecondaryPage(this, glass, getString(R.string.relationship_title), this::onBackPressed));
                    notice(getString(R.string.relationship_save_error));
                }
                break;
            case PERFORMANCE:
                content.addView(new PerformancePage(this, glass, this::onBackPressed));
                break;
            case ABOUT:
                content.addView(new AboutPage(this, glass, this::onBackPressed));
                break;
            case RESOURCES:
                content.addView(new ResourceManagementPage(this, glass, this::onBackPressed));
                break;
            case LIFE:
                content.addView(new LifeSettingsPage(this, glass, PhoneClient.open(this).proactive(),
                        "", this::onBackPressed,
                        owner -> { lifeCharacter = owner; lifeDate = null; enter(Screen.LIFE_ROLE); }));
                break;
            case LIFE_ROLE:
                content.addView(new LifeTimelinePage(this, glass, PhoneClient.open(this).proactive(),
                        lifeCharacter, lifeDate, this::onBackPressed, () -> enter(Screen.LIFE_ROLE_SETTINGS),
                        () -> enter(Screen.LIFE_ROLE_PICKER), date -> lifeDate = date,
                        id -> { lifeAppointment = id; enter(Screen.LIFE_EVENT); },
                        NarrativeDirector.enabled(this) ? () -> openNarrativeArchive(lifeCharacter) : null));
                break;
            case LIFE_ROLE_PICKER:
                var picker = new SecondaryPage(this, glass, getString(R.string.life_calendar_pick_character), this::onBackPressed);
                var people = new ArrayList<>(ModelContacts.ALL);
                people.add(ModelContacts.ROBIN);
                for (var person : people) picker.action(person.name, () -> {
                    lifeCharacter = person.id;
                    onBackPressed();
                });
                content.addView(picker);
                break;
            case LIFE_ROLE_SETTINGS:
                content.addView(new LifeSettingsPage(this, glass, PhoneClient.open(this).proactive(),
                        lifeCharacter, this::onBackPressed, owner -> {}));
                break;
            case LIFE_EVENT:
                content.addView(new LifeEventPage(this, glass, PhoneClient.open(this).proactive(),
                        lifeCharacter, lifeDate, this::onBackPressed,
                        date -> { lifeDate = date; onBackPressed(); }, lifeAppointment, null)
                        .checkpointBoundary(runtime::prepareWorldSwitch));
                break;
            case AGENT_SETTINGS: case AGENT_TASKS: case AGENT_TASK: case AGENT_SEARCH:
            case AGENT_SKILLS: case AGENT_MCP: case AGENT_LINUX: case AGENT_FILES: case AGENT_ROLE:
                content.addView(new AgentPage(this, glass, PhoneAgent.open(this),
                        AgentPage.Section.valueOf(next.name().substring("AGENT_".length())), agentTaskId,
                        agentOwner, agentOwner.isEmpty() ? "" : name(agentOwner), this::onBackPressed,
                        section -> enter(Screen.valueOf("AGENT_" + section.name())),
                        id -> { agentTaskId = id; enter(Screen.AGENT_TASK); },
                        () -> enter(Screen.AGENT_LLM), () -> enter(Screen.AGENT_TERMINAL)));
                break;
            case AGENT_TERMINAL:
                content.addView(new LinuxTerminalPage(this, glass, PhoneAgent.open(this), this::onBackPressed));
                break;
            case AGENT_LLM:
                content.addView(new ServiceConfigPage(this, glass, PhoneClient.open(this), false,
                        this::onBackPressed, preferences));
                break;
            case CHARACTER_CARDS:
            case WORLD_BOOKS:
                content.addView(new CharacterCardFlow(this, glass, conversation == null ? null : api,
                        next == Screen.WORLD_BOOKS, this::onBackPressed,
                        () -> { if (conversation != null) refreshLists(); }, this::branchFor, this::select, this::openProfile, this::openMedia, scope));
                break;
            case FAVORITES:
                content.addView(toolsForChat().favoritesPage(this::onBackPressed, this::openMedia));
                break;
            case LOGS: {
                B6Client logClient = phoneMode() ? PhoneClient.open(this) : conversation == null ? null : api;
                content.addView(new FlowLogsPage(this, glass, logClient, this::name, this::onBackPressed));
                break;
            }
            case ASR_SETTINGS:
                content.addView(new AsrSettingsPage(this, glass, this::onBackPressed));
                break;
            case THEME:
                themePage = new ThemePage(this, glass, themeDraft != null ? themeDraft : appearance, appearance.uiScale,
                        this::onBackPressed, this::pickWallpaper, this::saveTheme,
                        language -> { if (AppLocale.set(this, language)) recreate(); });
                content.addView(themePage);
                break;
            case DETAILS:
                content.addView(characterDetails(character));
                break;
            case CHARACTER_STATE_DETAIL:
                content.addView(stateDetailPage());
                break;
            case CHARACTER_STATE_HISTORY: {
                String owner = stateCharacter, room = stateBranch;
                content.addView(new CharacterStateHistoryPage(this, glass, this::onBackPressed,
                        (filter, offset, result) -> {
                            if (conversation == null) result.accept(null);
                            else conversation.characterState(owner, room, filter, offset, result);
                        }));
                break;
            }
            case MEMORY_TREE:
                JSONObject activeRoom = branchFor(memoryCharacter);
                content.addView(new MemoryTreePage(this, glass, api, memoryCharacter, name(memoryCharacter),
                        activeRoom == null ? "" : activeRoom.optString("id"), this::onBackPressed,
                        this::select, this::openMedia, this::forkMemoryCheckpoint));
                break;
            case FORWARD:
                content.addView(forwardPage());
                break;
            case SESSIONS:
            case NEW_SESSION:
                content.addView(sessionPage(next == Screen.NEW_SESSION));
                break;
            case CONNECTION:
                content.addView(connectionPage());
                break;
            case LLM_SERVICE:
            case TTS_SERVICE:
                content.addView(new ServiceConfigPage(this, glass, api, next == Screen.TTS_SERVICE,
                        this::onBackPressed, preferences));
                break;
            case SELFIE_SERVICE:
                content.addView(selfieServicePage());
                break;
            case CHARACTER_VOICE:
                content.addView(new CharacterVoicePage(this, glass, api, voiceCharacter, name(voiceCharacter),
                        null, this::onBackPressed, null));
                break;
            case REPLY_LANGUAGES: {
                String owner = languageCharacter;
                B6Client client = api;
                content.addView(new ReplyLanguagePage(this, glass, client, owner, name(owner), this::onBackPressed,
                        result -> {
                            if (api == client) {
                                rememberReplyLanguages(owner, result);
                                if (chat != null && owner.equals(character)) chat.setReplyTranslation(result);
                                JSONObject room = branchFor(owner);
                                if (room != null && conversation != null) readPreview(room.optString("id"), owner);
                            }
                        }));
                break;
            }
            case DIALOGUE_ATTENTION:
                content.addView(new AttentionPage(this, glass, this::onBackPressed, api,
                        attentionRoom, name(attentionCharacter) + " · " + branchLabel(attentionRoom),
                        preferences.getString(scope + ":draft:" + attentionCharacter, "")));
                break;
            case CALL:
                callPage = new VoiceCallPage(this, glass, name(character), person(character),
                        videoCall, this::muteCall, this::routeCall, this::hangup,
                        videoCall || !hasCharacterModel(character) ? null : this::upgradeVideoCall);
                content.addView(callPage);
                break;
        }
        if (entering) HostMotion.page(content.getChildAt(0));
        pageShown = true;
        content.requestFocus();
    }

    private void buildDock() {
        DockTabs dockTabs = dock.findViewWithTag(DockTabs.class);
        if (dockTabs == null) {
            dock.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            dock.setFocusable(false);
            View capsule = dock == standardDock ? glass.selectedDockTab() :
                    GlassScene.worldControl(this, glass, null, glass.dark ? 0x78638176 : 0xa1f8fffb, GlassUi.PILL);
            dockTabs = new DockTabs(this, capsule);
            dockTabs.setTag(DockTabs.class);
            dockTabs.setPadding(dp(5), dp(4), dp(5), dp(4));
            addTab(dockTabs, Screen.HOME, getString(R.string.host_ui_home), "chat");
            addTab(dockTabs, Screen.WORLD, getString(R.string.host_ui_world), "world");
            addTab(dockTabs, Screen.SETTINGS, getString(R.string.host_ui_settings), "settings");
            dock.addView(dockTabs, new FrameLayout.LayoutParams(-1, -1));
        }
        dockTabs.select(screen == Screen.WORLD ? 1 : screen == Screen.SETTINGS ? 2 : 0);
    }

    private WorldPage worldView() {
        String worldId = runtime.world().worldSaveId();
        String previewKey = worldId.equals(LivingWorld.DEFAULT_WORLD) ? "world_preview" : "world_preview:" + worldId;
        String name = "";
        if (WorldRegistry.enabled(this) && !worldId.equals(LivingWorld.DEFAULT_WORLD)) {
            try (var store = new PhoneStore(this)) {
                var saved = new WorldRegistry(this, store).find(worldId);
                if (saved != null) name = saved.name();
            } catch (Exception error) { android.util.Log.w("CampusWorld", "World title unavailable", error); }
        }
        return new WorldPage(this, glass, preferences.getString(previewKey, ""),
                selected -> preferences.edit().putString(previewKey, selected).apply(),
                this::hideDock, this::revealDock,
                runtime::openWardrobe, runtime::openExploration, runtime::openStory, () -> enter(Screen.GENERATED_STORIES),
                NarrativeDirector.enabled(this) ? () -> openNarrativeArchive("") : null, runtime.world(), name,
                phoneMode() ? this::openWorldManagement : null);
    }

    private boolean worldOperationPending;

    private void openWorldManagement() {
        if (!WorldRegistry.enabled(this)) {
            new android.app.AlertDialog.Builder(this).setTitle("平行世界")
                    .setMessage("启用世界存档、检查点和时间线。")
                    .setNegativeButton("取消", null).setPositiveButton("启用", (dialog, button) -> {
                        preferences.edit().putBoolean(WorldRegistry.ENABLED, true).apply();
                        openWorldManagement();
                    }).show();
            return;
        }
        GlassScene liveMap = content.getChildAt(0) instanceof WorldPage world ? world.liveMap() : null;
        new WorldManagementPage(this, glass, runtime.world(), liveMap, new WorldManagementPage.Host() {
            public void run(boolean boundary, WorldManagementPage.Operation operation, Runnable complete) {
                runWorldOperation(boundary, operation, complete);
            }
            public void switchTo(String world) { switchWorld(world); }
            public void backup(boolean restore) { pickWorldBackup(restore); }
        }).open();
    }

    private void pickWorldBackup(boolean restore) {
        var picker = new Intent(restore ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(restore ? "*/*" : "application/octet-stream");
        if (!restore) picker.putExtra(Intent.EXTRA_TITLE, "次元通信-" + java.time.LocalDate.now() + ".dimworld");
        try { startActivityForResult(picker, restore ? IMPORT_WORLD_BACKUP : EXPORT_WORLD_BACKUP); }
        catch (android.content.ActivityNotFoundException error) { notice("当前设备无法打开文件选择器。"); }
    }

    private void transferWorldBackup(android.net.Uri document, boolean restore) {
        runWorldOperation(true, store -> {
            var resolver = getContentResolver();
            if (restore) {
                try (var input = resolver.openInputStream(document)) {
                    if (input == null) throw new IOException("backup_input");
                    WorldBackup.importArchive(this, store, input);
                }
            } else {
                var archive = java.nio.file.Files.createTempFile(getCacheDir().toPath(), "world-export-", ".dimworld");
                try {
                    try (var staged = java.nio.file.Files.newOutputStream(archive)) {
                        WorldBackup.exportArchive(this, store, staged);
                    }
                    try (var output = resolver.openOutputStream(document, "wt")) {
                        if (output == null) throw new IOException("backup_output");
                        java.nio.file.Files.copy(archive, output);
                    }
                } finally { java.nio.file.Files.deleteIfExists(archive); }
            }
        }, () -> {
            if (restore) {
                connect();
                show(Screen.WORLD);
            }
            notice(restore ? "备份已恢复。" : "世界存档已导出。");
        });
    }

    private void forkMemoryCheckpoint(String checkpoint) {
        if (checkpoint.isBlank() || !WorldRegistry.enabled(this)) return;
        var name = new android.widget.EditText(this);
        name.setSingleLine(true);
        name.setText("记忆平行路线");
        new android.app.AlertDialog.Builder(this).setTitle("从此节点创建平行世界").setView(name)
                .setNegativeButton("取消", null).setPositiveButton("创建", (dialog, button) -> {
                    var operation = java.util.UUID.randomUUID();
                    runWorldOperation(false, store -> new WorldCheckpoint(this, store)
                            .fork(checkpoint, name.getText().toString(), operation, runtime.world()),
                            this::openWorldManagement);
                }).show();
    }

    private void runWorldOperation(boolean boundary, WorldManagementPage.Operation operation, Runnable complete) {
        if (worldOperationPending || boundary && !runtime.prepareWorldSwitch()) {
            notice("正在保存当前互动，请稍后重试。");
            return;
        }
        worldOperationPending = true;
        var expected = WorldScope.capture(this);
        if (boundary && api instanceof PhoneClient phone) phone.cancelWorldWork(expected);
        storyWorker.execute(() -> {
            Exception failure = null;
            try (var store = new PhoneStore(this)) {
                if (!expected.current(this)) throw new IllegalStateException("world_changed");
                operation.run(store);
            } catch (Exception error) { failure = error; }
            Exception result = failure;
            runOnUiThread(() -> {
                worldOperationPending = false;
                if (isDestroyed()) return;
                if (result == null) complete.run();
                else {
                    android.util.Log.w("CampusWorld", "World operation failed", result);
                    String reason = String.valueOf(result.getMessage());
                    String feedback = switch (reason) {
                        case "checkpoint_in_use" -> "有平行世界从此检查点出发，请保留这个检查点。";
                        case "backup_world_conflict", "backup_record_conflict", "backup_card_conflict" ->
                                "这份备份和当前存档有重复内容。请选择其他备份，或在空白安装中恢复。";
                        case "backup_version" -> "这份备份需要匹配的应用和资源版本。";
                        case "backup_size" -> "存档未完成。新版支持最多 1 GiB、100 万条记录，每条最多 24 MiB。旧版备份最多 32 MiB。";
                        case "backup_checksum", "backup_format" -> "文件不完整或格式不正确，请选择另一份存档备份。";
                        default -> result instanceof android.database.sqlite.SQLiteFullException
                                ? "存档操作未完成。请释放设备空间后重试。"
                                : "世界存档操作未完成，请检查文件和设备可用空间后重试。";
                    };
                    notice(feedback);
                }
            });
        });
    }

    private void switchWorld(String world) { switchWorld(world, () -> {}); }

    private void switchWorld(String world, Runnable arrival) {
        var previous = WorldScope.capture(this);
        if (world.equals(previous.worldId())) return;
        runWorldOperation(true, store -> new WorldRegistry(this, store).switchTo(previous, world), () -> {
            LifeJob.cancelWorld(previous);
            stopAudio();
            branch = "";
            character = "";
            groupId = "";
            latest = new JSONObject();
            branches = new JSONArray();
            previews.clear();
            incoming.clear();
            incomingTimes.clear();
            storyPackages = new StoryPackageStore(this);
            connect();
            show(Screen.WORLD);
            arrival.run();
        });
    }

    private String roomKey(String actor) {
        return phoneMode() ? PhoneStore.roomKey(runtime.world().worldSaveId(), actor) : scope + ":room:" + actor;
    }

    private void openNarrativeArchive(String actor) {
        narrativeActor = actor;
        enter(Screen.NARRATIVE_ARCHIVE);
    }

    private void refreshNarrativeCard(ChatPage page, String actor, String room) {
        if (page == null || room.isEmpty() || !(api instanceof PhoneClient) || !NarrativeDirector.enabled(this)) return;
        storyWorker.execute(() -> {
            try (var store = new PhoneStore(this)) {
                var world = runtime.world();
                var rows = NarrativeDirector.list(store, world.worldSaveId(), actor, room, world.now());
                String title = "";
                for (int i = 0; i < rows.length(); i++) {
                    var arc = rows.optJSONObject(i);
                    if (arc != null && arc.optJSONArray("choices") != null && arc.optJSONArray("choices").length() != 0) {
                        title = arc.optString("title");
                        break;
                    }
                }
                String invitation = title;
                runOnUiThread(() -> {
                    if (chat == page && room.equals(branch))
                        page.showNarrative(invitation, () -> openNarrativeArchive(actor));
                });
            } catch (Exception error) {
                android.util.Log.w("CampusWorld", "Could not load narrative for chat", error);
            }
        });
    }

    private void loadNarrativeArchive(NarrativeArchivePage page) {
        String actor = narrativeActor;
        storyWorker.execute(() -> {
            try (var store = new PhoneStore(this)) {
                var contact = PhoneClient.open(this).proactive();
                var world = runtime.world();
                var branches = new java.util.LinkedHashMap<String, String>();
                if (actor.isEmpty()) for (var person : ModelContacts.ALL) {
                    String room = contact.activeRoom(person.id);
                    if (!room.isEmpty()) branches.put(person.id, room);
                }
                else {
                    String room = contact.activeRoom(actor);
                    if (!room.isEmpty()) branches.put(actor, room);
                }
                var unique = new java.util.LinkedHashMap<String, JSONObject>();
                if (NarrativeDirector.enabled(this)) for (var entry : branches.entrySet()) {
                    var visible = NarrativeDirector.list(store, world.worldSaveId(), entry.getKey(), entry.getValue(), world.now());
                    for (int i = 0; i < visible.length(); i++) {
                        var row = visible.getJSONObject(i);
                        String id = row.getString("arcId");
                        var previous = unique.get(id);
                        if (previous == null || "AVAILABLE".equals(previous.optString("status")))
                            unique.put(id, row);
                    }
                }
                var rows = new JSONArray(unique.values());
                runOnUiThread(() -> { if (page == content.getChildAt(0)) page.show(rows); });
            } catch (Exception error) {
                android.util.Log.w("CampusWorld", "Could not load narrative archive", error);
                runOnUiThread(() -> { if (page == content.getChildAt(0)) page.show(new JSONArray()); });
            }
        });
    }

    private void loadNarrativeDetails(NarrativeArchivePage page, JSONObject selected) {
        storyWorker.execute(() -> {
            try (var store = new PhoneStore(this)) {
                var world = runtime.world();
                String actor = selected.getString("ownerId");
                String room = PhoneClient.open(this).proactive().activeRoom(actor);
                if (!NarrativeDirector.enabled(this) || !room.equals(selected.optString("branchId"))
                        || !world.worldSaveId().equals(selected.optString("worldId"))) throw PhoneClient.missing();
                var visible = NarrativeDirector.list(store, world.worldSaveId(), actor, room, world.now());
                for (int i = 0; i < visible.length(); i++) {
                    JSONObject arc = visible.getJSONObject(i);
                    if (!selected.getString("arcId").equals(arc.getString("arcId"))
                            || !"RESOLVED".equals(arc.optString("status"))) continue;
                    var route = store.get("branch", room);
                    var details = NarrativeArchivePage.readDetails(store, world, route, arc);
                    runOnUiThread(() -> { if (page == content.getChildAt(0)) page.showDetails(details); });
                    return;
                }
                throw PhoneClient.missing();
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (page == content.getChildAt(0)) notice(getString(R.string.narrative_details_empty));
                });
            }
        });
    }

    private void chooseNarrative(JSONObject arc, JSONObject choice) {
        String action = choice.optString("action");
        if (!"ENTER".equals(action) && WorldCheckpoint.automaticEnabled(preferences)
                && !runtime.prepareWorldSwitch()) {
            notice("正在保存当前互动，请稍后再确认。");
            return;
        }
        boolean needsBooking = "MODIFY".equals(action) || "ACCEPT".equals(action)
                && NarrativeTemplates.TRAINING.equals(arc.optString("templateId"));
        if (needsBooking) {
            narrativeArc = arc;
            narrativeChoice = choice;
            enter(Screen.NARRATIVE_BOOKING);
            return;
        }
        storyWorker.execute(() -> {
            try {
                JSONObject updated = applyNarrativeChoice(arc, choice, arc.optString("sceneId"), null, null);
                runOnUiThread(() -> {
                    if (screen != Screen.NARRATIVE_ARCHIVE) return;
                    boolean resumeEncounter = "CONTINUE".equals(action) && "encounter".equals(updated.optString("stage"));
                    boolean visitCompanions = "CONTINUE".equals(action) && "followup".equals(updated.optString("stage"))
                            && NarrativeTemplates.HELP.equals(updated.optString("templateId"));
                    if ("ENTER".equals(action) || resumeEncounter || visitCompanions) openNarrativeScene(updated, arc);
                    else if ("EXPLAIN".equals(action)) openChat(arc.optString("ownerId"));
                    else if (content.getChildAt(0) instanceof NarrativeArchivePage page) loadNarrativeArchive(page);
                });
            } catch (Exception error) {
                runOnUiThread(() -> notice(error instanceof WorldCheckpoint.AutomaticUnavailable
                        ? "自动检查点已达到预算。请在世界时间线调整预算后重试。"
                        : getString(R.string.narrative_choice_unavailable)));
            }
        });
    }

    private JSONObject applyNarrativeChoice(JSONObject arc, JSONObject choice, String scene,
                                            java.time.Instant start, java.time.Instant end) throws Exception {
        try (var store = new PhoneStore(this)) {
            var world = runtime.world();
            return NarrativeDirector.choose(this, store, world, arc.optString("arcId"), arc.optString("ownerId"),
                    arc.optString("branchId"), choice.optString("choiceId"), scene, start, end, world.now());
        }
    }

    private void openNarrativeScene(JSONObject updated, JSONObject prior) {
        var world = runtime.world();
        String venue = updated.optString("sceneId", prior.optString("sceneId"));
        var cast = new java.util.LinkedHashSet<String>();
        var actors = prior.optJSONArray("participants");
        for (int i = 0; actors != null && i < actors.length(); i++) cast.add(actors.optString(i));
        for (var group : WorldScenes.read(this)) {
            var capability = world.scene(group.id());
            if (capability == null || !venue.equals(capability.sceneId())) continue;
            String period = cast.size() == 2 ? "noon" : world.timePeriod();
            var scene = group.variants().stream().filter(item -> item.slug().endsWith("-" + period))
                    .findFirst().orElse(group.defaultScene());
            if (runtime.openNarrativeExploration(group, scene, prior.optString("ownerId"), cast)) return;
            break;
        }
        notice(getString(R.string.narrative_choice_unavailable));
    }

    private static java.time.Instant narrativeTime(JSONObject arc, String key, String fallback) {
        String time = arc.optString(key, arc.optString(fallback));
        return time.isEmpty() ? null : java.time.Instant.parse(time);
    }

    private void loadGeneratedStories(GeneratedStoryPage page) {
        storyWorker.execute(() -> {
            try { showStoryPackages(page, storyPackages.list(), null); }
            catch (IOException error) { showStoryPackages(page, null, getString(R.string.generated_story_store_failed, error.getMessage())); }
        });
    }

    private void showStoryGeneration() {
        try {
            var compiler = PhoneStoryGeneration.compiler(this);
            content.addView(new StoryGenerationPage(this, glass, this::onBackPressed,
                    compiler.options(this::name, this::storyLocationName, this::storyTimeName),
                    storyLanguages(), this::saveStoryLanguages, request -> {
                        if (content.getChildAt(0) instanceof StoryGenerationPage page) generateStory(page, compiler, request);
                    }));
        } catch (Exception error) {
            content.addView(new StoryGenerationPage(this, glass, this::onBackPressed, new JSONObject(),
                    storyLanguages(), this::saveStoryLanguages, request -> {}));
        }
    }

    private String storyLocationName(String place) {
        return getString(switch (place) {
            case "academy" -> R.string.campus_map_gate;
            case "courtyard" -> R.string.campus_map_courtyard;
            case "dormitory" -> R.string.world_scene_dormitory;
            case "river" -> R.string.world_scene_riverbed;
            case "dance" -> R.string.campus_map_practice;
            case "hall" -> R.string.campus_map_venue;
            default -> R.string.campus_map_teaching;
        });
    }

    private String storyTimeName(String time) {
        return getString(switch (time) {
            case "morning" -> R.string.world_scene_time_morning;
            case "evening" -> R.string.world_scene_time_evening;
            case "night" -> R.string.world_scene_time_night;
            default -> R.string.story_generation_noon;
        });
    }

    private ReplyLanguages storyLanguages() {
        try { return ReplyLanguages.read(new JSONObject(preferences.getString("story_reply_languages", ""))); }
        catch (B6Client.Failure | org.json.JSONException error) { return ReplyLanguages.DEFAULTS; }
    }

    private void saveStoryLanguages(ReplyLanguages languages) {
        try { preferences.edit().putString("story_reply_languages", languages.json().toString()).apply(); }
        catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }

    private void generateStory(StoryGenerationPage page, OnDeviceStoryCompiler compiler, JSONObject request) {
        var providers = new PhoneProviders(this);
        if (!providers.hasChat()) {
            page.generationFailed(getString(R.string.story_generation_chat_model_required));
            return;
        }
        var control = page.generating();
        var store = storyPackages;
        String world = WorldScope.capture(this).worldId();
        storyWorker.execute(() -> {
            try (var scenePreload = new ScenePreloader(this)) {
                if (scenePreload.content != null)
                    scenePreload.schedule(scenePreload.content.storyScene(compiler.sceneBinding(request)), 0, control::isCancelled);
                var phone = PhoneClient.open(this);
                try (var rolling = new RollingStory(store.rollingStorage(), control,
                        (script, node) -> StorySpeech.prepareLine(phone, script, node, getCacheDir(), control),
                        session -> runOnUiThread(() -> {
                            if (control.isCancelled() || isDestroyed() || page != content.getChildAt(0)) {
                                session.releasePlayer();
                                return;
                            }
                            page.generationFinished();
                            onBackPressed();
                            if (!runtime.openRollingStory(store, session)) session.releasePlayer();
                        }))) {
                    StoryPackageStore.Version version;
                    int status = R.string.story_generation_ready;
                    try {
                        var cast = compiler.promptInventory(request).getJSONArray("cast");
                        var castIds = new java.util.LinkedHashSet<String>();
                        for (int i = 0; i < cast.length(); i++) castIds.add(cast.getJSONObject(i).getString("characterId"));
                        var result = PhoneStoryGeneration.generate(providers, compiler, request, this::name,
                                character -> phone.storyPersona(character, world), control, rolling,
                                phone.relationshipEdits(world, castIds));
                        rolling.offer(result, 0, true);
                    } catch (Exception error) {
                        control.check();
                        if (rolling.resetBeforePlayback()) throw error;
                        status = R.string.story_generation_shortened;
                    }
                    try {
                        version = rolling.finish(store, status == R.string.story_generation_shortened);
                    } catch (Exception error) {
                        rolling.endWithAvailableLines();
                        throw error;
                    }
                    String message = getString(status);
                    var versions = store.list();
                    runOnUiThread(() -> {
                        if (control.isCancelled() || isDestroyed()) return;
                        runtime.rollingStorySaved(rolling);
                        if (store == storyPackages && content.getChildAt(0) instanceof GeneratedStoryPage library) {
                            library.show(versions, false, message);
                            library.select(version);
                        }
                    });
                }
            } catch (Exception error) {
                if (control.isCancelled()) return;
                android.util.Log.w("CampusB7", "STORY_LOCAL_GENERATION_FAILED " + error.getClass().getSimpleName());
                runOnUiThread(() -> {
                    if (control.isCancelled() || isDestroyed()) return;
                    if (page == content.getChildAt(0)) page.generationFailed(storyGenerationError(error));
                    else if (content.getChildAt(0) instanceof GeneratedStoryPage library)
                        library.showNotice(storyGenerationError(error));
                });
            }
        });
    }

    private String storyGenerationError(Exception error) {
        if (error instanceof OnDeviceStoryCompiler.LengthMismatch)
            return getString(R.string.story_error_length);
        if (error instanceof B6Client.Failure failure) {
            if (failure.status == 401 || failure.status == 403)
                return getString(R.string.story_generation_chat_model_unauthorized);
            return getString(R.string.story_generation_failed_code, getString(R.string.story_generation_failed), failure.code);
        }
        return getString(R.string.story_generation_failed);
    }

    private void pickStoryPackage() {
        var picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try { startActivityForResult(picker, PICK_STORY_PACKAGE); }
        catch (android.content.ActivityNotFoundException error) {
            if (content.getChildAt(0) instanceof GeneratedStoryPage page)
                page.showNotice(getString(R.string.generated_story_import_failed, error.getMessage()));
        }
    }

    private void importStoryPackage(GeneratedStoryPage page, Uri uri) {
        page.show(null, true, getString(R.string.generated_story_importing));
        storyWorker.execute(() -> {
            long started = android.os.SystemClock.elapsedRealtime();
            try (var input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException(getString(R.string.story_unavailable));
                var version = storyPackages.importPackage(input);
                android.util.Log.i("CampusB7", "STORY_PACKAGE_IMPORTED script=" + version.scriptId +
                        " revision=" + version.revisionId + " import_ms=" + (android.os.SystemClock.elapsedRealtime() - started));
                showStoryPackages(page, storyPackages.list(), getString(R.string.generated_story_importing_done));
            } catch (IOException | SecurityException error) {
                showStoryPackages(page, null, getString(R.string.generated_story_import_failed, error.getMessage()));
            }
        });
    }

    private void playGeneratedStory(StoryPackageStore.Version version) {
        if (!(content.getChildAt(0) instanceof GeneratedStoryPage page)) return;
        page.showNotice(null);
        if (!runtime.openGeneratedStory(storyPackages, version)) loadGeneratedStories(page);
    }

    private void deleteGeneratedStory(StoryPackageStore.Version version) {
        if (!(content.getChildAt(0) instanceof GeneratedStoryPage page)) return;
        page.show(null, true, getString(R.string.generated_story_deleting));
        storyWorker.execute(() -> {
            try {
                storyPackages.delete(version);
                android.util.Log.i("CampusB7", "STORY_PACKAGE_DELETED script=" + version.scriptId + " revision=" + version.revisionId);
                showStoryPackages(page, storyPackages.list(), getString(R.string.generated_story_deleted));
            } catch (IOException error) {
                showStoryPackages(page, null, getString(R.string.generated_story_store_failed, error.getMessage()));
            }
        });
    }

    private void showStoryPackages(GeneratedStoryPage page, List<StoryPackageStore.Version> versions, String notice) {
        runOnUiThread(() -> {
            if (!isDestroyed() && page == content.getChildAt(0)) page.show(versions, false, notice);
        });
    }

    void profileSaved() {
        if (screen == Screen.SETTINGS && content.getChildAt(0) instanceof SettingsPage page)
            page.refreshProfile();
    }

    private void addTab(DockTabs tabs, Screen target, String name, String icon) {
        int ink = 0xff292929;
        tabs.addTab(glass.glyph(icon, ink), dp(25), label(name, 12, ink), () -> {
            if (screen != target) show(target);
        });
    }

    private void revealDock() {
        FrameLayout previousDock = dock;
        if (screen == Screen.WORLD && content.getChildAt(0) instanceof WorldPage page) {
            useWorldDock(page);
            page.setDockHidden(false);
        }
        if (!worldDockHidden && (dock == previousDock || dock.getTranslationY() == 0)) return;
        worldDockHidden = false;
        dock.animate().cancel();
        dock.setVisibility(View.VISIBLE);
        dock.animate().translationY(0).setDuration(200).start();
    }

    private void hideDock() {
        if (screen == Screen.WORLD && content.getChildAt(0) instanceof WorldPage page) {
            if (!worldDockHidden) useWorldDock(page);
            page.setDockHidden(true);
        }
        if (worldDockHidden) return;
        worldDockHidden = true;
        dock.animate().cancel();
        dock.animate().translationY(dp(92)).setDuration(240).withEndAction(() -> {
            if (screen == Screen.WORLD && worldDockHidden) dock.setVisibility(View.INVISIBLE);
        }).start();
    }

    private void useWorldDock(WorldPage worldPage) {
        boolean standard = worldPage == null;
        GlassScene liveMap = standard ? null : worldPage.liveMap();
        if (glass.experimentalGlass() || ((dock == standardDock) == standard && liveMap == worldDockBackdrop)) return;
        int index = overlayHost.indexOfChild(dock);
        var params = (FrameLayout.LayoutParams) dock.getLayoutParams();
        int visibility = dock.getVisibility();
        float offset = dock.getTranslationY();
        dock.animate().cancel();
        overlayHost.removeView(dock);
        worldDockBackdrop = liveMap;
        dock = standard ? standardDock : GlassScene.worldControl(this, glass, liveMap,
                glass.dark ? 0xc5233530 : 0xd8eef9f3, GlassUi.PILL);
        dock.setClickable(true);
        dock.setVisibility(visibility);
        dock.setTranslationY(offset);
        overlayHost.addView(dock, index, params);
        if (!standard) buildDock();
    }

    private List<ModelContacts.Person> discoverableContacts() {
        var people = new ArrayList<>(ModelContacts.ALL);
        people.add(ModelContacts.ROBIN);
        for (int index = 0; index < characters.length(); index++) {
            var entry = characters.optJSONObject(index);
            if (entry == null || entry.optString("card_id", "").isEmpty()) continue;
            String id = entry.optString("id", "");
            if (!id.isEmpty() && ModelContacts.find(id) == null) {
                String model = entry.optString("model_id", "");
                if (model.isEmpty()) model = ModelContacts.modelIdFor(entry.optJSONObject("persona_config"));
                people.add(ModelContacts.instance(id, entry.optString("name", id), model));
            }
        }
        return people;
    }

    private List<ModelContacts.Person> contacts() {
        var list = new ArrayList<ModelContacts.Person>();
        var added = preferences.getStringSet(scope + ":friends", Collections.emptySet());
        for (var person : discoverableContacts()) {
            if (list.size() < 8 || added.contains(person.id) || branchFor(person.id) != null) list.add(person);
        }
        return list;
    }

    private Set<String> pinnedContacts() {
        return preferences.getStringSet(scope + ":pinned", Collections.emptySet());
    }

    private void updateInbox() {
        if (screen == Screen.HOME) pages.refreshInbox(contacts(), previews, incomingTimes, homeGroups);
    }

    private GroupChats groups() { return PhoneClient.open(this).groups(); }

    private List<GroupChats.Group> readHomeGroups() {
        if (!phoneMode()) return List.of();
        try { return groups().groups(); }
        catch (Exception error) {
            android.util.Log.w("GroupChats", "Could not load home groups", error);
            return List.of();
        }
    }

    private View groupUnavailablePage() {
        var page = new SecondaryPage(this, glass, getString(R.string.group_inbox), this::onBackPressed);
        var message = new TextView(this);
        message.setText(R.string.group_storage_error);
        glass.text(message, 15, MUTED);
        page.body.addView(message);
        return page;
    }

    private View groupChatPage() {
        try {
            var group = groups().group(groupId);
            if (group != null) {
                String target = groupMessageTarget;
                groupMessageTarget = null;
                var page = new GroupChatPage(this, glass, groups(), group, target, this::onBackPressed,
                        () -> enter(Screen.GROUP_INFO), () -> attachments.pick(ChatAttachments.Source.FILE, scope, "group:" + group.id()),
                        key -> {
                            var item = attachments.find(scope, key);
                            if (item == null || !item.thread().equals("group:" + group.id())) notice(getString(R.string.shell_attachment_missing_file));
                            else previewAttachment(item);
                        }).wireActions(toolsForChat(), rows -> {
                            forwardSelection = List.copyOf(rows);
                            enter(Screen.FORWARD);
                        }, source -> {
                            if (attachments.find(scope, preferences.getString(attachmentDraftKey(scope, "group:" + group.id()), "")) != null) {
                                notice(getString(R.string.chat_attachment_one_at_a_time));
                                return;
                            }
                            attachments.pick(source, scope, "group:" + group.id());
                        }, PhoneClient.open(this), () -> requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, NOTE_MICROPHONE));
                bindGroupAttachment(page, group.id());
                return page;
            }
        } catch (Exception error) {
            android.util.Log.w("GroupChats", "Could not open group", error);
        }
        return groupUnavailablePage();
    }

    private View groupInfoPage() {
        try {
            var engine = groups();
            var group = engine.group(groupId);
            if (group != null) {
                var page = new GroupInfoPage(this, glass, engine, group, this::groupMemberName,
                    this::onBackPressed, () -> {
                        editingGroupId = group.id();
                        enter(Screen.GROUP_EDITOR);
                    }, () -> {
                        groupHistory = null;
                        enter(Screen.GROUP_HISTORY);
                    });
                page.avatarActions(this::pickGroupAvatar, () -> saveGroupAvatar(group.id(), ""));
                return page;
            }
        } catch (Exception error) { android.util.Log.w("GroupChats", "Could not open group info", error); }
        return groupUnavailablePage();
    }

    private View groupHistoryPage() {
        if (groupHistory != null) return groupHistory;
        try {
            var engine = groups();
            var group = engine.group(groupId);
            if (group != null) {
                groupHistory = new GroupHistoryPage(this, glass, engine, group, this::groupMemberName,
                        this::onBackPressed, id -> {
                            groupMessageTarget = id;
                            enter(Screen.GROUP_CHAT);
                        });
                return groupHistory;
            }
        } catch (Exception error) { android.util.Log.w("GroupChats", "Could not open group history", error); }
        return groupUnavailablePage();
    }

    private View groupEditorPage() {
        try {
            var group = editingGroupId.isEmpty() ? null : groups().group(editingGroupId);
            return new GroupEditorPage(this, glass, group, this::groupMemberName, this::onBackPressed, (title, members, rules, cap, schedule) -> {
                try {
                    var saved = groups().save(editingGroupId, title, members, rules, cap, schedule);
                    groupId = saved.id();
                    if (group == null) pages.resetInboxFilter();
                    onBackPressed();
                } catch (Exception error) {
                    android.util.Log.w("GroupChats", "Could not save group", error);
                    notice(getString(R.string.group_storage_error));
                }
            });
        } catch (Exception error) {
            android.util.Log.w("GroupChats", "Could not open group settings", error);
            return groupUnavailablePage();
        }
    }

    private String groupMemberName(String id) {
        for (int index = 0; index < characters.length(); index++) {
            var item = characters.optJSONObject(index);
            if (item != null && id.equals(item.optString("id"))) {
                var persona = item.optJSONObject("persona_config");
                String nickname = item.optString("nickname", persona == null ? "" : persona.optString("nickname")).strip();
                if (!nickname.isEmpty()) return nickname;
                String displayName = persona == null ? "" : persona.optString("name").strip();
                if (!displayName.isEmpty()) return displayName;
                return item.optString("name", name(id));
            }
        }
        return name(id);
    }

    private void pickGroupAvatar() {
        var pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
        try { startActivityForResult(pick, PICK_GROUP_AVATAR); }
        catch (android.content.ActivityNotFoundException error) { notice(getString(R.string.shell_attachment_picker_missing)); }
    }

    private void importGroupAvatar(Uri uri, String id) {
        var origin = WorldScope.capture(this);
        storyWorker.execute(() -> {
            try {
                String path = UserProfile.importAvatar(this, uri);
                runOnUiThread(() -> {
                    if (isDestroyed() || !origin.current(this)) UserProfile.discard(this, path);
                    else saveGroupAvatar(id, path);
                });
            } catch (IOException | RuntimeException error) {
                android.util.Log.w("GroupChats", "Could not import avatar", error);
                runOnUiThread(() -> notice(getString(R.string.group_storage_error)));
            }
        });
    }

    private void saveGroupAvatar(String id, String path) {
        var engine = groups();
        try {
            var previous = engine.group(id);
            if (previous == null) throw new IllegalStateException("Group no longer exists");
            engine.setAvatar(id, path);
            if (screen == Screen.GROUP_INFO && id.equals(groupId)) show(Screen.GROUP_INFO);
        } catch (Exception error) {
            UserProfile.discard(this, path);
            android.util.Log.w("GroupChats", "Could not save avatar", error);
            notice(getString(R.string.group_storage_error));
        }
    }

    private JSONObject branchFor(String id) {
        String fallback = id.equals(preferences.getString(scope + ":character","")) ? preferences.getString(scope + ":branch","") : "";
        if (phoneMode() && runtime.world().worldSaveId().equals(PhoneStore.legacyWorld(preferences)))
            fallback = preferences.getString("phone:room:" + id, fallback);
        String preferred = preferences.getString(roomKey(id), fallback);
        JSONObject first = null;
        for (int index = 0; index < branches.length(); index++) {
            var item = branches.optJSONObject(index);
            if (item != null && id.equals(item.optString("character_id"))) {
                if (item.optString("id").equals(preferred)) return item;
                if (first == null) first = item;
            }
        }
        return first;
    }

    private void openProfile(String id) {
        detailsPosition = null;
        profileFrom = screen;
        profileId = id;
        if (!id.equals(character) || screen != Screen.CHAT) {
            bindCharacter(id);
            loadLatest();
        }
        show(Screen.PROFILE);
    }

    private void bindCharacter(String id) {
        stopAudio();
        character = id;
        JSONObject selected = branchFor(id);
        branch = selected == null ? "" : selected.optString("id");
        latest = new JSONObject();
        statusText = "";
    }

    private void openChat(String id) {
        preferences.edit().putString(scope + ":lastChat", id).apply();
        bindCharacter(id);
        String lastIncoming = incoming.get(id);
        if (lastIncoming != null) preferences.edit().putString(scope + ":read:" + id,lastIncoming).apply();
        show(Screen.CHAT);
        loadChat();
    }

    private void loadChat() {
        if (conversation == null || branch.isEmpty()) return;
        loadLatest();
        conversation.refresh(branch,character);
    }

    private void loadLatest() {
        if (conversation == null || branch.isEmpty()) return;
        String expected = branch;
        conversation.latest(branch, result -> { if (branch.equals(expected)) latest = result; });
    }

    @Override public void onBackPressed() {
        if (runtime.cancelStageDownload()) return;
        if (content.getChildAt(0) instanceof PerformancePage performance && performance.glassChanged()) {
            prepareAppearance();
            buildShell();
            show(Screen.SETTINGS);
            return;
        }
        if (content.getChildAt(0) instanceof StoryGenerationPage story && story.cancelGeneration()) return;
        if (editingChatAppointment) {
            editingChatAppointment = false;
            show(Screen.CHAT);
            return;
        }
        if (content.getChildAt(0) instanceof WorldPage world && world.backWithinPage()) return;
        if (content.getChildAt(0) instanceof GeneratedStoryPage stories && stories.backWithinPage()) return;
        if (imagePreview != null) { closeImagePreview(); return; }
        if (feedback.hasResult() && messageActions != null) { messageActions.dismiss(); return; }
        if (chat != null && chat.backWithinPage()) return;
        if (content.getChildAt(0) instanceof GroupChatPage page && page.back()) return;
        if (characterMenu != null) { characterMenu.dismiss(); return; }
        if (content.getChildAt(0) instanceof FlowLogsPage logs && logs.backWithinPage()) return;
        if (content.getChildAt(0) instanceof MemoryTreePage tree && tree.backWithinPage()) return;
        if (content.getChildAt(0) instanceof CharacterCardFlow cards && cards.backWithinPage()) return;
        if (screen == Screen.CALL) { hangup(); return; }
        if (content.getChildAt(0) instanceof CharacterDetailsPage page && page.backWithinPage()) return;
        if (!history.isEmpty()) show(history.pop());
        else if (screen == Screen.HOME) super.onBackPressed();
        else if (screen == Screen.PROFILE) show(profileFrom);
        else show(Screen.HOME);
    }

    private void showStageDownload(int percent, boolean packaged) {
        if (percent < 0) {
            if (stageDownloadOverlay != null && stageDownloadOverlay.getParent() instanceof ViewGroup parent)
                parent.removeView(stageDownloadOverlay);
            stageDownloadOverlay = null;
            return;
        }
        if (stageDownloadOverlay == null) {
            stageDownloadOverlay = new ModelLoadingView(this, glass,
                    packaged ? R.string.stage_prepare_title : R.string.stage_download_title);
            stageDownloadOverlay.setClickable(true);
            var back = glass.navIcon(stageDownloadOverlay.scene(), "back", getString(R.string.shell_back),
                    runtime::cancelStageDownload);
            int touch = AppTheme.touchSize(this);
            var position = new FrameLayout.LayoutParams(touch, touch, Gravity.TOP | Gravity.START);
            position.setMarginStart(dp(12));
            position.topMargin = dp(8);
            stageDownloadOverlay.addView(back, position);
            overlayHost.addView(stageDownloadOverlay, new FrameLayout.LayoutParams(-1, -1));
        }
        stageDownloadOverlay.setStatus(getString(packaged ? R.string.stage_prepare_progress : R.string.stage_download_progress, percent));
        stageDownloadOverlay.setDownloadProgress(percent);
    }

    private void handleAppointment(ChatPage.AppointmentAction action, String id) {
        var contact = PhoneClient.open(this).proactive();
        String owner = character;
        if (action == ChatPage.AppointmentAction.ACCEPT) {
            if (WorldCheckpoint.automaticEnabled(preferences) && !runtime.prepareWorldSwitch()) {
                notice("正在保存当前互动，请稍后再确认。");
                return;
            }
            var scope = WorldScope.capture(this);
            storyWorker.execute(() -> {
                try {
                    contact.whenAppointmentCurrent(scope, () -> {
                        var appointment = contact.getProposal(owner, id);
                        if (appointment != null)
                            contact.confirmProposal(owner, id, appointment.title(), appointment.scene(), appointment.start(), appointment.end());
                        return true;
                    });
                    runOnUiThread(() -> { if (scope.current(this) && owner.equals(character) && chat != null) loadChat(); });
                } catch (Exception error) {
                    runOnUiThread(() -> notice(error instanceof WorldCheckpoint.AutomaticUnavailable
                            ? "自动检查点已达到预算。请在世界时间线调整预算后重试。"
                            : getString(R.string.life_appointment_conflict)));
                }
            });
            return;
        }
        try {
            var appointment = contact.getProposal(owner, id);
            if (appointment == null) { loadChat(); return; }
            switch (action) {
                case ACCEPT -> throw new IllegalStateException("appointment_accept");
                case REJECT -> contact.rejectProposal(owner, id);
                case EDIT -> {
                    editingChatAppointment = true;
                    content.removeAllViews();
                    content.addView(new LifeEventPage(this, glass, contact, owner, null,
                            this::onBackPressed, date -> { onBackPressed(); loadChat(); }, "", appointment)
                            .checkpointBoundary(runtime::prepareWorldSwitch));
                    return;
                }
            }
            loadChat();
        } catch (Exception error) {
            notice(getString(R.string.life_appointment_conflict));
        }
    }

    private void beginCall(boolean video) {
        if (video && !hasCharacterModel(character)) return;
        int requestedGeneration = callGeneration;
        String requestedCharacter = character;
        if (video && runtime.deferWhileCallCloses(() -> {
            if (screen == Screen.CHAT && requestedGeneration == callGeneration && requestedCharacter.equals(character))
                beginCall(true);
        })) return;
        stopAudio();
        videoCall = video;
        videoLaunched = false;
        muted = false;
        videoState = "connecting";
        speaker = video;
        callGeneration++;
        show(Screen.CALL);
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            connectCall(true);
        } else {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, CALL_MICROPHONE);
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == NOTE_MICROPHONE && (chat != null || screen == Screen.GROUP_CHAT)) {
            boolean allowed = results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
            notice(allowed ? getString(R.string.host_ui_mic_ready) : getString(R.string.host_ui_mic_needed));
        }
        if (request == CALL_MICROPHONE && screen == Screen.CALL)
            connectCall(results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED);
        if (request == AppointmentNotifications.PERMISSION && results.length > 0
                && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
            LifeJob.schedule(this, true);
    }

    private void connectCall(boolean permitted) {
        int generation = callGeneration;
        if (api != null && conversation != null) {
            muted = !permitted;
            callSession = new CallSession(api, character, branch, getString(R.string.host_ui_default_session),
                    videoCall, getCacheDir(), new CallSession.Listener() {
                public void status(String text) {
                    if (generation == callGeneration) updateCallStatus(text);
                }
                public void transcript(String user, String reply) {
                    if (generation != callGeneration) return;
                    if (callPage != null) callPage.transcript(user, reply);
                    if (videoLaunched) runtime.callTranscript(reply);
                }
                public void behavior(String turnId, String phase, JSONObject behavior) {
                    if (generation == callGeneration && videoLaunched)
                        runtime.presentCallBehavior(turnId, phase, behavior, false);
                }
                public void textBehavior(String turnId, JSONObject behavior) {
                    if (generation == callGeneration && videoLaunched)
                        runtime.presentCallBehavior(turnId, VideoCallPerformance.START, behavior, true);
                }
                public void clearBehavior() {
                    if (generation == callGeneration && videoLaunched) runtime.clearCallBehavior();
                }
                public void finishBehavior(String turnId) {
                    if (generation == callGeneration && videoLaunched) runtime.finishCallBehavior(turnId);
                }
                public void inputWaiting(boolean waiting) {
                    if (generation == callGeneration && videoLaunched) runtime.callInputWaiting(waiting && !callDictating);
                }
                public void branch(String roomId) {
                    if (generation != callGeneration) return;
                    branch = roomId;
                    preferences.edit().putString(roomKey(character),roomId).apply();
                }
                public void play(File wav, Runnable started) {
                    if (generation != callGeneration || callAudio == null) return;
                    callAudio.play(wav, () -> {
                        if (generation != callGeneration) return;
                        updateVideoState("speaking");
                        started.run();
                    });
                }
                public void stopAudio() {
                    if (generation != callGeneration || callAudio == null) return;
                    callAudio.stopPlayback();
                    updateVideoState(muted ? "muted" : "listening");
                }
            });
            callSession.setWorldBook(new WorldBooks(this, scope).activeBook());
            callAudio = new CallAudio(this, new CallAudio.Listener() {
                public void heard(String text) {
                    if (generation != callGeneration) return;
                    if (callDictating) finishCallDictation(text);
                    else if (!muted) callSession.utterance(text);
                }
                public void interruption() {
                    if (generation == callGeneration) callSession.interrupt();
                }
                public void level(float value) { if (videoCall && generation == callGeneration) runtime.callLevel(value); }
                public void progress(int positionMs, int durationMs) {
                    if (videoCall && generation == callGeneration) callSession.playbackProgress(positionMs, durationMs);
                }
                public void played() {
                    if (generation != callGeneration) return;
                    callSession.playbackDone();
                }
                public void status(String text) { if (generation == callGeneration) updateCallStatus(text); }
                public void asrUnavailable(String text) {
                    if (generation != callGeneration || callAudio == null) return;
                    muted = true;
                    finishCallDictation("");
                    callAudio.mute(true);
                    refreshCallControls();
                    updateCallStatus(text);
                }
                public void ended(String reason) {
                    if (generation == callGeneration) {
                        hangup();
                        notice("phone_call".equals(reason) ? getString(R.string.host_ui_incoming_call) : getString(R.string.host_ui_audio_focus));
                    }
                }
            }, asrVocabulary());
            if (muted) callAudio.mute(true);
            callAudio.start();
            if (generation != callGeneration) return;
            callAudio.speaker(speaker);
        } else {
            updateCallStatus(permitted ? getString(R.string.host_ui_connect_chat) : getString(R.string.host_ui_mic_disabled));
        }
        if (videoCall) openVideoPresentation();
        refreshCallControls();
    }

    private void upgradeVideoCall() {
        if (screen != Screen.CALL || videoCall || callSession == null) return;
        videoCall = true;
        if (openVideoPresentation()) callSession.upgradeToVideo();
        else videoCall = false;
        refreshCallControls();
    }

    private boolean openVideoPresentation() {
        String room = branch.isEmpty() ? "model:" + character : branch;
        String snapshot = getSharedPreferences("presentation", MODE_PRIVATE).getString(scope + ":" + room, "");
        String outfit = "";
        if (!snapshot.isEmpty()) {
            try { outfit = new JSONObject(snapshot).optString("outfitId", ""); }
            catch (org.json.JSONException ignored) { }
        }
        videoLaunched = runtime.openCall(scope, room, character, modelId(character), name(character), outfit);
        if (videoLaunched) {
            runtime.callState(videoState);
            refreshCallInputWaiting();
        }
        return videoLaunched;
    }

    private void toggleCallDictation() {
        if (callDictating) { finishCallDictation(""); return; }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            runtime.callState(getString(R.string.host_ui_mic_needed));
            return;
        }
        callDictating = true;
        refreshCallInputWaiting();
        runtime.callDictation(true, "");
        callAudio.mute(false);
        getWindow().getDecorView().postDelayed(callDictationTimeout, 15000);
    }

    private void finishCallDictation(String text) {
        if (!callDictating) return;
        callDictating = false;
        refreshCallInputWaiting();
        getWindow().getDecorView().removeCallbacks(callDictationTimeout);
        if (callAudio != null) callAudio.mute(muted);
        runtime.callDictation(false, text);
    }

    private void refreshCallInputWaiting() {
        if (videoLaunched)
            runtime.callInputWaiting(!callDictating && callSession != null && callSession.isWaitingForInput());
    }

    private void sendCallFile(Uri uri) {
        int generation = callGeneration;
        attachments.importDocument(uri, scope, character, item -> {
            if (generation != callGeneration || callSession == null || !videoLaunched) {
                attachments.discard(item);
                return;
            }
            String path = attachments.localPath(item);
            if (path == null) {
                runtime.callState(getString(R.string.host_ui_attachment_missing));
                return;
            }
            boolean image = item.mime().startsWith("image/");
            var face = media(image ? "image" : "file", item.name(), "", 0, item.name());
            try { face.put("localKey", item.id()).put("mime", item.mime()); }
            catch (org.json.JSONException error) { throw new IllegalStateException(error); }
            conversation.rememberAttachment(item.id(), path);
            callSession.utterance(image ? "用户发送了一张图片。" : "用户发送了一个文件。", face, path);
        }, message -> {
            if (generation == callGeneration && videoLaunched) runtime.callState(message);
        });
    }

    private void updateVideoState(String state) {
        videoState = state;
        if (videoLaunched) runtime.callState(state);
    }

    private void updateCallStatus(String message) {
        if (callPage != null) callPage.status(message);
        if (callDictating && ("正在倾听".equals(message) || "正在聆听".equals(message))) {
            updateVideoState("dictation");
            return;
        }
        switch (message) {
            case "正在倾听", "正在聆听" -> updateVideoState(muted ? "muted" : "listening");
            case "正在回复…" -> updateVideoState("thinking");
            case "正在播放" -> { }
            default -> updateVideoState(message);
        }
    }

    private void muteCall() {
        if (callAudio == null) return;
        if (muted && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            updateCallStatus(getString(R.string.host_ui_mic_needed));
            return;
        }
        finishCallDictation("");
        muted = !muted;
        callAudio.mute(muted);
        refreshCallControls();
        updateVideoState(muted ? "muted" : "listening");
    }

    private void routeCall() {
        if (callAudio == null) return;
        speaker = !speaker;
        callAudio.speaker(speaker);
        refreshCallControls();
    }

    private void refreshCallControls() {
        if (callPage != null) callPage.controls(callAudio != null, muted, speaker);
        if (videoLaunched) runtime.callControls(callAudio != null, muted, speaker);
    }

    private void releaseCall() {
        callGeneration++;
        finishCallDictation("");
        if (callAudio != null) { callAudio.close(); callAudio = null; }
        if (callSession != null) { callSession.close(); callSession = null; }
        if (videoLaunched) runtime.closeCall();
        videoLaunched = false;
        videoCall = false;
        callPage = null;
    }

    private void hangup() {
        if (screen != Screen.CALL) return;
        releaseCall();
        show(Screen.CHAT);
        if (conversation != null) { loadChat(); refreshLists(); }
    }

    private void enter(Screen next) {
        history.push(screen);
        show(next);
    }

    private void pickWallpaper() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
        try { startActivityForResult(picker, PICK_WALLPAPER); }
        catch (android.content.ActivityNotFoundException error) { notice(getString(R.string.host_ui_picker_unavailable)); }
    }

    private void importWallpaper() {
        if (pendingWallpaper == null || themePage == null || importingWallpaper) return;
        android.net.Uri source = pendingWallpaper;
        ThemePage target = themePage;
        importingWallpaper = true;
        new Thread(() -> {
            String path = null;
            try { path = AppTheme.importWallpaper(getApplicationContext(), source); }
            catch (java.io.IOException | RuntimeException error) { }
            String imported = path;
            runOnUiThread(() -> {
                importingWallpaper = false;
                if (target != themePage || isDestroyed() || !source.equals(pendingWallpaper)) {
                    if (imported != null) AppTheme.discard(this, imported);
                    if (!isDestroyed()) importWallpaper();
                    return;
                }
                pendingWallpaper = null;
                if (imported == null) { notice(getString(R.string.host_ui_wallpaper_error)); return; }
                AppTheme.discard(this, temporaryWallpaper);
                temporaryWallpaper = imported;
                themePage.wallpaperSelected(imported);
            });
        }, "chat-wallpaper-import").start();
    }

    private void saveTheme(AppTheme selected) {
        if (pendingWallpaper != null) { notice(getString(R.string.host_ui_wallpaper_loading)); return; }
        selected.save(this);
        if (selected.uiScale != appearance.uiScale) {
            screen = Screen.SETTINGS;
            recreate();
            return;
        }
        prepareAppearance();
        buildShell();
        show(Screen.SETTINGS);
    }

    private void notice(String message) {
        if (feedback != null && !isFinishing() && !isDestroyed()) feedback.notice(message);
    }

    private View characterDetails(String id) {
        var model = person(id);
        int portrait = model == null ? R.drawable.campus_chat_logo : model.portrait;
        boolean added = isChatContact(id);
        var page = new CharacterDetailsPage(this, glass, id, name(id), portrait,
                ModelContacts.cover(model), added, model != null && model.hasModel(), new CharacterDetailsPage.Actions() {
            public void back() { onBackPressed(); }
            public void more(View anchor) { chatOptions(anchor, id); }
            public void message() {
                if (added) openChat(id);
                else { addFriend(id); show(Screen.PROFILE); }
            }
            public void memoryTree() {
                memoryCharacter = id;
                enter(Screen.MEMORY_TREE);
            }
            public void call(boolean video) { beginCall(video); }
        }, new CharacterStatePanel.Actions() {
            public void dimension(CharacterState.Dimension dimension, int value, JSONObject change) {
                stateDimension = dimension;
                stateValue = value;
                stateChange = change;
                enter(Screen.CHARACTER_STATE_DETAIL);
            }
            public void history() {
                stateCharacter = id;
                stateBranch = stateBranchFor(id);
                enter(Screen.CHARACTER_STATE_HISTORY);
            }
        });
        page.bindBiography(characterBiography(id));
        if (api instanceof PhoneClient) {
            var world = runtime.world();
            var current = world.character(id);
            int activity = current == null ? 0 : WorldLifeText.visibleActivityFor(
                    world.activeSimulationActivities(current.sceneId()), id);
            String relationships = String.join("\n", CanonKnowledgeRetriever.forApp(this)
                    .visibleRelationshipSummaries(id, StoryProgressProvider.canonChapter(world.worldSaveId(), id)));
            var places = world.appointmentScenes().stream().filter(scene -> world.permitsEncounter(id,scene.sceneId(),false))
                    .map(LivingWorld.SceneCapability::displayName).collect(Collectors.toList());
            page.addLifeSection(activity == 0 ? "" : getString(activity), relationships, String.join(" · ", places));
        }
        refreshCharacterState(page, id);
        page.restorePosition(detailsPosition);
        detailsPosition = null;
        return page;
    }

    private Map<String, String> discoverySummaries() {
        if (!(api instanceof PhoneClient phone)) return Map.of();
        var world = runtime.world();
        var population = world.refreshWorldState();
        var activities = new LinkedHashMap<String, JSONArray>();
        var summaries = new LinkedHashMap<String, String>();
        boolean speechReady = phone.hasStorySpeech();
        for (var person : discoverableContacts()) {
            var labels = new ArrayList<String>();
            var current = population.get(person.id);
            if (current != null) {
                var rows = activities.computeIfAbsent(current.sceneId(), world::activeSimulationActivities);
                int activity = WorldLifeText.visibleActivityFor(rows, person.id);
                if (activity != 0) labels.add(getString(activity));
            }
            if (ModelContacts.find(person.id) == null || world.supportsCharacter(person.id, "phoneChat"))
                labels.add(getString(R.string.profile_chat_available));
            if (speechReady && world.supportsCharacter(person.id, "voiceCall"))
                labels.add(getString(R.string.profile_voice_available));
            if (world.supportsCharacter(person.id, "singleEncounter"))
                labels.add(getString(R.string.profile_encounter_available));
            summaries.put(person.id, String.join(" · ", labels));
        }
        return summaries;
    }

    private String characterBiography(String id) {
        if (ModelContacts.ROBIN.id.equals(id)) return "";
        for (int i = 0; i < characters.length(); i++) {
            JSONObject entry = characters.optJSONObject(i);
            if (entry != null && id.equals(entry.optString("id"))) {
                JSONObject persona = entry.optJSONObject("persona_config");
                return persona == null ? "" : persona.optString("description");
            }
        }
        return "";
    }

    private String stateBranchFor(String id) {
        if (id.equals(character) && !branch.isEmpty()) return branch;
        JSONObject room = branchFor(id);
        return room == null ? "" : room.optString("id");
    }

    private void refreshCharacterState(CharacterDetailsPage page, String id) {
        if (conversation == null) {
            page.bindState(null);
            return;
        }
        String room = stateBranchFor(id);
        conversation.characterState(id, room, "", 0, result -> {
            if (content.getChildAt(0) == page && room.equals(stateBranchFor(id))) page.bindState(result);
        });
    }

    private View stateDetailPage() {
        var page = new SecondaryPage(this, glass, CharacterStateText.name(this, stateDimension), this::onBackPressed);
        var surface = glass.panel(22, 0xadf9fffc);
        var column = new android.widget.LinearLayout(this);
        column.setOrientation(android.widget.LinearLayout.VERTICAL);
        float density = getResources().getDisplayMetrics().density;
        int horizontal = Math.round(16 * density), vertical = Math.round(12 * density);
        column.setPadding(horizontal, vertical, horizontal, vertical);
        String[] lines = {stateValue + " / 100   " + CharacterStateText.level(this, stateDimension, stateValue),
                CharacterStateText.description(this, stateDimension, stateValue),
                stateChange == null ? getString(R.string.host_ui_state_empty)
                        : getString(R.string.host_ui_state_latest, CharacterStateHistoryPage.changeText(stateChange))
                                + "\n" + stateChange.optString("reason")};
        for (int i = 0; i < lines.length; i++) {
            var text = new android.widget.TextView(this);
            glass.text(text, i == 0 ? 18 : 15, 0xff163b35);
            text.setPadding(0, vertical / 2, 0, vertical / 2);
            text.setText(lines[i]);
            column.addView(text);
        }
        surface.addView(column);
        page.body.addView(surface);
        return page;
    }

    private void addFriend(String id) {
        Set<String> added = new HashSet<>(preferences.getStringSet(scope + ":friends", Collections.emptySet()));
        added.add(id);
        preferences.edit().putStringSet(scope + ":friends", added).apply();
    }

    private boolean isChatContact(String id) {
        return screen == Screen.DETAILS || profileFrom == Screen.CHAT
                || contacts().stream().anyMatch(person -> person.id.equals(id));
    }

    private void chatOptions(View anchor, String id) {
        if (characterMenu != null) return;
        var options = new CharacterOptionsMenu(anchor, content, glass, glassScene, this::removeCharacterMenu);
        characterMenu = options;
        boolean added = isChatContact(id);
        if (added) {
            options.action("document", getString(R.string.host_ui_attention), true, () -> withRoom(id, room -> {
                attentionRoom = room;
                attentionCharacter = id;
                enter(Screen.DIALOGUE_ATTENTION);
            }));
        } else {
            options.action("addFriend", getString(R.string.host_ui_add_friend), false, () -> { addFriend(id); show(Screen.PROFILE); });
            options.divider();
        }
        options.action("folder", getString(R.string.host_ui_tasks), true, () -> {
            agentOwner = id;
            enter(Screen.AGENT_TASKS);
        });
        if (api instanceof PhoneClient && runtime.world().supportsCharacter(id, "proactiveContact")) {
            options.action("rewind", getString(R.string.life_calendar_shortcut), true, () -> {
                lifeCharacter = id;
                lifeDate = null;
                enter(Screen.LIFE_ROLE);
            });
        }
        options.action("replayVoice", getString(R.string.host_ui_voice_settings), true, () -> {
            voiceCharacter = id;
            enter(Screen.CHARACTER_VOICE);
        });
        options.action("translate", getString(R.string.reply_lang_title), true, () -> {
            languageCharacter = id;
            enter(Screen.REPLY_LANGUAGES);
        });
        String streamKey = PhoneClient.streamingReplyKey(id);
        options.toggle("chat", getString(R.string.chat_ui_stream_reply), PhoneClient.streamingReplies(this, id),
                (button, checked) -> preferences.edit().putBoolean(streamKey, checked).apply());
        String speechKey = dialogueSpeechKey(id);
        options.toggle("replayVoice", getString(R.string.host_ui_dialogue_tts), dialogueSpeechEnabled(id),
                (button, checked) -> preferences.edit().putBoolean(speechKey, checked).apply());
        String narrationKey = narrationKey(id);
        options.toggle("document", getString(R.string.host_ui_show_narration),
                preferences.getBoolean(narrationKey, false), (button, checked) -> {
                    preferences.edit().putBoolean(narrationKey, checked).apply();
                    if (chat != null && id.equals(character)) chat.setShowNarration(checked);
                });
        overlayHost.addView(options, new FrameLayout.LayoutParams(-1, -1));
    }

    private String narrationKey(String id) {
        return scope + ":narration:" + id;
    }

    private String dialogueSpeechKey(String id) {
        return scope + ":speech:" + id;
    }

    private boolean dialogueSpeechEnabled(String id) {
        return preferences.getBoolean(dialogueSpeechKey(id), preferences.getBoolean("speech", true));
    }

    private void removeCharacterMenu() {
        if (characterMenu == null) return;
        overlayHost.removeView(characterMenu);
        characterMenu = null;
    }

    private void connect() {
        if (conversation != null) conversation.close();
        queueingChat = null;
        creating = false;
        recalling = false;
        conversation = null;
        api = null;
        scope = phoneMode() ? WorldScope.presentationScope(WorldScope.capture(this).worldId()) : preferences.getString("scope", "");
        if (scope.isEmpty()) return;
        try {
            var connectedWorld = WorldScope.capture(this);
            api = phoneMode() ? PhoneClient.open(this)
                    : new B6Client(preferences.getString("address", ""), CampusChatSecrets.read(this, scope), BuildConfig.DEBUG);
            conversation = new Conversation(this, scope, api, new Conversation.Listener() {
                public void accepted(String room, String turn, String request) {
                    if (!connectedWorld.current(MainActivity.this)) return;
                    if (chat != null && room.equals(branch)) chat.messages.accepted(turn, request);
                }
                public void changed(String room, String owner) {
                    if (!connectedWorld.current(MainActivity.this)) return;
                    if (room.equals(branch)) render();
                    if (!owner.isEmpty()) readPreview(room,owner);
                    else if (room.equals(branch)) readPreview(room,character);
                }
                public void status(String text) { if (connectedWorld.current(MainActivity.this)) showStatus(text); }
                public void stateChanged(String room, JSONArray changes) {
                    if (!connectedWorld.current(MainActivity.this)) return;
                    if (!room.equals(branch)) return;
                    if (chat != null) chat.showStateChanges(changes);
                    if (content.getChildAt(0) instanceof CharacterDetailsPage page)
                        refreshCharacterState(page, character);
                }
                public void presentation(String forBranch, JSONObject result) {
                    if (!connectedWorld.current(MainActivity.this)) return;
                    if (!branch.equals(forBranch)) return;
                    latest = result;
                    runtime.behavior(result);
                    if (chat != null && result.optBoolean("speechRequested") && dialogueSpeechEnabled(character))
                        autoPlayReply(result);
                }
            });
            refreshLists();
        } catch (Exception error) { showStatus(getString(R.string.host_ui_reconnect)); }
    }

    private void refreshLists() { conversation.lists(items -> {
        JSONArray available = items.optJSONArray("branches");
        if (available == null) return;
        branches = available;
        JSONArray people = items.optJSONArray("characters");
        if (people != null) characters = people;
        if (friendSearch != null) pages.refreshDiscovery(discoverableContacts(), discoverySummaries());
        if ((screen == Screen.SESSIONS || screen == Screen.NEW_SESSION)
                && content.getChildAt(0) instanceof SecondaryPage page)
            updateSessionRows(page, screen == Screen.NEW_SESSION);
        updateInbox();
        for (var person : contacts()) {
            JSONObject room = branchFor(person.id);
            if (room != null) {
                String id = room.optString("id");
                conversation.preview(id, room.optLong("revision",-1), items.optBoolean("fresh"),
                        cachedReplyLanguages(person.id), value -> {
                    JSONObject active = branchFor(person.id);
                    if (active != null && id.equals(active.optString("id"))) setPreview(person.id,value);
                });
            }
        }
        if ((screen == Screen.CHAT || screen == Screen.PROFILE || screen == Screen.DETAILS) && branch.isEmpty()) {
            JSONObject room = branchFor(character);
            if (room != null) {
                branch = room.optString("id");
                if (screen == Screen.CHAT) { render(); loadChat(); }
                else loadLatest();
            }
        }
        if (content.getChildAt(0) instanceof CharacterDetailsPage page) {
            String owner = screen == Screen.PROFILE ? profileId : character;
            page.bindBiography(characterBiography(owner));
            refreshCharacterState(page, owner);
        }
        refreshControls();
    }); }

    private void setPreview(String id, Conversation.Preview preview) {
        boolean change = !preview.incomingId.equals(incoming.getOrDefault(id,""))
                || !preview.text.equals(previews.getOrDefault(id,""))
                || preview.incomingAt != incomingTimes.getOrDefault(id, 0L);
        previews.put(id,preview.text);
        incoming.put(id,preview.incomingId);
        incomingTimes.put(id, preview.incomingAt);
        if (chat != null && id.equals(character) && !preview.incomingId.isEmpty())
            preferences.edit().putString(scope + ":read:" + id,preview.incomingId).apply();
        if (!change) return;
        updateInbox();
    }

    private void readPreview(String room, String id) {
        conversation.preview(room, -1, false, cachedReplyLanguages(id), value -> {
            JSONObject current = branchFor(id);
            if (current != null && room.equals(current.optString("id"))) setPreview(id,value);
        });
    }

    private void select(JSONObject selected) {
        if (selected == null) return;
        String id = selected.optString("character_id");
        String room = selected.optString("id");
        preferences.edit().putString(roomKey(id),room).putString(scope + ":branch",room)
                .putString(scope + ":character",id).apply();
        if (branchFor(id) == null || !room.equals(branchFor(id).optString("id"))) branches.put(selected);
        openChat(id);
        refreshLists();
    }

    private ModelContacts.Person person(String instanceId) {
        ModelContacts.Person builtIn = ModelContacts.find(instanceId);
        if (builtIn != null) return builtIn;
        for (int index = 0; index < characters.length(); index++) {
            JSONObject item = characters.optJSONObject(index);
            if (item == null || !instanceId.equals(item.optString("id"))) continue;
            String model = item.optString("model_id", "");
            if (model.isEmpty()) model = ModelContacts.modelIdFor(item.optJSONObject("persona_config"));
            return ModelContacts.instance(instanceId, item.optString("name", instanceId), model);
        }
        return null;
    }

    private String modelId(String instanceId) {
        ModelContacts.Person value = person(instanceId);
        return value == null || value.modelId.isEmpty() ? instanceId : value.modelId;
    }

    private boolean hasCharacterModel(String instanceId) {
        var value = person(instanceId);
        return value != null && value.hasModel();
    }

    private String name(String id) {
        var model = person(id);
        if (model != null) return model.name;
        for (int index = 0; index < characters.length(); index++) {
            var item = characters.optJSONObject(index);
            if (item.optString("id").equals(id)) return item.optString("name", id);
        }
        return id;
    }

    private String branchLabel(String id) {
        for (int i = 0; i < branches.length(); i++) {
            JSONObject item = branches.optJSONObject(i);
            if (item != null && id.equals(item.optString("id"))) return item.optString("label", getString(R.string.host_ui_default_session));
        }
        return getString(R.string.host_ui_default_session);
    }

    private View sessionPage(boolean creatingRoom) {
        var page = new SettingsSubpage(this, glass,
                getString(creatingRoom ? R.string.host_ui_select_character : R.string.host_ui_manage_sessions),
                this::onBackPressed);
        if (conversation == null) {
            page.action(getString(R.string.host_ui_setup_connection), this::settings);
            return page;
        }
        updateSessionRows(page, creatingRoom);
        return page;
    }

    private record SessionRow(String key, String title) {}

    private void updateSessionRows(SecondaryPage page, boolean creatingRoom) {
        var previous = new LinkedHashMap<SessionRow, View>();
        for (int i = 0; i < page.body.getChildCount(); i++) {
            View row = page.body.getChildAt(i);
            previous.put((SessionRow) row.getTag(), row);
        }
        int index = 0;
        if (creatingRoom) {
            for (; index < characters.length(); index++) {
                JSONObject item = characters.optJSONObject(index);
                String id = item.optString("id");
                sessionRow(page, previous, index, new SessionRow(id, name(id)), () -> conversation.createBranch(id,this::select));
            }
            if (index == 0) sessionRow(page, previous, index, new SessionRow("refresh", getString(R.string.host_ui_refresh_characters)), this::refreshLists);
        } else {
            sessionRow(page, previous, index++, new SessionRow("new", getString(R.string.host_ui_new_chat)), () -> enter(Screen.NEW_SESSION));
            for (int i = 0; i < branches.length(); i++) {
                JSONObject item = branches.optJSONObject(i);
                String title = name(item.optString("character_id")) + " · " + item.optString("label");
                sessionRow(page, previous, index++, new SessionRow(item.optString("id"), title), () -> select(item));
            }
            sessionRow(page, previous, index, new SessionRow("refresh", getString(R.string.host_ui_refresh_chats)), this::refreshLists);
        }
        for (View removed : previous.values()) page.body.removeView(removed);
    }

    private void sessionRow(SecondaryPage page, Map<SessionRow, View> previous, int index, SessionRow item, Runnable action) {
        View row = previous.remove(item);
        boolean added = row == null;
        if (row == null) {
            row = page.action(item.title(), action);
            row.setTag(item);
        }
        if (page.body.getChildAt(index) != row) {
            page.body.removeView(row);
            page.body.addView(row, index);
        }
        if (added && page.isLaidOut()) HostMotion.content(row);
    }

    private void settings() { enter(Screen.CONNECTION); }

    private boolean phoneMode() {
        return preferences.getBoolean("phone_mode", preferences.getString("scope", "").isEmpty());
    }

    private void switchMode(boolean phone) {
        preferences.edit().putBoolean("phone_mode", phone).apply();
        LifeJob.schedule(this, true);
        resetConnection();
        enter(Screen.SETTINGS);
        settings();
    }

    private void resetConnection() {
        stopAudio();
        latest = new JSONObject();
        branches = new JSONArray();
        characters = new JSONArray();
        branch = "";
        character = "";
        creating = false;
        previews.clear();
        incoming.clear();
        incomingTimes.clear();
        connect();
        show(Screen.HOME);
    }

    private View connectionPage() {
        var page = new SettingsSubpage(this, glass, getString(R.string.host_ui_service_page), this::onBackPressed);
        var body = page.body;
        boolean local = phoneMode();
        var mode = label(local ? getString(R.string.host_ui_phone_mode) : getString(R.string.host_ui_server_mode), 13, MUTED);
        mode.setPadding(dp(14), dp(4), dp(14), dp(10));
        body.addView(mode);
        page.action(local ? getString(R.string.host_ui_switch_server) : getString(R.string.host_ui_switch_phone), () -> switchMode(!local));
        if (local) {
            var providers = new PhoneProviders(this);
            String help = providers.hasChat() ? "聊天模型已配置。" : "选择聊天模型后，即可和角色聊天、生成剧情。";
            help += providers.hasSpeech() ? "语音服务已配置。" : "如需朗读台词或语音通话，可再配置语音服务。";
            var serviceState = label(help, 13, MUTED);
            serviceState.setPadding(dp(14), dp(4), dp(14), dp(12));
            body.addView(serviceState);
            page.action(getString(R.string.host_ui_llm), () -> enter(Screen.LLM_SERVICE));
            page.action(getString(R.string.host_ui_tts), () -> enter(Screen.TTS_SERVICE));
            page.action(getString(R.string.chat_selfie_service), () -> enter(Screen.SELFIE_SERVICE));
            var showcase = check(getString(R.string.host_ui_showcase), preferences.getBoolean("enableUnity", true));
            page.styleSettingToggle(showcase);
            showcase.setOnCheckedChangeListener((button, checked) ->
                    preferences.edit().putBoolean("enableUnity", checked).apply());
            page.addSettingCard(body, showcase);
            return page;
        }
        EditText address = connectionField(getString(R.string.host_ui_address), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setText(preferences.getString("address", ""));
        var token = connectionField(getString(R.string.host_ui_token), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        address.setId(android.R.id.text1);
        token.setId(android.R.id.text2);
        address.setSingleLine();
        token.setSingleLine();
        var enabled = check(getString(R.string.host_ui_showcase), preferences.getBoolean("enableUnity", true));
        page.styleSettingToggle(enabled);
        enabled.setId(android.R.id.checkbox);
        body.addView(address);
        body.addView(token);
        page.addSettingCard(body, enabled);
        page.action(getString(R.string.host_ui_save), () -> {
            try {
                String newAddress = address.getText().toString().trim(), newToken = token.getText().toString().trim();
                String old = preferences.getString("address", "");
                if (newToken.isEmpty() && !newAddress.equals(old)) { token.setError(getString(R.string.host_ui_needs_token)); return; }
                if (!newToken.isEmpty()) {
                    new B6Client(newAddress, newToken, BuildConfig.DEBUG);
                    String newScope = scope;
                    if (scope.isEmpty() || !newAddress.equals(old) || !newToken.equals(CampusChatSecrets.read(this, scope))) {
                        newScope = UUID.randomUUID().toString();
                        CampusChatSecrets.write(this, newScope, newToken);
                    }
                    var connection = preferences.edit().putString("scope", newScope).putString("address", newAddress);
                    if (scope.isEmpty()) connection.putStringSet(newScope + ":friends",
                            new HashSet<>(preferences.getStringSet(":friends", Collections.emptySet())));
                    connection.apply();
                }
                preferences.edit().putBoolean("enableUnity", enabled.isChecked()).apply();
                if (!scope.equals(preferences.getString("scope", ""))) {
                    resetConnection();
                } else if (conversation != null) refreshLists();
                refreshControls();
                if (screen == Screen.CONNECTION) onBackPressed();
            } catch (Exception error) { address.setError(getString(R.string.host_ui_connection_error)); }
        });
        var heading = label(getString(R.string.host_ui_model_services), 14, MUTED);
        heading.setPadding(dp(14), dp(16), dp(14), dp(8));
        body.addView(heading);
        page.action(getString(R.string.host_ui_llm), () -> enter(Screen.LLM_SERVICE));
        page.action(getString(R.string.host_ui_tts), () -> enter(Screen.TTS_SERVICE));
        return page;
    }

    private View selfieServicePage() {
        var page = new SettingsSubpage(this, glass, getString(R.string.chat_selfie_service), this::onBackPressed);
        var images = new SelfieImageApi(this);
        var active = images.current();
        var providers = SelfieImageApi.Provider.values();
        var selected = new SelfieImageApi.Provider[]{active == null ? providers[0] : active.provider()};
        var state = label(active == null ? getString(R.string.chat_selfie_service_disabled)
                : getString(R.string.chat_selfie_service_active, active.provider().label), 14, MUTED);
        state.setPadding(dp(14), dp(6), dp(14), dp(10));
        page.body.addView(state);
        var address = connectionField("Base URL", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        var model = connectionField(getString(R.string.chat_selfie_model), InputType.TYPE_CLASS_TEXT);
        var key = connectionField("API Key", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        address.setContentDescription("Base URL");
        model.setContentDescription(getString(R.string.chat_selfie_model));
        key.setContentDescription("API Key");
        for (EditText field : List.of(address, model, key)) field.setSingleLine();
        key.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
        android.view.View selector = page.action(selected[0].label, () -> {});
        var selectorLabel = (TextView) ((ViewGroup) selector).getChildAt(0);
        Runnable load = () -> {
            var config = images.read(selected[0]);
            selectorLabel.setText(config.provider().label);
            address.setText(config.address());
            model.setText(config.model());
            key.setText("");
            key.setHint(config.key().isEmpty() ? "API Key" : getString(R.string.chat_selfie_key_saved));
        };
        selector.setOnClickListener(view -> {
            var options = new android.widget.PopupMenu(this, selector);
            for (var provider : providers) options.getMenu().add(provider.label).setOnMenuItemClickListener(item -> {
                selected[0] = provider;
                load.run();
                return true;
            });
            options.show();
        });
        page.addSettingCard(page.body, address);
        page.addSettingCard(page.body, model);
        page.addSettingCard(page.body, key);
        page.action(getString(R.string.chat_selfie_save), () -> {
            try {
                images.save(selected[0], address.getText().toString(), model.getText().toString(), key.getText().toString());
                load.run();
                settingsKeyboard();
                state.setText(getString(R.string.chat_selfie_service_active, selected[0].label));
            } catch (Exception error) { state.setText(error.getMessage()); }
        });
        page.action(getString(R.string.chat_selfie_disable), () -> {
            images.disable();
            state.setText(R.string.chat_selfie_service_disabled);
        });
        load.run();
        return page;
    }

    private EditText connectionField(String hint, int type) {
        EditText input = field(hint, type);
        if (glass.experimentalGlass() && !glass.fullGlass()) GlassInput.style(input, glass);
        glass.text(input, 15, 0xff163b35);
        input.setHintTextColor(glass.ink(MUTED));
        input.setPadding(dp(14), dp(8), dp(14), dp(8));
        input.setMinHeight(AppTheme.touchSize(this));
        var slot = new LinearLayout.LayoutParams(-1, -2);
        slot.bottomMargin = dp(8);
        input.setLayoutParams(slot);
        return input;
    }

    private ChatMessageActions toolsForChat() {
        if (messageActions != null) messageActions.dismiss();
        messageActions = new ChatMessageActions(this, glass, scope, conversation == null ? null : api, feedback);
        return messageActions;
    }

    private JSONObject media(String kind, String label, String path, long duration, String name) {
        try {
            JSONObject value = new JSONObject().put("kind", kind).put("displayText", label);
            if (!path.isEmpty()) value.put("localPath", path);
            if (duration > 0) value.put("durationMs", duration);
            if (!name.isEmpty()) value.put("name", name);
            return value;
        } catch (org.json.JSONException invalid) { throw new IllegalArgumentException(invalid); }
    }

    private boolean startNote() {
        if (chat == null || creating || voiceTarget != null) return false;
        if (conversation == null) { settings(); return false; }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, NOTE_MICROPHONE);
            return false;
        }
        stopAudio();
        settingsKeyboard();
        voiceTarget = chat;
        reviewVoice = false;
        if (voiceNotes.start(asrVocabulary())) return true;
        voiceTarget = null;
        return false;
    }

    private AsrTextNormalizer asrVocabulary() {
        JSONObject room = branchFor(character);
        return AsrVocabularyProvider.from(this, character, name(character),
                room == null ? "" : room.optString("label"));
    }

    private boolean submitVoiceReview(boolean original, String edited) {
        if (voiceTarget == null || voiceTarget != chat || (original && voicePath == null)) return false;
        String words = original && !voiceTranscript.isEmpty() ? voiceTranscript : edited.trim();
        if (words.isEmpty()) { notice(getString(R.string.host_ui_empty_message)); return false; }
        if (conversation == null || creating) { notice(getString(R.string.host_ui_send_unavailable)); return false; }
        ChatPage target = voiceTarget;
        JSONObject face = original ? media("voice", getString(R.string.chat_ui_voice_message), voicePath, voiceDuration, "") : null;
        if (!original && voicePath != null) new File(voicePath).delete();
        voicePath = null;
        voiceTranscript = null;
        voiceTarget = null;
        reviewVoice = false;
        voiceTranslationRequest++;
        sendChat(words, face, null);
        target.voiceFailed();
        return true;
    }

    private void translateReview(String original) {
        ChatPage target = voiceTarget;
        if (target == null || target != chat || original.trim().isEmpty()) return;
        B6Client client = api;
        int request = ++voiceTranslationRequest;
        new Thread(() -> {
            String translated = null, problem = null;
            try {
                JSONObject body = new JSONObject().put("action", "translate").put("text", original);
                translated = client.json("/v1/message-assist", body, 130000).getString("text");
            } catch (Exception e) {
                problem = e instanceof B6Client.Failure failure && "real_model_required".equals(failure.code)
                        ? getString(R.string.host_ui_translate_config) : getString(R.string.host_ui_translate_error);
            }
            String result = translated, error = problem;
            runOnUiThread(() -> {
                if (request != voiceTranslationRequest || voiceTarget != target || chat != target || isDestroyed()) return;
                target.voiceTranslation(original, result);
                if (error != null) notice(error);
            });
        }, "voice-review-translation").start();
    }

    private void cancelNote() {
        ChatPage target = voiceTarget;
        voiceTarget = null;
        voiceTranslationRequest++;
        if (voiceNotes != null) voiceNotes.onStop();
        if (voicePath != null) new File(voicePath).delete();
        voicePath = null;
        voiceTranscript = null;
        reviewVoice = false;
        if (target != null) target.voiceFailed();
    }

    private void composerAction(ChatPage.PlusAction op) {
        if (chat == null) return;
        switch (op) {
            case CAMERA, IMAGE, FILE -> {
                if (conversation == null) { settings(); return; }
                if (pendingAttachment() != null) { notice(getString(R.string.chat_attachment_one_at_a_time)); return; }
                attachments.pick(ChatAttachments.Source.valueOf(op.name()), scope, character);
            }
            case SELFIE -> {
                if (!(api instanceof PhoneClient) || new SelfieImageApi(this).current() == null) {
                    enter(Screen.SELFIE_SERVICE);
                    return;
                }
                sendChat(getString(R.string.chat_selfie_prompt), null, null);
            }
            case SUGGEST_REPLY -> chat.suggestReply(this::notice);
            case CONTINUE -> sendChat("请根据当前会话继续上一段对话。", media("continue", getString(R.string.chat_ui_resume), "", 0, ""), null);
        }
    }

    private void attachmentImported(ChatAttachments.Item item) {
        if (item.thread().startsWith("group:")) {
            preferences.edit().putString(attachmentDraftKey(item.scope(), item.thread()), item.id()).apply();
            if (scope.equals(item.scope()) && item.thread().equals("group:" + groupId)
                    && content.getChildAt(0) instanceof GroupChatPage page) bindGroupAttachment(page, groupId);
            return;
        }
        preferences.edit().putString(attachmentDraftKey(item.scope(), item.thread()), item.id()).apply();
        if (chat != null && scope.equals(item.scope()) && character.equals(item.thread())) showPendingAttachment();
    }

    private void bindGroupAttachment(GroupChatPage page, String group) {
        String key = attachmentDraftKey(scope, "group:" + group);
        var item = attachments.find(scope, preferences.getString(key, ""));
        if (item == null) return;
        page.pendingAttachment(item, attachments.localPath(item), () -> previewAttachment(item), () -> {
            preferences.edit().remove(key).apply();
            attachments.discard(item);
        }, () -> preferences.edit().remove(key).apply());
    }

    private static String attachmentDraftKey(String account, String recipient) {
        return account + ":attachment-draft:" + recipient;
    }

    private ChatAttachments.Item pendingAttachment() {
        return attachments.find(scope, preferences.getString(attachmentDraftKey(scope, character), ""));
    }

    private void showPendingAttachment() {
        ChatAttachments.Item item = pendingAttachment();
        chat.pendingAttachment(item, attachments.localPath(item), () -> previewAttachment(item), () -> {
            if (queueingChat != null || creating) return;
            preferences.edit().remove(attachmentDraftKey(item.scope(), item.thread())).apply();
            attachments.discard(item);
            showPendingAttachment();
        });
    }

    private void previewAttachment(ChatAttachments.Item item) {
        if (!item.mime().startsWith("image/")) { attachments.open(item); return; }
        String path = attachments.localPath(item);
        if (path == null) { notice(getString(R.string.host_ui_attachment_missing)); return; }
        closeImagePreview();
        settingsKeyboard();
        var overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0xf0091012);
        overlay.setClickable(true);
        var layout = column();
        layout.setPadding(dp(12), dp(6), dp(12), dp(12));
        var header = row();
        var title = label(item.name(), 15, 0xffffffff);
        title.setTextColor(0xffffffff);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(glass.icon("close", getString(R.string.chat_attachment_close_preview), this::closeImagePreview));
        layout.addView(header);
        var image = new android.widget.ImageView(this);
        image.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription(item.name());
        layout.addView(image, new LinearLayout.LayoutParams(-1, 0, 1));
        overlay.addView(layout, new FrameLayout.LayoutParams(-1, -1));
        content.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        imagePreview = overlay;
        overlayHost.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        HostMotion.content(overlay);
        int edge = Math.min(2048, Math.max(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels));
        ChatImages.load(image, path, edge, false, loaded -> {
                    if (loaded || imagePreview != overlay) return;
                    closeImagePreview();
                    notice(getString(R.string.chat_attachment_unreadable));
                });
    }

    private void closeImagePreview() {
        if (imagePreview == null) return;
        overlayHost.removeView(imagePreview);
        content.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        imagePreview = null;
    }

    private void openMedia(ChatTimeline.Row row) {
        if ("voice".equals(row.mediaKind())) {
            if (row.localPath().isEmpty()) notice(getString(R.string.host_ui_recording_missing));
            else {
                stopAudio();
                int generation = audioGeneration;
                audioTurn = row.turnId();
                audioWorker.execute(() -> {
                    try {
                        var clip = ChatPlayback.Clip.inspect(new File(row.localPath()), false);
                        runOnUiThread(() -> {
                            if (generation == audioGeneration && !isDestroyed())
                                chatPlayback.play(ChatPage.audioKey(row), List.of(clip));
                        });
                    } catch (Exception error) {
                        runOnUiThread(() -> {
                            if (generation == audioGeneration) notice(getString(R.string.host_ui_recording_missing));
                        });
                    }
                });
            }
        } else {
            ChatAttachments.Item item = attachments.find(scope, row.localKey());
            if (item != null) previewAttachment(item);
            else notice(getString(R.string.host_ui_device_attachment_missing));
        }
    }

    private void actOnMessages(ChatPage.MessageAction op, List<ChatTimeline.Row> rows) {
        if (rows.isEmpty()) return;
        ChatTimeline.Row first = rows.get(0);
        ChatMessageActions helper = toolsForChat();
        switch (op) {
            case FAVORITE -> {
                helper.favorite(branch, rows, row -> row.kind() == ChatTimeline.Kind.USER ? getString(R.string.chat_ui_me) : name(character));
            }
            case FORWARD -> {
                forwardSelection = List.copyOf(rows);
                enter(Screen.FORWARD);
            }
            case RECALL -> recallMessage(first);
            case TRANSLATE -> helper.translate(first.text());
            case REPLAY -> {
                if ("voice".equals(first.mediaKind())) openMedia(first);
                else replayTurn(first, op);
            }
            case REGENERATE_SPEECH, PLAY_EXISTING -> replayTurn(first, op);
            case REWIND -> confirmRewind(first);
        }
    }

    private View forwardPage() {
        var targets = new ArrayList<ForwardPage.Recipient>();
        for (ModelContacts.Person person : contacts()) {
            JSONObject room = branchFor(person.id);
            targets.add(new ForwardPage.Recipient(person.id, name(person.id), person.portrait,
                    room == null ? "" : room.optString("created_at"),
                    room == null ? "" : room.optString("label"), previews.getOrDefault(person.id, "")));
        }
        var recent = new ArrayList<String>();
        try {
            var stored = new JSONArray(preferences.getString(scope + ":forward-recent", "[]"));
            for (int i = 0; i < stored.length(); i++) recent.add(stored.optString(i));
        } catch (org.json.JSONException ignored) { }
        var messages = new ArrayList<Conversation.ForwardItem>();
        String sourceConversation = name(character) + " · " + branchLabel(branch);
        for (ChatTimeline.Row row : forwardSelection) {
            JSONObject face = media(row.mediaKind(), row.text(), row.localPath(), row.durationMs(), row.name());
            ChatForward forward = row.forward() != null ? row.forward() : new ChatForward(sourceConversation,
                    row.kind() == ChatTimeline.Kind.USER ? getString(R.string.chat_ui_me) : name(character));
            ChatAttachments.Item item = attachments.find(scope, row.localKey());
            try {
                face.put(ChatForward.KEY, forward.json());
                if ("sticker".equals(row.mediaKind())) face.put("stickerId", row.name());
                if (!row.localKey().isEmpty()) face.put("localKey", row.localKey());
                if (item != null) face.put("mime", item.mime());
            } catch (org.json.JSONException error) { throw new IllegalArgumentException(error); }
            messages.add(new Conversation.ForwardItem(row.text(), face));
        }
        Conversation source = conversation;
        String connectionScope = scope;
        return new ForwardPage(this, glass, targets, recent, messages.size(), this::onBackPressed,
                (target, result) -> {
                    if (source == null || source != conversation) { result.accept(getString(R.string.host_ui_connect_first)); return; }
                    String id = target.id();
                    withRoom(id, room -> source.forward(room, id, messages, dialogueSpeechEnabled(id), error -> {
                        if (error.isEmpty()) {
                            recent.remove(id);
                            recent.add(0, id);
                            preferences.edit().putString(connectionScope + ":forward-recent",
                                    new JSONArray(recent.subList(0, Math.min(recent.size(), 12))).toString()).apply();
                        }
                        result.accept(error);
                    }), () -> result.accept(getString(R.string.host_ui_open_chat_error)));
                }, total -> {
                    onBackPressed();
                    notice(getString(R.string.host_ui_queued, total));
                });
    }

    private void withRoom(String id, java.util.function.Consumer<String> ready) {
        withRoom(id, ready, () -> {});
    }

    private void withRoom(String id, java.util.function.Consumer<String> ready, Runnable failed) {
        if (conversation == null) { notice(getString(R.string.host_ui_connect_first)); return; }
        var existing = branchFor(id);
        if (existing != null) { ready.accept(existing.optString("id")); return; }
        Conversation source = conversation;
        source.createBranch(id, room -> {
            if (source != conversation) return;
            String roomId = room.optString("id");
            branches.put(room);
            preferences.edit().putString(roomKey(id), roomId).apply();
            ready.accept(roomId);
            refreshLists();
        }, failed);
    }

    private void replayTurn(ChatTimeline.Row row, ChatPage.MessageAction action) {
        boolean tap = action == ChatPage.MessageAction.PLAY_EXISTING;
        boolean regenerate = action == ChatPage.MessageAction.REGENERATE_SPEECH;
        if (row.kind() != ChatTimeline.Kind.REPLY) { notice(getString(R.string.host_ui_no_recording)); return; }
        if (api == null || row.messageId().isEmpty()) {
            if (!tap) notice(getString(R.string.host_ui_wait_playback));
            return;
        }
        ChatPage target = chat;
        B6Client source = api;
        int lookup = ++speechLookup;
        if (tap && chatPlayback.restart(ChatPage.audioKey(row))) return;
        if (!tap) {
            stopAudio();
            audioTurn = row.turnId();
            showStatus(getString(regenerate ? R.string.host_ui_regenerating_audio : R.string.host_ui_loading_audio));
        }
        int request = audioGeneration;
        audioWorker.execute(() -> {
            try {
                String path = "/v1/messages/" + row.messageId() + "/replay";
                JSONArray jobs = new JSONArray();
                if (!regenerate) {
                    try { jobs = source.json(path, null).getJSONArray("jobs"); }
                    catch (B6Client.Failure error) {
                        if (tap || error.status != 405) throw error;
                    }
                }
                if (jobs.length() == 0 && !tap) {
                    jobs = requestSpeech(source, path, UUID.randomUUID().toString(), regenerate);
                }
                List<String> speech = speechJobIds(jobs);
                runOnUiThread(() -> {
                    if (chat != target || source != api || lookup != speechLookup || request != audioGeneration) return;
                    if (speech.isEmpty()) {
                        if (!tap) notice(getString(R.string.host_ui_no_audio));
                        return;
                    }
                    if (tap) stopAudio();
                    audioTurn = row.turnId();
                    playSpeech(speech, ChatPage.audioKey(row), audioGeneration);
                });
            } catch (Exception error) { runOnUiThread(() -> {
                if (!tap && chat == target && source == api && request == audioGeneration && lookup == speechLookup)
                    showStatus(getString(R.string.host_ui_replay_error));
            }); }
        });
    }

    private void confirmRewind(ChatTimeline.Row row) {
        if (row.messageId().isEmpty() || conversation == null) { notice(getString(R.string.host_ui_wait_sync)); return; }
        String room = branch;
        ChatPage target = chat;
        Conversation source = conversation;
        source.rewindPoints(room, row.messageId(), points -> {
            if (source != conversation || chat != target || !room.equals(branch)) return;
            var dialog = new android.app.AlertDialog.Builder(this).setTitle(getString(R.string.chat_ui_rewind));
            String[] transition = {""};
            if (points.length() > 0) {
                String[] labels = new String[points.length() + 1];
                labels[0] = getString(R.string.narrative_before_message_actions);
                for (int index = 0; index < points.length(); index++) {
                    JSONObject point = points.optJSONObject(index);
                    int action = NarrativeArchivePage.actionTitle(point.optString("action"));
                    if (action == 0) action = switch (point.optString("action")) {
                        case "CHAT_EVIDENCE" -> R.string.narrative_discussion_recorded;
                        case "DEADLINE" -> R.string.narrative_expired;
                        default -> R.string.narrative_completed;
                    };
                    labels[index + 1] = point.optString("title") + " · " + getString(action);
                }
                transition[0] = points.optJSONObject(points.length() - 1).optString("id");
                dialog.setSingleChoiceItems(labels, labels.length - 1,
                        (choice, index) -> transition[0] = index == 0 ? NarrativeAnchors.BEFORE_MESSAGE_ACTIONS
                                : points.optJSONObject(index - 1).optString("id"));
            } else dialog.setMessage(getString(R.string.host_ui_rewind_desc));
            dialog.setPositiveButton(getString(R.string.host_ui_rewind_confirm), (confirmed, which) -> {
                stopAudio();
                source.rewind(room, row.messageId(), transition[0], selected -> {
                    if (chat == target && room.equals(branch)) select(selected);
                });
            }).setNegativeButton(getString(R.string.chat_ui_cancel), null).show();
        });
    }

    private void recallMessage(ChatTimeline.Row row) {
        if (recalling || conversation == null || chat == null || branch.isEmpty()) return;
        if (!chat.canRecall(row)) {
            notice(getString(R.string.chat_ui_recall_unavailable));
            return;
        }
        String room = branch, owner = character;
        String draftKey = scope + ":draft:" + owner;
        recalling = true;
        conversation.recall(room, owner, row, view -> {
            recalling = false;
            if (!row.turnId().isEmpty() && room.equals(branch)) {
                if (row.turnId().equals(audioTurn)) stopAudio();
                if (row.turnId().equals(latest.optString("turnId"))) latest = new JSONObject();
            }
            if (chat != null && room.equals(branch)) {
                chat.display(view);
                chat.restoreRecalledText(row.text());
                preferences.edit().putString(draftKey, chat.input.getText().toString()).apply();
                showStatus(getString(R.string.shell_synced));
            } else {
                String draft = preferences.getString(draftKey, "");
                preferences.edit().putString(draftKey, ChatPage.mergeRecalledText(draft, row.text())).apply();
            }
        }, code -> {
            recalling = false;
            if (chat != null && room.equals(branch)) {
                notice(getString("recall_not_latest_text".equals(code) || "recall_turn_missing".equals(code)
                        ? R.string.chat_ui_recall_unavailable : R.string.chat_ui_recall_failed));
            }
        });
    }

    private void send() {
        if (chat == null) return;
        String draft = chat.input.getText().toString().trim();
        ChatAttachments.Item item = pendingAttachment();
        if (item == null) {
            if (!draft.isEmpty()) sendChat(draft, null, draft);
            return;
        }
        String path = attachments.localPath(item);
        if (path == null) { notice(getString(R.string.host_ui_attachment_missing)); return; }
        boolean image = item.mime().startsWith("image/");
        String caption = draft.isEmpty() ? item.name() : image ? draft : item.name() + "\n" + draft;
        JSONObject face = media(image ? "image" : "file", caption, path, 0, item.name());
        try { face.put("localKey", item.id()).put("mime", item.mime()); }
        catch (org.json.JSONException invalid) { throw new IllegalArgumentException(invalid); }
        String prompt = draft.isEmpty() ? (image ? "用户发送了一张图片。" : "用户发送了一个文件。") : draft;
        sendChat(prompt, face, draft, item);
    }

    private boolean sendSticker(ChatStickers.Sticker sticker) {
        if (chat == null || creating || queueingChat != null) return false;
        if (conversation == null) { settings(); return false; }
        try {
            String style = sticker.character().isEmpty() ? sticker.label() : sticker.character() + " · " + sticker.label();
            sendChat(getString(R.string.chat_sticker_message, style), sticker.presentation(true), null);
            return true;
        } catch (org.json.JSONException error) {
            throw new IllegalStateException(error);
        }
    }

    private void sendChat(String text, JSONObject originalFace, String draft) {
        sendChat(text, originalFace, draft, null);
    }

    private void sendChat(String text, JSONObject originalFace, String draft, ChatAttachments.Item item) {
        if (chat == null || creating || queueingChat != null) return;
        if (conversation == null) { settings(); return; }
        ChatPage target = chat;
        String recipient = character;
        String account = scope;
        ChatTimeline.Quote quote = target.selectedQuote();
        JSONObject face = originalFace;
        String prompt = text;
        if (quote != null) {
            if (face == null) face = media("text", text, "", 0, "");
            try { face.put("quote", new JSONObject().put("author", quote.author()).put("text", quote.text())); }
            catch (org.json.JSONException e) { throw new IllegalArgumentException(e); }
            prompt = "引用 " + quote.author() + "：" + quote.text() + "\n\n" + text;
        }
        final JSONObject presentation = face;
        final String body = prompt;
        String caption = face == null ? text : Conversation.display(text,face);
        var source = conversation;
        queueingChat = target;
        refreshControls();
        java.util.function.Consumer<String> deliver = room -> {
            if (chat == target) {
                branch = room;
                settingsKeyboard();
            }
            source.send(room, recipient, body, dialogueSpeechEnabled(recipient), false, presentation, (requestId, error) -> {
                if (queueingChat == target) queueingChat = null;
                refreshControls();
                if (!error.isEmpty()) {
                    notice(error);
                    return;
                }
                if (item != null) {
                    String key = attachmentDraftKey(account, recipient);
                    if (item.id().equals(preferences.getString(key, ""))) preferences.edit().remove(key).apply();
                }
                if (scope.equals(account) && chat != null && recipient.equals(character)) {
                    if (chat == target && presentation != null && "sticker".equals(presentation.optString("kind")))
                        target.focusSentSticker(requestId);
                    if (draft != null && draft.equals(chat.input.getText().toString().trim())) chat.input.setText("");
                    if (chat == target && quote == target.selectedQuote()) target.clearQuote();
                    if (item != null) showPendingAttachment();
                } else if (draft != null && draft.equals(preferences.getString(account + ":draft:" + recipient, "").trim())) {
                    preferences.edit().remove(account + ":draft:" + recipient).apply();
                }
                if (scope.equals(account)) {
                    previews.put(recipient, caption);
                    updateInbox();
                }
            });
        };
        if (!branch.isEmpty()) {
            deliver.accept(branch);
        } else {
            creating = true;
            refreshControls();
            source.createBranch(recipient, room -> {
                creating = false;
                String roomId = room.optString("id");
                branches.put(room);
                preferences.edit().putString(roomKey(recipient), roomId).apply();
                deliver.accept(roomId);
                refreshControls();
                refreshLists();
            }, () -> {
                creating = false;
                if (queueingChat == target) queueingChat = null;
                refreshControls();
            });
        }
    }

    private void render() {
        if (chat == null || conversation == null || branch.isEmpty()) return;
        String selected = branch;
        ChatPage target = chat;
        conversation.view(selected, view -> {
            if (target == chat && selected.equals(branch)) target.display(view);
        });
    }

    private void loadReplyLanguages(String owner, ChatPage target) {
        String cached = preferences.getString(scope + ":reply-display:" + owner, "");
        if (!cached.isEmpty()) {
            try { target.setReplyTranslation(new JSONObject(cached)); }
            catch (org.json.JSONException ignored) {}
        }
        B6Client client = api;
        if (client == null) return;
        new Thread(() -> {
            try {
                JSONObject result = client.json(ReplyLanguagePage.path(owner), null);
                runOnUiThread(() -> {
                    if (api != client || chat != target || isDestroyed()) return;
                    rememberReplyLanguages(owner, result);
                    target.setReplyTranslation(result);
                });
            } catch (Exception error) {
                android.util.Log.d("CampusB7", "Reply language settings unavailable");
            }
        }, "chat-reply-languages").start();
    }

    private void rememberReplyLanguages(String owner, JSONObject settings) {
        preferences.edit().putString(scope + ":reply-display:" + owner, settings.toString()).apply();
    }

    private ReplyLanguages cachedReplyLanguages(String owner) {
        String saved = preferences.getString(scope + ":reply-display:" + owner, "");
        if (saved.isEmpty()) return null;
        try { return ReplyLanguages.read(new JSONObject(saved)); }
        catch (Exception invalid) { return null; }
    }

    private void openPresentation() {
        settingsKeyboard();
        stopAudio();
        runtime.open(scope, branch.isEmpty() ? "model:" + character : branch, character, modelId(character), latest);
    }

    private void settingsKeyboard() {
        View focused = getCurrentFocus();
        if (focused != null) ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(focused.getWindowToken(), 0);
    }

    private void autoPlayReply(JSONObject result) {
        String job = result.optString("speechId");
        String message = result.optString("speechMessageId");
        if (api == null || job.isEmpty() && message.isEmpty()) return;
        stopAudio();
        audioTurn = result.optString("turnId");
        String bubble = "reply:" + audioTurn;
        int generation = audioGeneration;
        boolean chunked = result.optBoolean("speechChunked");
        B6Client client = api;
        showStatus(getString(R.string.host_ui_loading_audio));
        audioWorker.execute(() -> {
            String requestId = UUID.randomUUID().toString();
            for (int attempt = 0; attempt <= CHAT_SPEECH_RETRIES && generation == audioGeneration; attempt++) {
                try {
                    List<String> jobs;
                    if (attempt == 0 && !job.isEmpty() && (!chunked || message.isEmpty())) {
                        jobs = List.of(job);
                    } else {
                        if (message.isEmpty()) break;
                        if (generation != audioGeneration) return;
                        jobs = speechJobIds(requestSpeech(client, "/v1/messages/" + message + "/replay",
                                requestId, false));
                        requestId = UUID.randomUUID().toString();
                    }
                    streamChatSpeech(client, jobs, bubble, generation);
                    return;
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception error) {
                    if (error instanceof B6Client.Failure failure
                            && ("speech_cancelled".equals(failure.code) || "speech_text_unavailable".equals(failure.code))) break;
                }
            }
            audioUnavailable(generation);
        });
    }

    private static JSONArray requestSpeech(B6Client client, String path, String requestId, boolean regenerate) throws Exception {
        var body = new JSONObject().put("client_request_id", requestId);
        if (regenerate) body.put("regenerate", true);
        return client.json(path, body).getJSONArray("jobs");
    }

    private static List<String> speechJobIds(JSONArray jobs) throws org.json.JSONException {
        var ids = new ArrayList<String>();
        for (int i = 0; i < jobs.length(); i++) ids.add(jobs.getJSONObject(i).getString("id"));
        return ids;
    }

    private void playLatest() {
        String job = latest.optString("speechId");
        if (api == null) return;
        if (job.isEmpty() || latest.optBoolean("speechChunked") || !runtime.isReady()) {
            autoPlayReply(latest);
            return;
        }
        stopAudio();
        audioTurn = latest.optString("turnId");
        int generation = audioGeneration;
        B6Client client = api;
        audioWorker.execute(() -> {
            File file = null;
            try {
                String asset = readySpeech(client, job, generation);
                file = File.createTempFile("b7-audio-", ".wav", getCacheDir());
                client.audio(asset, file);
                File downloaded = file;
                runOnUiThread(() -> {
                    if (generation != audioGeneration || isDestroyed() || !runtime.isReady()) {
                        downloaded.delete();
                        return;
                    }
                    audioFile = downloaded;
                    runtime.audio(downloaded.getAbsolutePath());
                });
            } catch (Exception error) {
                if (file != null) file.delete();
                audioUnavailable(generation);
            }
        });
    }

    private String readySpeech(B6Client client, String job, int generation) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 75000;
        while (generation == audioGeneration && android.os.SystemClock.elapsedRealtime() < deadline) {
            JSONObject result = client.json("/v1/speech/jobs/" + job, null);
            String state = result.optString("status");
            if ("completed".equals(state)) return result.getString("asset_id");
            if ("cancelled".equals(state)) throw new B6Client.Failure(409, "speech_cancelled");
            if (!"queued".equals(state) && !"running".equals(state)) break;
            Thread.sleep(450);
        }
        throw new java.io.IOException("Speech not available");
    }

    private void playSpeech(List<String> jobs, String bubble, int generation) {
        B6Client client = api;
        showStatus(getString(R.string.host_ui_loading_audio));
        audioWorker.execute(() -> {
            try {
                streamChatSpeech(client, jobs, bubble, generation);
            } catch (Exception error) {
                audioUnavailable(generation);
            }
        });
    }

    private void streamChatSpeech(B6Client client, List<String> jobs, String bubble, int generation) throws Exception {
        if (jobs.isEmpty()) throw new java.io.IOException("No speech jobs");
        int threshold = Math.min(jobs.size(), SpeechExpression.START_BUFFER);
        var initial = new ArrayList<ChatPlayback.Clip>(threshold);
        try {
            for (int index = 0; index < threshold; index++) {
                initial.add(loadSpeechClip(client, jobs, index, generation));
            }
        } catch (Exception error) {
            initial.forEach(ChatPlayback.Clip::discard);
            throw error;
        }
        runOnUiThread(() -> {
            if (generation != audioGeneration || isDestroyed()) {
                initial.forEach(ChatPlayback.Clip::discard);
                return;
            }
            chatPlayback.play(bubble, initial, jobs.size());
            showStatus(getString(R.string.host_ui_audio_ready));
        });
        try {
            for (int index = threshold; index < jobs.size(); index++) {
                var clip = loadSpeechClip(client, jobs, index, generation);
                runOnUiThread(() -> {
                    if (generation != audioGeneration || isDestroyed()) clip.discard();
                    else chatPlayback.append(bubble, clip);
                });
            }
        } catch (Exception error) {
            runOnUiThread(() -> {
                if (generation != audioGeneration || isDestroyed()) return;
                chatPlayback.finishLoading(bubble);
                audioUnavailable(generation);
            });
        }
    }

    private ChatPlayback.Clip loadSpeechClip(B6Client client, List<String> jobs, int index, int generation) throws Exception {
        if (generation != audioGeneration) throw new InterruptedException();
        int next = index + SpeechExpression.START_BUFFER - 1;
        if (index > 0 && next < jobs.size() && client instanceof PhoneClient)
            client.json("/v1/speech/jobs/" + jobs.get(next), null);
        String asset = readySpeech(client, jobs.get(index), generation);
        if (generation != audioGeneration) throw new InterruptedException();
        File file = File.createTempFile("b7-audio-", ".wav", getCacheDir());
        try {
            client.audio(asset, file);
            return ChatPlayback.Clip.inspect(file, true);
        } catch (Exception error) {
            file.delete();
            throw error;
        }
    }

    private void audioUnavailable(int generation) {
        runOnUiThread(() -> {
            if (generation == audioGeneration && !isDestroyed())
                showStatus(getString(R.string.host_ui_audio_unavailable));
        });
    }

    private void stopAudio() {
        audioGeneration++;
        audioTurn = "";
        if (voiceNotes != null) voiceNotes.stopPlayback();
        runtime.stopAudio();
        chatPlayback.stop();
        if (audioFile != null) { audioFile.delete(); audioFile = null; }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == EXPORT_WORLD_BACKUP || request == IMPORT_WORLD_BACKUP) {
            if (result == RESULT_OK && data != null && data.getData() != null)
                transferWorldBackup(data.getData(), request == IMPORT_WORLD_BACKUP);
            return;
        }
        View origin = content.getChildAt(0);
        if (request == PICK_STORY_PACKAGE) {
            if (origin instanceof GeneratedStoryPage page && result == RESULT_OK && data != null && data.getData() != null)
                importStoryPackage(page, data.getData());
            return;
        }
        if (request == PICK_GROUP_AVATAR) {
            if (origin instanceof GroupInfoPage && result == RESULT_OK && data != null && data.getData() != null)
                importGroupAvatar(data.getData(), groupId);
            return;
        }
        if (request == AgentPage.PICK_SKILL) {
            if (origin instanceof AgentPage page && result == RESULT_OK && data != null) page.picked(data.getData());
            return;
        }
        if (request == CharacterCardFlow.PICK_CARD || request == CharacterCardFlow.PICK_COVER
                || request == CharacterCardFlow.SAVE_EXPORT) {
            if (origin instanceof CharacterCardFlow cards)
                cards.picked(request, result == RESULT_OK && data != null ? data.getData() : null);
            return;
        }
        if (attachments.onActivityResult(request, result, data, message -> {
            if (origin != null && origin == content.getChildAt(0)) notice(message);
        })) return;
        if (request == ProfileEditor.REQUEST && result == RESULT_OK) profileSaved();
        if (request == PICK_WALLPAPER && result == RESULT_OK && data != null && data.getData() != null) {
            pendingWallpaper = data.getData();
            importWallpaper();
        }
        if (request == RuntimeSupervisor.OPEN) {
            runtime.activityReturned();
            stopAudio();
            if (screen == Screen.CALL && videoCall) {
                videoLaunched = false;
                hangup();
            }
        }
    }

    @Override protected void onDestroy() {
        if (messageActions != null) messageActions.dismiss();
        feedback.clear();
        releaseCall();
        stopAudio();
        cancelNote();
        voiceNotes.close();
        runtime.dispose();
        storyWorker.shutdown();
        audioWorker.shutdownNow();
        if (conversation != null) conversation.close();
        super.onDestroy();
    }

    @Override protected void onStop() {
        unregisterReceiver(lifeMessages);
        super.onStop();
        cancelNote();
        if (screen == Screen.CALL && !videoLaunched && callAudio != null) hangup();
    }

    @Override protected void onStart() {
        super.onStart();
        androidx.core.content.ContextCompat.registerReceiver(this, lifeMessages,
                new android.content.IntentFilter(CharacterLife.ACTION_CHANGED),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    @Override protected void onResume() {
        super.onResume();
        requestInitialNotificationPermission();
        if (content.getChildAt(0) instanceof WorldPage world) world.clearExpansion();
        if (content.getChildAt(0) instanceof ServiceConfigPage service) service.refreshFishMcpAccount();
        LifeJob.schedule(this, true);
        if (api instanceof PhoneClient phone) {
            refreshLists();
            if (screen == Screen.CHAT) {
                loadChat();
                refreshNarrativeCard(chat, character, branch);
            } else if (content.getChildAt(0) instanceof NarrativeArchivePage archive) {
                loadNarrativeArchive(archive);
            }
        }
        openLifeNotification(getIntent());
        openAppointmentNotification(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openLifeNotification(intent);
        openAppointmentNotification(intent);
    }

    private void requestInitialNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT < 33 || preferences.getBoolean("initialNotificationPermissionRequested", false))
            return;
        preferences.edit().putBoolean("initialNotificationPermissionRequested", true).apply();
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, AppointmentNotifications.PERMISSION);
    }

    private void openAppointmentNotification(Intent intent) {
        if (intent == null || !AppointmentNotifications.OPEN.equals(intent.getAction())) return;
        intent.setAction(null);
        String id = intent.getStringExtra("appointmentId");
        var scope = WorldScope.capture(this);
        if (id == null || !scope.worldId().equals(intent.getStringExtra("worldId"))) {
            notice(getString(R.string.encounter_appointment_unavailable));
            return;
        }
        storyWorker.execute(() -> {
            try (var store = new PhoneStore(this)) {
                var row = store.inWorld(scope.worldId(), () -> store.get(WorldAppointments.KIND, id));
                if (row == null) return;
                var booking = WorldAppointments.Appointment.read(row);
                runOnUiThread(() -> {
                    if (isDestroyed() || !scope.current(this)) return;
                    var world = runtime.world();
                    if (booking.active(world.now()) && booking.playerArrivedAt() == null) {
                        enter(Screen.WORLD);
                        int minute = world.localTime().toLocalTime().toSecondOfDay() / 60;
                        for (var group : WorldScenes.read(this)) {
                            var variant = CampusSceneTime.variant(group, minute);
                            var scene = world.scene(variant.id());
                            if (scene != null && scene.sceneId().equals(booking.scene())
                                    && runtime.openNarrativeExploration(group, variant, booking.character(),
                                            java.util.Set.copyOf(booking.participants()))) return;
                        }
                        notice(getString(R.string.encounter_appointment_unavailable));
                    } else {
                        lifeAppointment = booking.id();
                        lifeDate = booking.start().atZone(booking.timezone()).toLocalDate();
                        enter(Screen.LIFE_EVENT);
                    }
                });
            } catch (Exception error) {
                android.util.Log.w("CampusWorld", "Could not open appointment notification", error);
            }
        });
    }

    private void openLifeNotification(Intent intent) {
        if (intent == null || !CharacterLife.ACTION_OPEN.equals(intent.getAction())) return;
        intent.setAction(null);
        if (!(api instanceof PhoneClient phone)) return;
        String owner = intent.getStringExtra("owner"), room = intent.getStringExtra("room"), id = intent.getStringExtra("message");
        if (owner == null || room == null || id == null || person(owner) == null) return;
        var expected = WorldScope.capture(this);
        String notifiedWorld = intent.getStringExtra("worldId");
        String world = notifiedWorld == null ? PhoneStore.legacyWorld(preferences) : notifiedWorld;
        audioWorker.execute(() -> {
            try {
                if (!world.equals(expected.worldId())) {
                    if (!phone.proactive().hasDestination(owner, room, id, world)) return;
                    runOnUiThread(() -> {
                        if (isDestroyed() || !expected.current(this)) return;
                        new android.app.AlertDialog.Builder(this).setTitle("切换世界")
                                .setMessage("这条消息来自另一个世界。切换后打开会话。")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("切换", (dialog, button) -> switchWorld(world, () -> {
                                    try {
                                        var target = phone.proactive().destination(owner, room, id, world);
                                        if (target != null) select(target);
                                    } catch (Exception error) { notice("这条消息暂时无法打开。"); }
                                })).show();
                    });
                    return;
                }
                JSONObject target = phone.proactive().destination(owner, room, id, world);
                runOnUiThread(() -> {
                    if (target != null && api == phone && !isDestroyed() && expected.current(this)) select(target);
                });
            } catch (Exception error) { android.util.Log.w("CharacterLife", "Could not open notification", error); }
        });
    }

    @Override protected void onPause() {
        super.onPause();
        WorldClock.flush(this, WorldScope.capture(this).worldId());
        if (chat != null)
            preferences.edit().putString(scope + ":draft:" + chatOrigin, chat.input.getText().toString()).apply();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        attachments.saveState(out);
        out.putBoolean("settingsTab", screen == Screen.SETTINGS);
        out.putBoolean("generatedStoryPage", screen == Screen.GENERATED_STORIES);
        if (screen == Screen.THEME && themePage != null) {
            AppTheme draft = themePage.draft();
            out.putFloat("themeScale", draft.scale);
            out.putFloat("themeUiScale", draft.uiScale);
            out.putFloat("themeFrostTransparency", draft.frostTransparency);
            out.putFloat("themeWallpaperGray", draft.wallpaperGray);
            out.putFloat("themeSettingsGlassTransparency", draft.settingsGlassTransparency);
            out.putFloat("themeSettingsGlassBlur", draft.settingsGlassBlur);
            out.putFloat("themeWallpaperBlur", draft.wallpaperBlur);
            out.putFloat("themeWallpaperBrightness", draft.wallpaperBrightness);
            out.putInt("themeBackground", draft.background);
            out.putInt("themeForeground", draft.foreground);
            out.putString("themeWallpaper", draft.wallpaper);
            out.putBoolean("themeExperimentalGlass", draft.experimentalGlass);
            out.putBoolean("themeAllGlassSurfaces", draft.allGlassSurfaces);
            out.putString("temporaryWallpaper", temporaryWallpaper);
            out.putParcelable("pendingWallpaper", pendingWallpaper);
        }
    }

    private void refreshControls() {
        if (chat == null) return;
        chat.send.setEnabled(!creating && queueingChat == null);
        chat.setStickerSending(creating || queueingChat != null);
        chat.status.setText(statusText.isEmpty() ? getString(R.string.chat_ui_role) : statusText);
    }

    private void showStatus(String text) {
        statusText = text;
        if (chat != null) chat.status.setText(text);
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout column() { var layout = new LinearLayout(this); layout.setOrientation(LinearLayout.VERTICAL); return layout; }
    private LinearLayout row() { var layout = new LinearLayout(this); layout.setGravity(Gravity.CENTER_VERTICAL); return layout; }
    private TextView label(String text, int size, int color) { var label = new TextView(this); label.setText(text); glass.text(label,size,color); return label; }
    private EditText field(String hint, int type) {
        var field = new EditText(this);
        field.setHint(hint);
        field.setInputType(type);
        glass.text(field,16,0xff163c32);
        if (glass.fullGlass() || !glass.experimentalGlass()) {
            GlassInput.style(field, glass);
            field.setHintTextColor(glass.ink(MUTED));
            field.setPadding(dp(14), dp(10), dp(14), dp(10));
            field.setMinHeight(dp(48));
            var slot = new LinearLayout.LayoutParams(-1, -2);
            slot.bottomMargin = dp(6);
            field.setLayoutParams(slot);
        }
        return field;
    }
    private CompoundButton check(String text, boolean value) {
        CompoundButton check = LiquidControls.check(this, glass);
        check.setText(text);
        check.setChecked(value);
        check.setMinHeight(dp(48));
        glass.text(check, 16, 0xff163c32);
        return check;
    }
}
