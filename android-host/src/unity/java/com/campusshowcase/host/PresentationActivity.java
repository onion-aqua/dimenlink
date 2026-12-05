package com.campusshowcase.host;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.ResultReceiver;
import android.content.res.ColorStateList;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.unity3d.player.UnityPlayer;
import com.unity3d.player.UnityPlayerActivity;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class PresentationActivity extends UnityPlayerActivity {
    private static final int PICK_WARDROBE_PACK = 41;
    private static final int PICK_CALL_FILE = 42;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ResultReceiver host;
    private boolean ready, closing;
    private boolean call;
    private boolean canRotate, landscapeRequested;
    private View orientationButton, loadingOrientationButton;
    private LinearLayout callFooter;
    private boolean glassButtons;
    private TextView status, callSubtitle;
    private CallControls callControls;
    private MutedCallComposer callComposer;
    private View callOverlay;
    private View callBadge;
    private boolean callPickerOpen;
    private SharedPreferences wardrobePreferences;
    private StoryHistoryAxisView encounterHistory;
    private UnityGlassBackdrop historyBackdrop;
    private DressingRoomControls dressingRoom;
    private CampusExploreControls exploration;
    private EncounterControls encounter;
    private boolean hostBound;
    private final android.content.ServiceConnection hostConnection = new android.content.ServiceConnection() {
        @Override public void onServiceConnected(android.content.ComponentName name, android.os.IBinder service) {}
        @Override public void onServiceDisconnected(android.content.ComponentName name) {
            if (call) finish();
            else closePresentation();
        }
    };
    private boolean stagedBackground;
    private FloatingExploreStick explorationStick;
    private View explorationSceneTouch;
    private boolean openingWardrobeFromMap;
    private ModelLoadingView modelLoading;
    private View loadingBack;
    private GlassUi glass;
    private Context overlayContext;
    private View sceneShade;
    private int themeBackground;
    private UnityGlassBackdrop surfaceBackdrop, badgeBackdrop, subtitleBackdrop, encounterBackdrop;
    private UnityGlassBackdrop navigationBackdrop;
    private final java.util.ArrayList<View> presentationNavigationRows = new java.util.ArrayList<>();
    private View stageControls;
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { leaveBackgroundCall(); }
    };
    private String scene = "sunset";

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(AppLocale.wrap(base));
    }

    @Override protected void onCreate(Bundle state) {
        call = getIntent().getBooleanExtra("call", false);
        boolean livingWorld = getIntent().getBooleanExtra("livingWorld", false);
        boolean story = getIntent().getStringExtra("storyScript") != null;
        canRotate = call || story || livingWorld;
        landscapeRequested = canRotate
                && getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        host = getIntent().getParcelableExtra("host");
        if (host != null) {
            var data = new Bundle();
            data.putInt("pid", Process.myPid());
            data.putParcelable("channel", new Messenger(new Handler(Looper.getMainLooper(), this::receive)));
            host.send(0, data);
        }
        super.onCreate(state);
        mUnityPlayer.getFrameLayout().addOnLayoutChangeListener((view, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> applyPresentationLayout());
        if (canRotate) super.setRequestedOrientation(presentationOrientation());
        wardrobePreferences = getSharedPreferences("dressing_room", MODE_PRIVATE);
        AppTheme theme = AppTheme.load(this);
        glassButtons = theme.experimentalGlass && android.os.Build.VERSION.SDK_INT >= 33;
        overlayContext = AppTheme.interfaceContext(this, theme.uiScale);
        if (overlayContext != this) overlayContext.getTheme().setTo(getTheme());
        boolean wardrobe = !call && getIntent().getBooleanExtra("wardrobe", false);
        String place = getIntent().getStringExtra("explorationPlace");
        if (call || livingWorld) hostBound = bindService(new Intent(this, EncounterHostService.class), hostConnection,
                Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT);
        stagedBackground = getIntent().getBooleanExtra("stagedBackground", false);
        boolean walkableScene = place != null && !"dressing_room".equals(place);
        int timeLabel = getIntent().getIntExtra("explorationTimeLabel", 0);
        int scenePalette = livingWorld ? theme.background : wardrobe ? 0xfff8f2ea : 0;
        glass = new GlassUi(overlayContext, new AppTheme(theme.scale, scenePalette, 0, "", glassButtons,
                theme.allGlassSurfaces, theme.uiScale, theme.frostTransparency, 0,
                theme.settingsGlassTransparency, theme.settingsGlassBlur));
        themeBackground = theme.background;
        sceneShade = new View(this);
        sceneShade.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        updateSceneExposure();
        mUnityPlayer.getFrameLayout().addView(sceneShade, new FrameLayout.LayoutParams(-1, -1));
        if (call) {
            getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            addCallOverlay(state == null);
            registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
        } else if (wardrobe) {
            dressingRoom = new DressingRoomControls(overlayContext, glass,
                    wardrobePreferences, this::sendToUnity, this::leave,
                    this::chooseWardrobePack, this::showModelLoading);
            mUnityPlayer.getFrameLayout().addView(dressingRoom, new FrameLayout.LayoutParams(-1, -1));
            applySafeInsets(dressingRoom);
            if (place != null) {
                dressingRoom.setVisibility(View.GONE);
                int greeting = "classroom".equals(place) ? R.string.explore_classroom_greeting
                        : walkableScene ? R.string.explore_campus_greeting : R.string.explore_greeting;
                exploration = new CampusExploreControls(overlayContext, glass,
                        getIntent().getStringExtra("explorationTitle"), walkableScene ? timeLabel : 0, greeting, this::leave,
                        () -> send("exploreGreet", null, null), walkableScene ? null : this::openExplorationWardrobe,
                        livingWorld);
                var frame = mUnityPlayer.getFrameLayout();
                frame.setMotionEventSplittingEnabled(true);
                // Separate targets let one finger move while another is forwarded to Unity's camera.
                explorationSceneTouch = new View(overlayContext);
                explorationSceneTouch.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                explorationSceneTouch.setOnTouchListener((view, event) -> {
                    frame.onTouchEvent(event);
                    return true;
                });
                frame.addView(explorationSceneTouch, new FrameLayout.LayoutParams(-1, -1));
                explorationStick = new FloatingExploreStick(overlayContext, glass, this::sendExplorationStick);
                frame.addView(explorationStick, new FrameLayout.LayoutParams(0, 0, Gravity.BOTTOM | Gravity.LEFT));
                frame.addView(exploration, new FrameLayout.LayoutParams(-1, -1));
                exploration.addOnLayoutChangeListener((view, left, top, right, bottom,
                        oldLeft, oldTop, oldRight, oldBottom) -> layoutExplorationStick());
                applySafeInsets(exploration);
                if (livingWorld) {
                    getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
                    encounter = new EncounterControls(overlayContext, glass, this::forwardEncounterControl);
                    frame.addView(encounter, new FrameLayout.LayoutParams(-1, -1));
                    applySafeInsets(encounter);
                    encounterHistory = new StoryHistoryAxisView(overlayContext, glass);
                    frame.addView(encounterHistory, new FrameLayout.LayoutParams(-1, -1));
                    applySafeInsets(encounterHistory);
                    historyBackdrop = glass.unityControls(frame, encounterHistory.bubbleView());
                    encounter.replyPanel().addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or_, ob) ->
                            positionEncounterHistory());
                    exploration.addEncounterAction(encounter.endButton());
                    orientationButton = orientationControl();
                    exploration.addOrientationAction(orientationButton);
                    encounter.setLandscape(isLandscape());
                    encounterBackdrop = glass.unityControls(frame, encounter.replyPanel());
                }
                if (glassButtons || livingWorld) surfaceBackdrop = glass.unityControls(frame, exploration.navigation());
            } else {
                if (glassButtons) surfaceBackdrop = glass.unityControls(mUnityPlayer.getFrameLayout(), dressingRoom);
                if (state == null) HostMotion.page(dressingRoom);
            }
        } else if (story) {
            var overlay = new FrameLayout(overlayContext);
            var row = addPresentationNavigation(overlay, false);
            var frame = mUnityPlayer.getFrameLayout();
            frame.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
            applySafeInsets(overlay);
            if (glassButtons) navigationBackdrop = glass.unityControls(frame, row);
        } else addStageControls(state == null);
        int loadingLabel = call ? R.string.model_loading_video : place != null ? R.string.presentation_loading_scene
                : getIntent().hasExtra("storyScript") ? R.string.presentation_loading_story : R.string.wardrobe_loading;
        showModelLoading(loadingLabel);
        getOnBackInvokedIfAvailable();
    }

    private void showModelLoading(int label) {
        if (label == 0) {
            revealLoadedModel();
            return;
        }
        if (closing) return;
        if (modelLoading != null) {
            modelLoading.setStatus(getText(label));
            return;
        }
        modelLoading = new ModelLoadingView(overlayContext, glass, label);
        modelLoading.setClickable(true);
        var navigation = new FrameLayout(overlayContext);
        addPresentationNavigation(navigation, true, modelLoading.scene());
        loadingBack = navigation;
        modelLoading.addNavigation(navigation);
        mUnityPlayer.getFrameLayout().addView(modelLoading, new FrameLayout.LayoutParams(-1, -1));
        applyPresentationLayout();
    }

    private void openExplorationWardrobe() {
        openingWardrobeFromMap = true;
        send("exploreWardrobe", null, null);
    }

    private void receiveExploration(String type, JSONObject packet) {
        switch (type) {
            case "exploreReady" -> {
                exploration.setRoomReady();
                explorationStick.setEnabled(!stagedBackground);
                revealLoadedModel();
            }
            case "exploreProximity" -> {
                boolean near = packet.optBoolean("near");
                exploration.setNear(near);
                if (encounter != null) encounter.setNear(near);
            }
            case "exploreGreeted" -> exploration.showGreeting();
            case "wardrobeCatalog" -> {
                if (!openingWardrobeFromMap) return;
                openingWardrobeFromMap = false;
                mUnityPlayer.getFrameLayout().removeView(exploration);
                exploration = null;
                mUnityPlayer.getFrameLayout().removeView(explorationStick);
                explorationStick = null;
                mUnityPlayer.getFrameLayout().removeView(explorationSceneTouch);
                explorationSceneTouch = null;
                dressingRoom.setVisibility(View.VISIBLE);
                dressingRoom.requestApplyInsets();
                if (surfaceBackdrop != null) surfaceBackdrop.stop();
                if (glassButtons) {
                    surfaceBackdrop = glass.unityControls(mUnityPlayer.getFrameLayout(), dressingRoom);
                    surfaceBackdrop.start();
                }
                HostMotion.page(dressingRoom);
            }
        }
    }

    private void updateSceneExposure() {
        boolean night = AppTheme.darkBackground(AppTheme.resolvedBackground(this, themeBackground));
        if (call || getIntent().getBooleanExtra("wardrobe", false)) {
            sceneShade.setBackgroundColor(Color.TRANSPARENT);
            glass.setBackgroundExposure(255);
            return;
        }
        int shade = GlassUi.backgroundShade(night);
        sceneShade.setBackgroundColor(shade);
        // PixelCopy reads the Unity surface before Android composites the shade and controls.
        glass.setBackgroundExposure(night);
    }

    private void chooseWardrobePack() {
        var picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(picker, PICK_WARDROBE_PACK);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_CALL_FILE) {
            callPickerOpen = false;
            if (call && !closing && result == RESULT_OK && data != null && data.getData() != null)
                notifyHost("file", data.getData().toString());
            return;
        }
        if (request != PICK_WARDROBE_PACK || result != RESULT_OK || data == null || dressingRoom == null) return;
        var files = new ArrayList<Uri>();
        var selection = data.getClipData();
        if (selection != null) {
            for (int i = 0; i < selection.getItemCount(); i++) files.add(selection.getItemAt(i).getUri());
        } else if (data.getData() != null) files.add(data.getData());
        if (files.isEmpty()) return;
        dressingRoom.setPackStatus(true, R.string.wardrobe_pack_loading);
        Context context = getApplicationContext();
        new Thread(() -> {
            int imported = 0;
            for (Uri uri : files) {
                try {
                    WardrobePacks.install(context, uri);
                    imported++;
                } catch (java.io.IOException | org.json.JSONException error) {
                    Log.w("Wardrobe", "Unable to install pack", error);
                }
            }
            int count = imported;
            main.post(() -> {
                if (closing || isDestroyed()) return;
                dressingRoom.setPackStatus(false, count == files.size() ? R.string.wardrobe_pack_added
                        : count == 0 ? R.string.wardrobe_pack_error : R.string.wardrobe_pack_partial);
                if (count > 0) send("wardrobeRefresh", null, null);
            });
        }, "Wardrobe pack import").start();
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        if (sceneShade != null) updateSceneExposure();
        if (canRotate) landscapeRequested = config.orientation == Configuration.ORIENTATION_LANDSCAPE;
        updateOrientationLabel(orientationButton);
        updateOrientationLabel(loadingOrientationButton);
        if (encounter != null) encounter.setLandscape(isLandscape());
        applyPresentationLayout();
        layoutCallBadge();
        layoutCallFooter();
        sendPresentationLayout();
    }

    private boolean isLandscape() {
        return getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    @Override public void setRequestedOrientation(int orientation) {
        // Unity applies its project orientation at startup. In these modes the host owns rotation.
        super.setRequestedOrientation(canRotate ? presentationOrientation() : orientation);
    }

    private int presentationOrientation() {
        return landscapeRequested ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
    }

    private LinearLayout addPresentationNavigation(FrameLayout parent, boolean loading) {
        return addPresentationNavigation(parent, loading, null);
    }

    private LinearLayout addPresentationNavigation(FrameLayout parent, boolean loading, GlassScene backdrop) {
        var row = new LinearLayout(overlayContext);
        row.setClipChildren(false);
        int touch = AppTheme.touchSize(overlayContext);
        row.addView(glass.navIcon(backdrop, "back", getString(R.string.shell_back), this::navigateBack),
                new LinearLayout.LayoutParams(touch, touch));
        if (canRotate) {
            var toggle = orientationControl(backdrop);
            if (loading) loadingOrientationButton = toggle;
            else orientationButton = toggle;
            var control = new LinearLayout.LayoutParams(touch, touch);
            control.setMarginStart(dp(8));
            row.addView(toggle, control);
        }
        var slot = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        slot.setMargins(dp(12), dp(8), 0, 0);
        parent.addView(row, slot);
        presentationNavigationRows.add(row);
        applyPresentationLayout();
        return row;
    }

    private View orientationControl() {
        return orientationControl(null);
    }

    private View orientationControl(GlassScene backdrop) {
        var toggle = glass.navIcon(backdrop, "screenRotate", "", () -> {
            if (closing) return;
            landscapeRequested = !isLandscape();
            if (explorationStick != null) explorationStick.release();
            super.setRequestedOrientation(presentationOrientation());
            updateOrientationLabel(orientationButton);
            updateOrientationLabel(loadingOrientationButton);
        });
        updateOrientationLabel(toggle);
        return toggle;
    }

    private void updateOrientationLabel(View toggle) {
        if (toggle == null) return;
        String label = getString(landscapeRequested ? R.string.presentation_rotate_to_portrait
                : R.string.presentation_rotate_to_landscape);
        toggle.setContentDescription(label);
        toggle.setTooltipText(label);
    }

    private void addStageControls(boolean entering) {
        var row = new LinearLayout(overlayContext);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClipChildren(false);
        row.addView(button(getString(R.string.shell_back), this::leave));
        row.addView(button(getString(R.string.shell_presentation_light), () -> { if (ready) send("scene", "scene", scene.equals("sunset") ? "day" : "sunset"); }));
        row.addView(button(getString(R.string.shell_presentation_voice), () -> { if (ready) notifyHost("playRequested"); }));
        var placement = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        placement.topMargin = dp(20);
        mUnityPlayer.getFrameLayout().addView(row, placement);
        stageControls = row;
        applyPresentationLayout();
        if (entering) HostMotion.page(row);
        if (glassButtons) surfaceBackdrop = glass.unityControls(mUnityPlayer.getFrameLayout(), row);
        row.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                var cutout = insets.getDisplayCutout();
                if (cutout != null) placement.topMargin = cutout.getSafeInsetTop() + dp(8);
            }
            view.setLayoutParams(placement);
            return insets;
        });
    }

    private int dp(float value) { return Math.round(value * overlayContext.getResources().getDisplayMetrics().density); }

    private void addCallOverlay(boolean entering) {
        var overlay = new FrameLayout(overlayContext);
        callOverlay = overlay;
        overlay.setClipChildren(false);
        overlay.setClipToPadding(false);
        mUnityPlayer.getFrameLayout().addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        applySafeInsets(overlay);
        var navigation = addPresentationNavigation(overlay, false);
        if (glassButtons) navigationBackdrop = glass.unityControls(mUnityPlayer.getFrameLayout(), navigation);
        var badge = glass.panel(20, 0xe22b3942);
        var header = new LinearLayout(overlayContext);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setGravity(Gravity.CENTER_HORIZONTAL);
        header.setPadding(dp(17), dp(9), dp(17), dp(10));
        var name = label(getIntent().getStringExtra("characterName"), 18);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        name.setGravity(Gravity.CENTER);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(name);
        status = label(getString(R.string.shell_connecting), 13);
        status.setGravity(Gravity.CENTER);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        header.addView(status);
        badge.addView(header);
        callBadge = badge;
        var top = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        top.topMargin = dp(10);
        top.setMarginStart(dp(28) + 2 * AppTheme.touchSize(overlayContext));
        top.setMarginEnd(dp(16));
        overlay.addView(badge, top);
        if (glass.fullGlass()) badgeBackdrop = glass.unityControls(mUnityPlayer.getFrameLayout(), badge);

        callControls = new CallControls(overlayContext, glass, true,
                () -> { if (!closing) notifyHost("mute"); },
                () -> { if (!closing) notifyHost("speaker"); }, this::leave, null);
        callFooter = new LinearLayout(overlayContext);
        callFooter.setOrientation(LinearLayout.VERTICAL);
        callFooter.setClipChildren(false);
        callFooter.setClipToPadding(false);
        callSubtitle = label("", 15);
        callSubtitle.setGravity(Gravity.CENTER);
        callSubtitle.setMaxLines(4);
        callSubtitle.setVerticalScrollBarEnabled(true);
        callSubtitle.setMovementMethod(android.text.method.ScrollingMovementMethod.getInstance());
        callSubtitle.setPadding(dp(14), dp(8), dp(14), dp(8));
        callSubtitle.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        var subtitlePlate = glass.panel(18, 0xe5273339);
        subtitlePlate.addView(callSubtitle, new FrameLayout.LayoutParams(-1, -2));
        subtitlePlate.setVisibility(View.GONE);
        var subtitleSlot = new LinearLayout.LayoutParams(-1, -2);
        subtitleSlot.bottomMargin = dp(10);
        callFooter.addView(subtitlePlate, subtitleSlot);
        callFooter.addView(callControls, new LinearLayout.LayoutParams(-1, -2));
        boolean darkComposer = AppTheme.darkBackground(AppTheme.resolvedBackground(this, themeBackground));
        callComposer = new MutedCallComposer(overlayContext, glass, darkComposer, this::pickCallFile,
                () -> notifyHost("dictation"), text -> notifyHost("message", text));
        callComposer.bindScene(mUnityPlayer.getFrameLayout());
        callComposer.setVisibility(View.GONE);
        var composerSlot = new LinearLayout.LayoutParams(-1, -2);
        composerSlot.topMargin = dp(8);
        callFooter.addView(callComposer, composerSlot);
        var bottom = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bottom.setMargins(dp(16), 0, dp(16), dp(18));
        overlay.addView(callFooter, bottom);
        overlay.addOnLayoutChangeListener((view, left, topEdge, right, bottomEdge, oldLeft, oldTop,
                oldRight, oldBottom) -> {
            layoutCallBadge();
            layoutCallFooter();
        });
        layoutCallBadge();
        layoutCallFooter();
        if (glassButtons) surfaceBackdrop = glass.unityControls(mUnityPlayer.getFrameLayout(), callControls);
        if (glass.fullGlass()) subtitleBackdrop = glass.unityControls(mUnityPlayer.getFrameLayout(), subtitlePlate);
        if (entering) HostMotion.page(overlay);
    }

    private void layoutCallFooter() {
        if (callFooter == null) return;
        var params = (FrameLayout.LayoutParams) callFooter.getLayoutParams();
        int available = callOverlay.getWidth() - callOverlay.getPaddingLeft()
                - callOverlay.getPaddingRight() - dp(32);
        if (available <= 0) return;
        boolean landscape = isLandscape();
        int width = landscape ? compactPanelWidth(available, 620) : ViewGroup.LayoutParams.MATCH_PARENT;
        int gravity = landscape ? Gravity.BOTTOM | Gravity.END : Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        int right = landscape ? dp(18) : dp(16);
        int left = dp(16);
        if (params.width != width || params.gravity != gravity || params.leftMargin != left
                || params.rightMargin != right || params.bottomMargin != dp(18)) {
            params.width = width;
            params.leftMargin = left;
            params.gravity = gravity;
            params.rightMargin = right;
            params.bottomMargin = dp(18);
            callFooter.setLayoutParams(params);
        }
        resetLayoutTransform(callFooter);
    }

    private void layoutCallBadge() {
        if (callBadge == null || callOverlay == null ||
                !(callBadge.getLayoutParams() instanceof FrameLayout.LayoutParams params)) return;
        if (isLandscape()) {
            int available = callOverlay.getWidth() - callOverlay.getPaddingLeft() - callOverlay.getPaddingRight();
            if (available <= 0) return;
            params.width = compactPanelWidth(available, 420);
            params.gravity = Gravity.TOP | Gravity.END;
            params.leftMargin = 0;
            params.rightMargin = dp(18);
            params.topMargin = dp(62);
        } else {
            params.width = ViewGroup.LayoutParams.WRAP_CONTENT;
            params.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            params.leftMargin = 0;
            params.rightMargin = 0;
            params.topMargin = dp(10);
            params.setMarginStart(dp(28) + 2 * AppTheme.touchSize(overlayContext));
            params.setMarginEnd(dp(16));
        }
        callBadge.setLayoutParams(params);
    }

    private void applyPresentationLayout() {
        boolean landscape = isLandscape();
        for (View row : presentationNavigationRows) {
            if (row == null) continue;
            resetLayoutTransform(row);
            float navigationScale = landscape ? .84f : 1f;
            row.setPivotX(landscape ? row.getWidth() : row.getWidth() / 2f);
            row.setPivotY(0);
            row.setScaleX(navigationScale);
            row.setScaleY(navigationScale);
            if (row.getLayoutParams() instanceof FrameLayout.LayoutParams params) {
                params.gravity = landscape ? Gravity.TOP | Gravity.END : Gravity.TOP | Gravity.START;
                params.setMargins(landscape ? 0 : dp(12), dp(8), landscape ? dp(18) : 0, 0);
                row.setLayoutParams(params);
            }
        }
        if (stageControls != null) {
            float toolbarScale = landscape ? .84f : 1f;
            stageControls.setPivotX(landscape ? stageControls.getWidth() : stageControls.getWidth() / 2f);
            stageControls.setPivotY(0);
            stageControls.setScaleX(toolbarScale);
            stageControls.setScaleY(toolbarScale);
            if (stageControls.getLayoutParams() instanceof FrameLayout.LayoutParams params) {
                params.gravity = landscape ? Gravity.TOP | Gravity.END : Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                params.setMargins(landscape ? 0 : dp(20), dp(20), landscape ? dp(18) : 0, 0);
                stageControls.setLayoutParams(params);
            }
        }
        if (exploration != null) {
            View navigation = exploration.navigation();
            resetLayoutTransform(navigation);
            float navigationScale = landscape ? .84f : 1f;
            navigation.setPivotX(landscape ? navigation.getWidth() : navigation.getWidth() / 2f);
            navigation.setPivotY(0);
            navigation.setScaleX(navigationScale);
            navigation.setScaleY(navigationScale);
            exploration.setLandscape(landscape);
            if (navigation.getLayoutParams() instanceof FrameLayout.LayoutParams params) {
                params.gravity = landscape ? Gravity.TOP | Gravity.END : Gravity.TOP | Gravity.START;
                params.setMargins(landscape ? 0 : dp(14), dp(8), dp(14), 0);
                navigation.setLayoutParams(params);
            }
        }
        if (encounter != null) {
            layoutEncounterControls(landscape);
        }
        if (dressingRoom != null) {
            resetLayoutTransform(dressingRoom);
        }
        if (modelLoading != null) {
            resetLayoutTransform(modelLoading);
        }
        layoutCallFooter();
    }

    private void layoutEncounterControls(boolean landscape) {
        resetLayoutTransform(encounter);
        if (!(encounter.getLayoutParams() instanceof FrameLayout.LayoutParams params)) return;
        if (!landscape) {
            params.width = ViewGroup.LayoutParams.MATCH_PARENT;
            params.height = ViewGroup.LayoutParams.MATCH_PARENT;
            params.gravity = Gravity.TOP | Gravity.START;
            params.setMargins(0, 0, 0, 0);
        } else {
            int available = mUnityPlayer.getFrameLayout().getWidth()
                    - mUnityPlayer.getFrameLayout().getPaddingLeft()
                    - mUnityPlayer.getFrameLayout().getPaddingRight();
            if (available <= 0) return;
            params.width = compactPanelWidth(available, 560);
            params.height = ViewGroup.LayoutParams.MATCH_PARENT;
            params.gravity = Gravity.TOP | Gravity.END;
            params.setMargins(0, 0, 0, 0);
        }
        encounter.setLayoutParams(params);
        encounter.requestApplyInsets();
        positionEncounterHistory();
    }

    private int compactPanelWidth(int available, int maximumDp) {
        int half = Math.round(available * .52f);
        int cap = dp(maximumDp);
        int width = Math.min(half, cap);
        return Math.max(Math.min(dp(320), available), Math.min(width, available));
    }

    private void resetLayoutTransform(View view) {
        if (view == null) return;
        view.setPivotX(view.getWidth() / 2f);
        view.setPivotY(view.getHeight() / 2f);
        view.setScaleX(1f);
        view.setScaleY(1f);
        view.setRotation(0f);
    }

    private void pickCallFile() {
        if (closing || callPickerOpen) return;
        callComposer.hideKeyboard();
        var select = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        callPickerOpen = true;
        try { startActivityForResult(select, PICK_CALL_FILE); }
        catch (android.content.ActivityNotFoundException unavailable) {
            callPickerOpen = false;
            updateStatus(getString(R.string.shell_attachment_picker_missing));
        }
    }

    private void applySafeInsets(View overlay) {
        overlay.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                var safe = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                int bottom = view == encounter || view == encounterHistory || view == callOverlay
                        ? Math.max(safe.bottom, insets.getInsets(WindowInsets.Type.ime()).bottom) : safe.bottom;
                view.setPadding(safe.left, safe.top, safe.right, bottom);
            } else {
                int top = insets.getStableInsetTop();
                if (android.os.Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null)
                    top = Math.max(top, insets.getDisplayCutout().getSafeInsetTop());
                view.setPadding(insets.getStableInsetLeft(), top, insets.getStableInsetRight(), insets.getStableInsetBottom());
            }
            if (view == exploration) layoutExplorationStick();
            if (view == exploration || view == encounter || view == callOverlay)
                view.post(this::applyPresentationLayout);
            return insets;
        });
        overlay.requestApplyInsets();
    }

    private void layoutExplorationStick() {
        if (explorationStick == null || exploration.getWidth() == 0) return;
        int width = exploration.getWidth() - exploration.getPaddingLeft() - exploration.getPaddingRight();
        int height = exploration.getHeight() - exploration.getPaddingTop() - exploration.getPaddingBottom();
        var params = (FrameLayout.LayoutParams) explorationStick.getLayoutParams();
        int touchWidth = Math.round(width * .46f);
        int touchHeight = Math.round(height * .40f);
        int left = exploration.getPaddingLeft(), bottom = exploration.getPaddingBottom();
        if (params.width == touchWidth && params.height == touchHeight &&
                params.leftMargin == left && params.bottomMargin == bottom) return;
        params.width = touchWidth;
        params.height = touchHeight;
        params.leftMargin = left;
        params.bottomMargin = bottom;
        explorationStick.setLayoutParams(params);
    }

    private TextView label(String text, int sp) {
        var view = new TextView(overlayContext);
        glass.text(view, sp, Color.WHITE);
        view.setText(text);
        return view;
    }

    private void getOnBackInvokedIfAvailable() {
        if (android.os.Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::navigateBack);
    }

    private Button button(String label, Runnable action) {
        var button = new GlassPress.TextButton(overlayContext);
        button.setText(label);
        button.setMinHeight(AppTheme.touchSize(overlayContext));
        button.setStateListAnimator(null);
        button.setBackgroundTintList(null);
        glass.text(button, 14, Color.WHITE);
        button.setTextColor(Color.WHITE);
        button.setPadding(dp(12), dp(4), dp(12), dp(4));
        styleOverlayButton(button, 0xff324149);
        var slot = new LinearLayout.LayoutParams(-2, -2);
        slot.setMargins(dp(3), 0, dp(3), 0);
        button.setLayoutParams(slot);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private void styleOverlayButton(View face, int tint) {
        var material = glass.controlDrawable(face, tint);
        if (glassButtons) {
            face.setBackground(material);
            GlassPress.attach(face);
        } else {
            face.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40ffffff), material, null));
        }
    }

    private boolean receive(Message message) {
        String json = message.getData().getString("packet");
        if (json == null || closing) return true;
        try {
            var packet = new JSONObject(json);
            String type = packet.optString("type");
            if ("restore".equals(type) && !packet.has("scriptId")) {
                if (dressingRoom != null) dressingRoom.prepareRestore(packet);
                packet.put("savedWardrobeLooks", savedWardrobeLooks());
            }
            if ("encounterUi".equals(type) && encounter != null) {
                if ("Generating".equals(packet.optString("state")))
                    packet.put("text", getString(R.string.encounter_generating));
                sendToUnity(packet);
                encounter.receive(packet);
                encounterHistory.setSession(packet.optString("encounterId"),
                        getIntent().getStringExtra("worldId"), packet.optString("characterId"));
                positionEncounterHistory();
                explorationStick.setEnabled(!stagedBackground && !encounter.active());
                return true;
            }
            if ("encounterHistoryRow".equals(type) && encounterHistory != null) {
                encounterHistory.append(packet.optString("encounterId"), packet.optString("key"), packet.optJSONObject("row"));
                return true;
            }
            if (call) {
                switch (type) {
                    case "closeCall": closePresentation(); return true;
                    case "callState": updateStatus(packet.optString("state")); return true;
                    case "callTranscript":
                        String text = packet.optString("text");
                        View plate = (View) callSubtitle.getParent();
                        int visibility = text.isEmpty() ? View.GONE : View.VISIBLE;
                        if (plate.getVisibility() != visibility) {
                            plate.setVisibility(visibility);
                            if (subtitleBackdrop != null) {
                                if (visibility == View.VISIBLE) subtitleBackdrop.start();
                                else subtitleBackdrop.stop();
                            }
                        }
                        callSubtitle.setText(text);
                        callSubtitle.scrollTo(0, 0);
                        return true;
                    case "callControls":
                        callControls.update(packet.optBoolean("available"), packet.optBoolean("muted"),
                                packet.optBoolean("speaker"));
                        boolean visible = packet.optBoolean("available") && packet.optBoolean("muted");
                        if (visible != (callComposer.getVisibility() == View.VISIBLE)) {
                            if (!visible) callComposer.hideKeyboard();
                            callComposer.setVisibility(visible ? View.VISIBLE : View.GONE);
                            callComposer.setSceneSampling(visible);
                        }
                        return true;
                    case "callDictation":
                        callComposer.dictation(packet.optBoolean("active"), packet.optString("text"));
                        return true;
                }
            }
            sendToUnity(packet);
        } catch (JSONException ignored) { }
        return true;
    }

    private JSONArray savedWardrobeLooks() throws JSONException {
        var looks = new JSONArray();
        var saved = wardrobePreferences.getAll();
        for (var item : saved.entrySet()) {
            if (!item.getKey().startsWith("outfit.") || !(item.getValue() instanceof String outfit)
                    || outfit.isEmpty()) continue;
            String character = item.getKey().substring("outfit.".length());
            looks.put(new JSONObject().put("characterId", character).put("outfitId", outfit)
                    .put("headId", saved.get("head." + character)));
        }
        return looks;
    }

    private void updateStatus(String state) {
        String text;
        switch (state.toLowerCase(java.util.Locale.ROOT)) {
            case "connecting": text = getString(R.string.shell_connecting); break;
            case "listening": text = getString(R.string.shell_call_listening); break;
            case "muted": text = getString(R.string.shell_call_mic_muted); break;
            case "thinking": text = getString(R.string.shell_call_thinking); break;
            case "speaking": text = getString(R.string.shell_call_speaking); break;
            case "dictation": text = getString(R.string.call_input_dictating); break;
            default: text = VoiceCallPage.statusText(this, state);
        }
        status.setText(text);
    }

    public void onUnityPacket(String json) { main.post(() -> {
        try {
            var packet = new JSONObject(json);
            if (packet.optInt("version") != 1) return;
            String type = packet.getString("type");
            if (type.equals("ready")) {
                ready = true;
                sendPresentationLayout();
            }
            var snapshot = packet.optJSONObject("snapshot");
            if (snapshot != null) scene = snapshot.optString("scene", scene);
            if (dressingRoom != null && !closing) dressingRoom.receive(packet);
            if (exploration != null && !closing) receiveExploration(type, packet);
            if (type.equals("ready") && !closing && exploration == null) revealLoadedModel();
            if (type.equals("error") && !ready) revealLoadedModel();
            forwardToHost(packet);
            if (type.equals("closed")) finish();
        } catch (org.json.JSONException ignored) { }
    }); }

    private void forwardToHost(JSONObject packet) {
        if (host == null) return;
        var data = new Bundle();
        data.putString("packet", packet.toString());
        host.send(1, data);
    }

    private void sendPresentationLayout() {
        if (!canRotate || !ready || closing) return;
        try {
            sendToUnity(new JSONObject().put("version", 1).put("type", "presentationLayout")
                    .put("landscape", isLandscape()));
        } catch (JSONException error) {
            throw new IllegalStateException(error);
        }
    }

    private void forwardEncounterControl(JSONObject packet) {
        String type = packet.optString("type");
        if (encounter != null && !encounter.active()
                && ("encounterTalk".equals(type) || "encounterChoose".equals(type) || "encounterAppointment".equals(type))
                && !encounter.isNear()) return;
        try {
            packet.put("worldId", getIntent().getStringExtra("worldId"));
            packet.put("worldRuntimeEpoch", getIntent().getLongExtra("worldRuntimeEpoch", -1));
        } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
        forwardToHost(packet);
    }

    private void positionEncounterHistory() {
        if (encounterHistory == null || encounter == null) return;
        var panel = encounter.replyPanel();
        int height = mUnityPlayer.getFrameLayout().getHeight();
        // In landscape the composer occupies the right side of the scene.
        int reserved = !isLandscape() && encounter.replyPanelVisible() && panel.getHeight() > 0
                ? height - encounter.getTop() - panel.getTop() + dp(8) : dp(98);
        encounterHistory.setReservedBottom(reserved);
    }

    private void revealLoadedModel() {
        if (modelLoading == null) return;
        var layer = modelLoading;
        modelLoading = null;
        if (loadingBack instanceof ViewGroup navigation) {
            for (int index = 0; index < navigation.getChildCount(); index++)
                presentationNavigationRows.remove(navigation.getChildAt(index));
        }
        layer.removeNavigation(loadingBack);
        loadingBack = null;
        loadingOrientationButton = null;
        layer.setClickable(false);
        var frame = mUnityPlayer.getFrameLayout();
        layer.finish(() -> frame.removeView(layer));
    }

    private void send(String type, String key, String value) {
        try {
            var packet = new JSONObject().put("version", 1).put("type", type);
            if (key != null) packet.put(key, value);
            sendToUnity(packet);
        } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }

    private void sendToUnity(JSONObject packet) {
        if (!closing || "close".equals(packet.optString("type")))
            UnityPlayer.UnitySendMessage("B7Presentation", "Receive", packet.toString());
    }

    private void sendExplorationStick(float x, float y, boolean active) {
        try {
            sendToUnity(new JSONObject().put("version", 1).put("type", "exploreStick")
                    .put("moveX", x).put("moveY", y).put("stickActive", active));
        } catch (org.json.JSONException error) { throw new IllegalStateException(error); }
    }

    private void notifyHost(String type) {
        notifyHost(type, "");
    }

    private void notifyHost(String type, String text) {
        var data = new Bundle();
        data.putString("action", type);
        data.putString("text", text);
        if (host != null) host.send(2, data);
    }

    private void leave() {
        if (closing) return;
        if (call) notifyHost("hangup");
        closePresentation();
    }

    private void closePresentation() {
        if (closing) return;
        if (explorationStick != null) explorationStick.release();
        closing = true;
        notifyHost("closing");
        if (ready) send("close", null, null);
        else finish();
    }

    private void leaveBackgroundCall() {
        if (!call || closing || isChangingConfigurations()) return;
        closing = true;
        notifyHost("hangup");
        notifyHost("closing");
        finish();
    }

    @Override protected void onStart() {
        super.onStart();
        if (surfaceBackdrop != null) surfaceBackdrop.start();
        if (navigationBackdrop != null) navigationBackdrop.start();
        if (encounterBackdrop != null) encounterBackdrop.start();
        if (historyBackdrop != null) historyBackdrop.start();
        if (badgeBackdrop != null) badgeBackdrop.start();
        if (subtitleBackdrop != null && subtitleBackdrop.controls.isShown()) subtitleBackdrop.start();
        if (callComposer != null && callComposer.isShown()) callComposer.setSceneSampling(true);
    }

    @Override protected void onResume() {
        super.onResume();
        if (encounterHistory != null && ready) forwardEncounterControl(WorldEncounter.object("version", 1,
                "type", "encounterResume", "encounterId", encounterHistory.sessionId(),
                "receivedRows", encounterHistory.receivedCount()));
    }

    @Override protected void onStop() {
        if (surfaceBackdrop != null) surfaceBackdrop.stop();
        if (navigationBackdrop != null) navigationBackdrop.stop();
        if (encounterBackdrop != null) encounterBackdrop.stop();
        if (historyBackdrop != null) historyBackdrop.stop();
        if (badgeBackdrop != null) badgeBackdrop.stop();
        if (subtitleBackdrop != null) subtitleBackdrop.stop();
        if (callComposer != null) callComposer.setSceneSampling(false);
        if (!callPickerOpen) leaveBackgroundCall();
        super.onStop();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        if (!focused && explorationStick != null) explorationStick.release();
        super.onWindowFocusChanged(focused);
    }

    @Override protected void onDestroy() {
        if (hostBound) unbindService(hostConnection);
        if (call) unregisterReceiver(screenOff);
        super.onDestroy();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (callComposer != null && callComposer.dispatchComposedText(event)) return true;
        if (event.getKeyCode() != KeyEvent.KEYCODE_BACK ||
                (!call && dressingRoom == null && getIntent().getStringExtra("storyScript") == null))
            return super.dispatchKeyEvent(event);
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) navigateBack();
        return true;
    }

    private void navigateBack() {
        if (closing) return;
        if (encounterHistory != null && encounterHistory.dismiss()) return;
        if (encounter != null && encounter.active()) encounter.end();
        else if (exploration != null) leave();
        else if (dressingRoom != null && modelLoading != null) dressingRoom.backFromLoading();
        else if (dressingRoom != null) dressingRoom.back();
        else leave();
    }

    @Override public void onBackPressed() { navigateBack(); }
    @Override public void onUnityPlayerUnloaded() { runOnUiThread(this::leave); }
    @Override public void onUnityPlayerQuitted() { notifyHost("quitting"); }
}
