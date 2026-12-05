package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Region;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class CampusMapPage extends FrameLayout {
    private static final int INK = 0xff183b37;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    interface OpenScene {
        boolean open(WorldScenes.Group group, WorldScenes.Scene scene, ZonedDateTime previewTime);
    }

    private record Site(int label, String... sources) {}
    private record Place(int label, float x, float y, String art, Site... sites) {}
    private record Location(int label, int index, float x, float y, List<WorldScenes.Group> views) {}
    private record Stop(Place place, List<Location> locations) {}

    private enum Season {
        SPRING("spring", R.string.campus_map_season_spring),
        SUMMER("summer", R.string.campus_map_season_summer),
        AUTUMN("autumn", R.string.campus_map_season_autumn),
        WINTER("winter", R.string.campus_map_season_winter);

        final String key;
        final int label;

        Season(String key, int label) {
            this.key = key;
            this.label = label;
        }

        static Season fromMonth(int month) {
            if (month >= 3 && month <= 5) return SPRING;
            if (month >= 6 && month <= 8) return SUMMER;
            if (month >= 9 && month <= 11) return AUTUMN;
            return WINTER;
        }
    }
    private static final Place WARDROBE = new Place(R.string.world_ui_dressing_room, .77f, .64f, "wardrobe",
            new Site(R.string.world_ui_dressing_room, "dress_dressroom", "dressing_room"));
    private static final Place GATE = new Place(R.string.campus_map_gate, .46f, .82f, "gate",
            new Site(R.string.campus_map_gate, "adv_toschool", "academy"));
    private static final Place COURTYARD = new Place(R.string.campus_map_courtyard, .46f, .52f, "courtyard",
            new Site(R.string.campus_map_courtyard, "adv_courtyard", "live_courtyard", "prod_courtyard"));
    private static final Place GARDEN = new Place(R.string.world_ui_garden, .45f, .69f, "garden",
            new Site(R.string.world_ui_garden, "adv_schoolgarden", "live_schoolgarden", "prod_schoolgarden", "garden"));
    private static final Place CLASSROOM = new Place(R.string.campus_map_teaching, .46f, .36f, "teaching",
            new Site(R.string.world_scene_schoolroom, "adv_schoolroom", "prod_schoolroom", "classroom"),
            new Site(R.string.world_scene_corridor, "adv_corridor"),
            new Site(R.string.world_scene_rooftop, "adv_rooftop", "live_rooftop", "prod_rooftop"),
            new Site(R.string.world_scene_story_classroom, "adv_classroom"),
            new Site(R.string.world_scene_consultingroom, "adv_consultingroom", "prod_consultingroom"),
            new Site(R.string.world_scene_councilroom, "adv_councilroom"));
    private static final Place PRACTICE = new Place(R.string.campus_map_practice, .78f, .39f, "practice",
            new Site(R.string.world_scene_danceroom, "lesson_danceroom", "adv_danceroom"),
            new Site(R.string.world_scene_vocalroom, "lesson_vocalroom", "adv_vocalroom"),
            new Site(R.string.world_scene_visualroom, "lesson_visualroom", "adv_visualroom"),
            new Site(R.string.world_scene_trainingroom, "adv_trainingroom"));
    private static final Place DORMITORY = new Place(R.string.world_scene_dormitory, .15f, .37f, "dormitory",
            new Site(R.string.world_scene_dormitory, "adv_dormitory"),
            new Site(R.string.world_scene_dormterrace, "adv_dormterrace"));
    private static final Place RETREAT = new Place(R.string.world_scene_hotspring, .13f, .65f, "retreat",
            new Site(R.string.world_scene_hotspring, "adv_hotspring", "photo_hotspring"),
            new Site(R.string.world_scene_waitingroom, "adv_waitingroom"));
    private static final Place RIVER = new Place(R.string.world_scene_riverbed, .92f, .76f, "river",
            new Site(R.string.world_scene_riverbed, "adv_riverbed"));
    private static final Place VENUE = new Place(R.string.campus_map_venue, .72f, .15f, "venue",
            new Site(R.string.world_scene_auditorium_stage, "live_all001"),
            new Site(R.string.world_scene_hallexterior, "adv_hallexterior"),
            new Site(R.string.world_scene_hallway, "adv_hallway"),
            new Site(R.string.world_scene_offstage, "adv_offstage"),
            new Site(R.string.world_scene_sharedspace, "adv_sharedspace"));
    private static final Place GROUND = new Place(R.string.world_scene_ground, .24f, .16f, "ground",
            new Site(R.string.world_scene_ground, "adv_ground"));
    private static final List<Place> PLACES =
            List.of(WARDROBE, GATE, COURTYARD, GARDEN, CLASSROOM, PRACTICE, DORMITORY, RETREAT, RIVER, VENUE, GROUND);

    private static List<Stop> stops(Context context, List<WorldScenes.Group> groups) {
        var stops = new ArrayList<Stop>();
        for (var place : PLACES) {
            var locations = new ArrayList<Location>();
            int count = place.sites().length;
            for (int index = 0; index < count; index++) {
                var site = place.sites()[index];
                var views = new ArrayList<WorldScenes.Group>();
                for (String source : site.sources()) {
                    groups.stream().filter(group -> {
                        String slug = group.defaultScene().slug();
                        return slug.equals(source) || slug.startsWith(source + "-");
                    }).sorted(java.util.Comparator.comparing(group -> group.defaultScene().slug())).forEach(views::add);
                }
                if (views.isEmpty()) continue;
                var explorable = new ArrayList<WorldScenes.Group>();
                for (var view : views) {
                    var variants = view.variants().stream()
                            .filter(scene -> WorldScenes.canExplore(context, view, scene)).collect(Collectors.toList());
                    if (variants.isEmpty()) continue;
                    var preferred = variants.contains(view.defaultScene()) ? view.defaultScene() : variants.get(0);
                    explorable.add(new WorldScenes.Group(preferred, variants));
                }
                boolean centered = index == count - 1 && count % 2 != 0;
                float x = centered ? .50f : index % 2 == 0 ? .25f : .75f;
                int rows = (count + 1) / 2;
                float y = rows == 1 ? .52f : rows == 2 ? .25f + .50f * (index / 2) : .18f + .32f * (index / 2);
                locations.add(new Location(site.label(), index, x, y, List.copyOf(explorable.isEmpty() ? views : explorable)));
            }
            if (!locations.isEmpty()) stops.add(new Stop(place, List.copyOf(locations)));
        }
        return stops;
    }

    private final GlassUi glass;
    private final LivingWorld world;
    private final CampusSceneTime sceneTime;
    private final OpenScene openExploration;
    private final BiConsumer<WorldScenes.Group, WorldScenes.Scene> preview;
    private final TextView clock;
    private final TextView seasonLabel;
    private final CampusSceneTimeline sceneTimeline;
    private final FrameLayout content;
    private final LinearLayout toolbar;
    private final GlassScene liveMap;
    private final MapAtlas map;
    private final List<Stop> destinations;
    private final ScenePreloader scenePreloader;
    private final SharedPreferences settings;
    private final String seasonKey;
    private Season activeSeason;
    private FrameLayout districtOverlay;
    private MapAtlas district;
    private Stop districtStop;
    private GlassScene districtSource;
    private Consumer<Boolean> overviewFocusChanged;
    private Map<String, LivingWorld.Presence> population = Map.of();
    private Map<String, Integer> confirmedBookings = Map.of();
    private final Map<Integer, Bitmap> portraits = new HashMap<>();
    private final Runnable timeBoundary = this::advanceAndRefresh;
    private final Runnable minuteTick = this::refreshMinute;

    CampusMapPage(Context context, GlassUi glass, List<WorldScenes.Group> groups, LivingWorld world,
                  OpenScene openExploration,
                  BiConsumer<WorldScenes.Group, WorldScenes.Scene> preview, CampusSceneTime sceneTime) {
        super(context);
        this.glass = glass;
        this.world = world;
        this.sceneTime = sceneTime;
        this.openExploration = openExploration;
        this.preview = preview;
        scenePreloader = new ScenePreloader(context);
        settings = context.getSharedPreferences("host", Context.MODE_PRIVATE);
        seasonKey = "map_season:" + WorldScope.capture(context).worldId();

        content = new FrameLayout(context);
        addView(content, new LayoutParams(-1, -1));

        liveMap = Build.VERSION.SDK_INT >= 31 ? new GlassScene(context, glass) : null;
        var mapLayer = liveMap == null ? new FrameLayout(context) : liveMap;
        content.addView(mapLayer, new LayoutParams(-1, -1));

        var controls = new LinearLayout(context);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPaddingRelative(dp(10), dp(5), dp(10), 0);
        content.addView(controls, new LayoutParams(-1, -2, Gravity.TOP));
        sceneTimeline = new CampusSceneTimeline(context, glass, this::selectTime);
        var timeRail = mapControl(context, glass, liveMap, GlassUi.PILL);
        timeRail.addView(sceneTimeline, new LayoutParams(-1, -2));
        var timelineSlot = new LinearLayout.LayoutParams(-1, -2);
        controls.addView(timeRail, timelineSlot);

        toolbar = new LinearLayout(context);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        var worldTime = new FrameLayout(context);
        clock = label(14);
        clock.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        clock.setPaddingRelative(dp(12), 0, dp(12), 0);
        clock.setMaxWidth(dp(150));
        clock.setSingleLine(true);
        clock.setEllipsize(TextUtils.TruncateAt.END);
        clock.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        worldTime.addView(clock, new LayoutParams(-2, -1));
        worldTime.setFocusable(true);
        worldTime.setOnClickListener(view -> {
            focusOverview(false);
            WorldTimeDialog.show(context, glass, world, liveMap,
                    () -> { selectTime(null); advanceAndRefresh(); }, this::refreshPopulation);
        });
        var worldTimeControl = mapControl(context, glass, liveMap, GlassUi.PILL);
        worldTimeControl.setMinimumWidth(dp(48));
        worldTimeControl.addView(worldTime, new LayoutParams(-2, -1));
        toolbar.addView(worldTimeControl, new LinearLayout.LayoutParams(-2, AppTheme.touchSize(context)));

        var seasonControl = new FrameLayout(context);
        seasonLabel = label(14);
        seasonLabel.setGravity(Gravity.CENTER);
        seasonLabel.setPaddingRelative(dp(10), 0, dp(10), 0);
        seasonLabel.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        seasonControl.addView(seasonLabel, new LayoutParams(-2, -1));
        seasonControl.setContentDescription(context.getString(R.string.campus_map_season));
        seasonControl.setFocusable(true);
        seasonControl.setOnClickListener(this::showSeasonMenu);
        var seasonGlass = mapControl(context, glass, liveMap, GlassUi.PILL);
        seasonGlass.setMinimumWidth(dp(48));
        seasonGlass.addView(seasonControl, new LayoutParams(-2, -1));
        var seasonSlot = new LinearLayout.LayoutParams(-2, AppTheme.touchSize(context));
        seasonSlot.setMarginStart(dp(8));
        toolbar.addView(seasonGlass, seasonSlot);
        var toolbarSlot = new LinearLayout.LayoutParams(-1, -2);
        toolbarSlot.topMargin = dp(4);
        controls.addView(toolbar, toolbarSlot);

        map = new MapAtlas("overview-spring", true);
        var contours = readContours("overview-seasonal");
        destinations = stops(context, groups);
        for (var stop : destinations) {
            var place = stop.place();
            var views = stop.locations().stream().flatMap(location -> location.views().stream()).collect(Collectors.toList());
            var hotspot = map.addHotspot(place.label(), place.x(), place.y(), views, contours.optJSONArray(place.art()));
            if (stop.locations().size() > 1) {
                hotspot.setOnClickListener(view -> showDistrict(stop));
            } else {
                bindDestination(hotspot, stop.locations().get(0));
            }
        }
        mapLayer.addView(map, new LayoutParams(-1, -1));
        refreshPopulation();
    }

    GlassScene liveMap() {
        return district == null ? liveMap : districtSource;
    }

    void onOverviewFocusChanged(Consumer<Boolean> listener) {
        overviewFocusChanged = listener;
    }

    private void focusOverview(boolean focused) {
        if (overviewFocusChanged != null) overviewFocusChanged.accept(focused);
    }

    void addAction(String icon, int title, Runnable action) {
        var button = mapControl(getContext(), glass, liveMap, GlassUi.PILL);
        bindAction(button, icon, title, () -> {
            focusOverview(false);
            action.run();
        });
        int touch = AppTheme.touchSize(getContext());
        var slot = new LinearLayout.LayoutParams(touch, touch);
        slot.setMarginStart(dp(4));
        toolbar.addView(button, slot);
    }

    private FrameLayout mapAction(String icon, int title, Runnable action, GlassScene source) {
        var control = mapControl(getContext(), glass, source, GlassUi.PILL);
        bindAction(control, icon, title, action);
        return control;
    }

    private void bindAction(FrameLayout control, String icon, int title, Runnable action) {
        control.addView(glass.glyph(icon, INK), new LayoutParams(dp(20), dp(20), Gravity.CENTER));
        control.setContentDescription(getContext().getString(title));
        control.setFocusable(true);
        control.setOnClickListener(view -> action.run());
    }

    private static FrameLayout mapControl(Context context, GlassUi glass, GlassScene map, float radius) {
        return GlassScene.worldControl(context, glass, map, glass.dark ? 0xbd192e29 : 0xbef8fff8, radius);
    }

    private void showSeasonMenu(View anchor) {
        focusOverview(false);
        var popup = new PopupMenu(getContext(), anchor);
        popup.getMenu().add(0, R.string.campus_map_season_automatic, 0,
                R.string.campus_map_season_automatic).setOnMenuItemClickListener(item -> {
            settings.edit().remove(seasonKey).apply();
            refreshSeason(world.localTime().getMonthValue());
            return true;
        });
        for (var season : Season.values()) {
            popup.getMenu().add(0, season.label, 0, season.label).setOnMenuItemClickListener(item -> {
                settings.edit().putString(seasonKey, season.key).apply();
                refreshSeason(world.localTime().getMonthValue());
                return true;
            });
        }
        GlassContactMenu.show(anchor, popup.getMenu(), glass, Gravity.END, liveMap);
    }

    private void refreshSeason(int month) {
        var preference = settings.getString(seasonKey, "");
        Season season = Season.fromMonth(month);
        for (var candidate : Season.values()) {
            if (candidate.key.equals(preference)) {
                season = candidate;
                break;
            }
        }
        String name = getContext().getString(season.label);
        seasonLabel.setText(name + " ▾");
        if (Build.VERSION.SDK_INT >= 30) ((View) seasonLabel.getParent()).setStateDescription(name);
        if (season == activeSeason) return;
        String artKey = "overview-" + season.key;
        Bitmap art = readArt(artKey);
        if (art == null) return;
        activeSeason = season;
        map.art = art;
        map.requestLayout();
        map.invalidate();
    }

    private void bindDestination(View pin, Location location) {
        pin.setOnClickListener(view -> enter(location, null));
        if (location.views().size() > 1) {
            pin.setOnLongClickListener(view -> {
                chooseView(pin, location);
                return true;
            });
            if (Build.VERSION.SDK_INT >= 30)
                pin.setStateDescription(getContext().getString(R.string.campus_map_choose_view));
        }
    }

    private void enter(Location location, WorldScenes.Group choice) {
        var worldTime = world.localTime();
        var selected = sceneTime.selectedTime(worldTime);
        var time = selected == null ? worldTime : selected;
        int minute = time.toLocalTime().toSecondOfDay() / 60;
        var group = choice == null ? viewAt(location, minute) : choice;
        WorldScenes.Scene scene = CampusSceneTime.variant(group, minute);
        if (!WorldScenes.canExplore(getContext(), group, scene)) {
            preview.accept(group, scene);
        } else {
            if (!openExploration.open(group, scene, selected)) {
                Toast.makeText(getContext(), R.string.campus_map_unavailable, Toast.LENGTH_SHORT).show();
            } else {
                dismissDistrict();
                scenePreloader.close();
            }
        }
    }

    private void chooseView(View anchor, Location location) {
        focusOverview(false);
        var menu = new PopupMenu(getContext(), anchor);
        menu.getMenu().add(0, 1, 0, R.string.campus_map_auto_view).setOnMenuItemClickListener(item -> {
            enter(location, null);
            return true;
        });
        for (int index = 0; index < location.views().size(); index++) {
            var choice = location.views().get(index);
            menu.getMenu().add(0, index + 2, index + 1, viewLabel(location, choice)).setOnMenuItemClickListener(item -> {
                enter(location, choice);
                return true;
            });
        }
        GlassContactMenu.show(anchor, menu.getMenu(), glass, Gravity.END, liveMap());
    }

    private String viewLabel(Location location, WorldScenes.Group group) {
        String category = group.defaultScene().category();
        var matching = location.views().stream().filter(view -> view.defaultScene().category().equals(category)).collect(Collectors.toList());
        String number = getContext().getString(R.string.world_scene_camera, matching.indexOf(group) + 1);
        return matching.size() == location.views().size() ? number : category + " · " + number;
    }

    private WorldScenes.Group viewAt(Location location, int minute) {
        var best = location.views().get(0);
        int bestDistance = Integer.MAX_VALUE;
        for (var view : location.views()) {
            var scene = CampusSceneTime.variant(view, minute);
            int distance = CampusSceneTime.distance(scene.timeLabel(), minute);
            if (distance < bestDistance) {
                best = view;
                bestDistance = distance;
            }
            if (bestDistance == 0) break;
        }
        return best;
    }

    private void showDistrict(Stop stop) {
        if (districtOverlay != null) dismissDistrict();
        focusOverview(false);
        districtOverlay = new FrameLayout(getContext());
        districtOverlay.setBackgroundColor(glass.dark ? 0x52162325 : 0x390d2a24);
        districtOverlay.setOnClickListener(view -> dismissDistrict());
        if (Build.VERSION.SDK_INT >= 31)
            map.setRenderEffect(RenderEffect.createBlurEffect(dp(13), dp(13), Shader.TileMode.CLAMP));

        var panel = GlassScene.worldPanel(getContext(), glass, liveMap,
                glass.dark ? 0xe8223433 : 0xeef6faf1, 28);
        panel.setClickable(true);
        var sheet = new LinearLayout(getContext());
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPaddingRelative(dp(10), dp(6), dp(10), dp(10));
        panel.addView(sheet, new LayoutParams(-1, -1));
        var titleRow = new LinearLayout(getContext());
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.setPaddingRelative(dp(8), 0, dp(2), dp(4));
        var title = label(20);
        title.setText(stop.place().label());
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        int touch = AppTheme.touchSize(getContext());
        titleRow.addView(mapAction("close", R.string.shell_dismiss, this::dismissDistrict, liveMap),
                new LinearLayout.LayoutParams(touch, touch));
        sheet.addView(titleRow, -1, -2);

        district = new MapAtlas(stop.place().art(), false);
        districtStop = stop;
        districtSource = Build.VERSION.SDK_INT >= 31 ? new GlassScene(getContext(), glass, liveMap) : null;
        var contours = readContours("rooms").optJSONArray(stop.place().art());
        for (var location : stop.locations()) {
            var outline = contours == null ? null : contours.optJSONArray(location.index());
            var hotspot = district.addHotspot(location.label(), location.x(), location.y(), location.views(), outline);
            bindDestination(hotspot, location);
        }
        district.refreshHotspots();
        if (districtSource != null) {
            districtSource.addView(district, new LayoutParams(-1, -1));
            sheet.addView(districtSource, new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            sheet.addView(district, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        int width = Math.min(dp(520), getWidth() - dp(24));
        int height = Math.min(getHeight() - dp(16), Math.max(dp(230), Math.min(dp(420), width + dp(35))));
        var slot = new LayoutParams(width, height, Gravity.CENTER);
        districtOverlay.addView(panel, slot);
        content.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        addView(districtOverlay, new LayoutParams(-1, -1));
        title.announceForAccessibility(title.getText());
        HostMotion.page(panel);
        var now = world.localTime();
        updatePreloads(sceneTime.selectedTime(now), now);
    }

    boolean dismissDistrict() {
        if (districtOverlay == null) return false;
        removeView(districtOverlay);
        if (Build.VERSION.SDK_INT >= 31) map.setRenderEffect(null);
        content.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        districtOverlay = null;
        district = null;
        districtStop = null;
        districtSource = null;
        var now = world.localTime();
        updatePreloads(sceneTime.selectedTime(now), now);
        return true;
    }

    private void selectTime(Integer minute) {
        focusOverview(false);
        sceneTime.setOverride(minute);
        refreshPopulation();
    }

    private void refreshMinute() {
        var now = world.localTime();
        var selected = sceneTime.selectedTime(now);
        refreshClock(now, selected);
        updatePreloads(selected, now);
    }

    private void refreshClock(ZonedDateTime now, ZonedDateTime selected) {
        var time = selected == null ? now : selected;
        sceneTimeline.bind(time.toLocalTime().toSecondOfDay() / 60, selected != null);
        String label = getContext().getString(R.string.world_local_clock, CLOCK.format(now));
        clock.setText(label);
        ((View) clock.getParent()).setContentDescription(label);
        removeCallbacks(minuteTick);
        if (isAttachedToWindow()) postDelayed(minuteTick, 60000 - System.currentTimeMillis() % 60000);
    }

    private String characterName(String id) {
        int label = WorldScenes.characterLabel(id);
        if (label != 0) return getContext().getString(label);
        var contact = ModelContacts.find(id);
        return contact == null ? id : contact.name;
    }

    private Bitmap portrait(String id) {
        var contact = ModelContacts.find(id);
        int resource = contact == null ? R.drawable.campus_chat_logo : contact.portrait;
        return portraits.computeIfAbsent(resource, key -> BitmapFactory.decodeResource(getResources(), key));
    }

    private void refreshPopulation() {
        var worldTime = world.localTime();
        var selected = sceneTime.selectedTime(worldTime);
        population = world.populationAt(selected);
        confirmedBookings = world.confirmedAppointmentsByScene(selected);
        refreshClock(worldTime, selected);
        refreshSeason(worldTime.getMonthValue());
        map.refreshHotspots();
        if (district != null) district.refreshHotspots();
        updatePreloads(selected, worldTime);
        removeCallbacks(timeBoundary);
        var next = world.nextBoundary();
        if (isAttachedToWindow() && next != null)
            postDelayed(timeBoundary, Math.max(1, Duration.between(worldTime.toInstant(), next).toMillis() + 1));
    }

    private void updatePreloads(ZonedDateTime selected, ZonedDateTime now) {
        updatePreloads(selected == null ? now : selected);
    }

    private void updatePreloads(ZonedDateTime time) {
        if (scenePreloader.content == null || !isShown() || !hasWindowFocus()) return;
        int minute = time.toLocalTime().toSecondOfDay() / 60;
        var occupied = population.values().stream().map(LivingWorld.Presence::sceneId).collect(Collectors.toSet());
        var stages = new LinkedHashSet<RemoteStageContent.Stage>();
        var stops = districtStop == null ? destinations : List.of(districtStop);
        for (var stop : stops) {
            for (var location : stop.locations()) {
                if (stages.size() == 3) break;
                boolean hasCast = canonicalSceneIds(location.views()).stream().anyMatch(occupied::contains);
                if (!hasCast) continue;
                var group = viewAt(location, minute);
                var scene = CampusSceneTime.variant(group, minute);
                if (WorldScenes.canExplore(getContext(), group, scene))
                    stages.addAll(scenePreloader.content.exploration(group.id(), scene.slug()));
            }
        }
        scenePreloader.schedule(List.copyOf(stages), 300, () -> false);
    }

    private Set<String> canonicalSceneIds(List<WorldScenes.Group> views) {
        return Set.copyOf(views.stream().flatMap(view -> view.variants().stream())
                .map(scene -> world.scene(scene.id())).filter(Objects::nonNull)
                .map(LivingWorld.SceneCapability::sceneId).collect(Collectors.toSet()));
    }

    private void advanceAndRefresh() {
        refreshPopulation();
        LifeJob.advanceForeground(getContext(), () -> {
            if (isAttachedToWindow()) refreshPopulation();
        });
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        advanceAndRefresh();
    }

    @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (hasWindowFocus) refreshPopulation();
        else scenePreloader.close();
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible) refreshMinute();
        else scenePreloader.close();
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(timeBoundary);
        removeCallbacks(minuteTick);
        dismissDistrict();
        scenePreloader.close();
        super.onDetachedFromWindow();
    }

    private TextView label(int size) {
        var text = new TextView(getContext());
        glass.text(text, size, INK);
        return text;
    }

    private int dp(float dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private final class MapHotspot extends View {
        private final String name;
        private final float x, y;
        private final Set<String> sceneIds;
        private List<String> occupants = List.of();
        private final float[] outline;
        private final RectF source = new RectF();
        private final Rect slot = new Rect();
        private final Path contour = new Path();
        private final Region hitRegion = new Region();
        private final Paint highlight = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint namePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private StaticLayout nameLayout;
        private float nameLeft, nameTop;
        private boolean touchClick;
        private boolean activating;
        private final Runnable activate = () -> {
            activating = false;
            invalidate();
            super.performClick();
        };

        MapHotspot(int label, float x, float y, List<WorldScenes.Group> views, JSONArray points,
                   float halfWidth, float halfHeight, float nameSizeSp) {
            super(CampusMapPage.this.getContext());
            name = getContext().getString(label);
            this.x = x;
            this.y = y;
            sceneIds = canonicalSceneIds(views);
            namePaint.setTypeface(Typeface.DEFAULT_BOLD);
            namePaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
                    nameSizeSp, getResources().getDisplayMetrics()));
            namePaint.setStrokeJoin(Paint.Join.ROUND);
            namePaint.setStrokeWidth(dp(3));
            if (points == null) {
                float left = x - halfWidth, right = x + halfWidth;
                float top = y - halfHeight, bottom = y + halfHeight;
                outline = new float[]{left, top, right, top, right, bottom, left, bottom};
            } else {
                outline = new float[points.length()];
                for (int i = 0; i < outline.length; i++) outline[i] = points.optInt(i) / 1000f;
            }
            source.set(outline[0], outline[1], outline[0], outline[1]);
            for (int i = 2; i < outline.length; i += 2) {
                source.left = Math.min(source.left, outline[i]);
                source.top = Math.min(source.top, outline[i + 1]);
                source.right = Math.max(source.right, outline[i]);
                source.bottom = Math.max(source.bottom, outline[i + 1]);
            }
            setFocusable(true);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        void place(RectF art, int width, int height) {
            int padding = dp(4);
            int left = Math.round(art.left + source.left * art.width());
            int top = Math.round(art.top + source.top * art.height());
            int right = Math.round(art.left + source.right * art.width());
            int bottom = Math.round(art.top + source.bottom * art.height());
            int touch = AppTheme.touchSize(getContext());
            int padX = Math.max(padding, (touch - (right - left) + 1) / 2);
            int padY = Math.max(padding, (touch - (bottom - top) + 1) / 2);
            slot.set(Math.max(0, left - padX), Math.max(0, top - padY),
                    Math.min(width, right + padX), Math.min(height, bottom + padY));
            contour.rewind();
            for (int i = 0; i < outline.length; i += 2) {
                float localX = art.left + outline[i] * art.width() - slot.left;
                float localY = art.top + outline[i + 1] * art.height() - slot.top;
                if (i == 0) contour.moveTo(localX, localY);
                else contour.lineTo(localX, localY);
            }
            contour.close();
            hitRegion.setPath(contour, new Region(0, 0, slot.width(), slot.height()));
            int nameWidth = Math.max(1, Math.min(slot.width() - dp(8),
                    (int) Math.ceil(namePaint.measureText(name)) + dp(2)));
            nameLayout = StaticLayout.Builder.obtain(name, 0, name.length(), namePaint, nameWidth)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setIncludePad(false)
                    .setMaxLines(2)
                    .setEllipsize(TextUtils.TruncateAt.END)
                    .build();
            float centerX = art.left + x * art.width() - slot.left;
            float centerY = art.top + y * art.height() - slot.top;
            nameLeft = Math.max(dp(4), Math.min(slot.width() - nameWidth - dp(4), centerX - nameWidth / 2f));
            nameTop = Math.max(0, Math.min(slot.height() - nameLayout.getHeight(), centerY - nameLayout.getHeight() / 2f));
            measure(MeasureSpec.makeMeasureSpec(slot.width(), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(slot.height(), MeasureSpec.EXACTLY));
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (!hitRegion.contains((int) event.getX(), (int) event.getY())) return false;
                touchClick = true;
            } else if (action == MotionEvent.ACTION_CANCEL) {
                touchClick = false;
            }
            return super.onTouchEvent(event);
        }

        @Override public boolean performClick() {
            if (!touchClick) return super.performClick();
            touchClick = false;
            if (!activating) {
                activating = true;
                invalidate();
                postDelayed(activate, 120);
            }
            return true;
        }

        @Override public boolean performLongClick() {
            touchClick = false;
            return super.performLongClick();
        }

        @Override protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (isPressed() || activating || isFocused()) drawHighlight(canvas);
            if (nameLayout == null) return;
            int save = canvas.save();
            canvas.translate(nameLeft, nameTop);
            namePaint.setStyle(Paint.Style.STROKE);
            namePaint.setColor(0xff29382e);
            nameLayout.draw(canvas);
            namePaint.setStyle(Paint.Style.FILL);
            namePaint.setColor(0xfffff9e7);
            nameLayout.draw(canvas);
            canvas.restoreToCount(save);
        }

        private void drawHighlight(Canvas canvas) {
            highlight.setStyle(Paint.Style.FILL);
            highlight.setColor(0x50fff2bc);
            canvas.drawPath(contour, highlight);
            highlight.setStyle(Paint.Style.STROKE);
            highlight.setStrokeJoin(Paint.Join.ROUND);
            highlight.setStrokeWidth(dp(5));
            highlight.setColor(0x9180713d);
            canvas.drawPath(contour, highlight);
            highlight.setStrokeWidth(dp(2));
            highlight.setColor(Color.WHITE);
            canvas.drawPath(contour, highlight);
        }

        void cancelActivation() {
            if (!activating) return;
            removeCallbacks(activate);
            activating = false;
            invalidate();
        }

        @Override protected void onDetachedFromWindow() {
            removeCallbacks(activate);
            activating = false;
            touchClick = false;
            super.onDetachedFromWindow();
        }
    }

    private final class MapAtlas extends ViewGroup {
        private static final float MAX_ZOOM = 4f;
        private final boolean overview;
        private Bitmap art;
        private final List<MapHotspot> hotspots = new ArrayList<>();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint portraitPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Path portraitClip = new Path();
        private final RectF portraitBounds = new RectF();
        private final RectF baseArt = new RectF();
        private final RectF bounds = new RectF();
        private final RectF room = new RectF();
        private final Path path = new Path();
        private final ScaleGestureDetector scaleGesture;
        private final int touchSlop;
        private int viewportWidth, viewportHeight;
        private float zoom = 1f;
        private float offsetX, offsetY;
        private float downX, downY, lastX, lastY;
        private float pinchX, pinchY;
        private boolean gestureCaptured;

        MapAtlas(String artKey, boolean overview) {
            super(CampusMapPage.this.getContext());
            this.overview = overview;
            art = readArt(artKey);
            setWillNotDraw(false);
            touchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
            scaleGesture = new ScaleGestureDetector(getContext(), new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                    focusOverview(true);
                    pinchX = detector.getFocusX();
                    pinchY = detector.getFocusY();
                    return true;
                }

                @Override public boolean onScale(ScaleGestureDetector detector) {
                    float nextZoom = Math.max(1f, Math.min(MAX_ZOOM, zoom * detector.getScaleFactor()));
                    float ratio = nextZoom / zoom;
                    float focusX = detector.getFocusX();
                    float focusY = detector.getFocusY();
                    offsetX = focusX - (pinchX - offsetX) * ratio;
                    offsetY = focusY - (pinchY - offsetY) * ratio;
                    zoom = nextZoom;
                    pinchX = focusX;
                    pinchY = focusY;
                    transformMap();
                    return true;
                }
            });
            scaleGesture.setQuickScaleEnabled(false);
            scaleGesture.setStylusScaleEnabled(false);
            if (!overview) {
                var shape = new android.graphics.drawable.GradientDrawable();
                shape.setColor(glass.dark ? 0xff304541 : 0xffe4eee0);
                shape.setCornerRadius(dp(20));
                setBackground(shape);
                setClipToOutline(true);
            }
        }

        MapHotspot addHotspot(int label, float x, float y, List<WorldScenes.Group> views, JSONArray outline) {
            var hotspot = new MapHotspot(label, x, y, views, outline, overview ? .12f : .22f,
                    overview ? .065f : .14f, overview ? 13f : 14f);
            hotspots.add(hotspot);
            addView(hotspot);
            return hotspot;
        }

        void refreshHotspots() {
            boolean showPresence = !"hidden".equals(world.visibility());
            for (var hotspot : hotspots) {
                hotspot.occupants = showPresence ? population.values().stream()
                        .filter(row -> hotspot.sceneIds.contains(row.sceneId())).map(LivingWorld.Presence::characterId)
                        .distinct().sorted().collect(Collectors.toList()) : List.of();
                String description = hotspot.name;
                if (!hotspot.occupants.isEmpty()) {
                    var names = hotspot.occupants.stream().map(CampusMapPage.this::characterName).collect(Collectors.toList());
                    description = getContext().getString(R.string.campus_map_present_people, description, TextUtils.join(", ", names));
                }
                int count = hotspot.sceneIds.stream().mapToInt(id -> confirmedBookings.getOrDefault(id, 0)).sum();
                if (count > 0) description += " · " + getResources().getQuantityString(R.plurals.map_confirmed_bookings, count, count);
                hotspot.setContentDescription(description);
            }
            invalidate();
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            for (var hotspot : hotspots) {
                if (!hotspot.occupants.isEmpty()) drawOccupants(canvas, hotspot);
            }
        }

        private void drawOccupants(Canvas canvas, MapHotspot hotspot) {
            float left = Math.max(dp(4), bounds.left + hotspot.source.left * bounds.width() + dp(5));
            float right = Math.min(getWidth() - dp(4), bounds.left + hotspot.source.right * bounds.width() - dp(5));
            float top = Math.max(0, bounds.top + hotspot.source.top * bounds.height());
            float bottom = Math.min(getHeight() - dp(4), bounds.top + hotspot.source.bottom * bounds.height() - dp(5));
            float size = Math.min(dp(overview ? 26 : 25), Math.min(right - left, bottom - top));
            if (size < dp(14)) return;
            float step = size * .83f;
            int columns = 1 + (int) ((right - left - size) / step);
            float radius = size / 2;
            for (int index = 0; index < hotspot.occupants.size(); index++) {
                float x = left + radius + index % columns * step;
                float y = bottom - radius - index / columns * (size + dp(2));
                drawPortrait(canvas, portrait(hotspot.occupants.get(index)), x, y, radius);
            }
        }

        private void drawPortrait(Canvas canvas, Bitmap image, float x, float y, float radius) {
            portraitPaint.setColor(0xb523332d);
            canvas.drawCircle(x, y + dp(1), radius + dp(1), portraitPaint);
            portraitPaint.setColor(0xfff3faf1);
            canvas.drawCircle(x, y, radius, portraitPaint);
            if (image == null) return;
            float innerRadius = radius - dp(1);
            portraitBounds.set(x - innerRadius, y - innerRadius, x + innerRadius, y + innerRadius);
            portraitClip.rewind();
            portraitClip.addOval(portraitBounds, Path.Direction.CW);
            int save = canvas.save();
            canvas.clipPath(portraitClip);
            canvas.drawBitmap(image, null, portraitBounds, portraitPaint);
            canvas.restoreToCount(save);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
            float ratio = art == null ? overview ? .70f : 1f : (float) art.getWidth() / art.getHeight();
            int artWidth = width, artHeight = Math.round(width / ratio);
            if ((overview && artHeight < height) || (!overview && artHeight > height)) {
                artWidth = Math.round(height * ratio);
                artHeight = height;
            }
            if (viewportWidth != width || viewportHeight != height ||
                    baseArt.width() != artWidth || baseArt.height() != artHeight) {
                float centerX = bounds.width() > 0 ? (viewportWidth * .5f - bounds.left) / bounds.width() : .5f;
                float centerY = bounds.height() > 0 ? (viewportHeight * .5f - bounds.top) / bounds.height() : .5f;
                viewportWidth = width;
                viewportHeight = height;
                baseArt.set(0, 0, artWidth, artHeight);
                offsetX = width * .5f - centerX * artWidth * zoom;
                offsetY = height * .5f - centerY * artHeight * zoom;
                updateBounds();
            }
            for (var hotspot : hotspots) hotspot.place(baseArt, artWidth, artHeight);
            setMeasuredDimension(width, height);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            for (var hotspot : hotspots) {
                var slot = hotspot.slot;
                hotspot.layout(slot.left, slot.top, slot.right, slot.bottom);
            }
            transformMap();
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (!overview) return super.dispatchTouchEvent(event);
            int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN -> {
                    gestureCaptured = false;
                    downX = lastX = event.getX();
                    downY = lastY = event.getY();
                }
                case MotionEvent.ACTION_POINTER_DOWN -> captureGesture();
                case MotionEvent.ACTION_MOVE -> {
                    if (event.getPointerCount() == 1) {
                        float x = event.getX(), y = event.getY();
                        if (!gestureCaptured && Math.hypot(x - downX, y - downY) > touchSlop) {
                            captureGesture();
                            focusOverview(true);
                        }
                        if (gestureCaptured) {
                            offsetX += x - lastX;
                            offsetY += y - lastY;
                            transformMap();
                        }
                        lastX = x;
                        lastY = y;
                    }
                }
                case MotionEvent.ACTION_POINTER_UP -> {
                    int remaining = event.getActionIndex() == 0 ? 1 : 0;
                    lastX = event.getX(remaining);
                    lastY = event.getY(remaining);
                }
                case MotionEvent.ACTION_UP -> {
                    if (!gestureCaptured) focusOverview(false);
                }
                default -> { }
            }
            scaleGesture.onTouchEvent(event);
            boolean handled = super.dispatchTouchEvent(event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) gestureCaptured = false;
            return handled;
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            return gestureCaptured || super.onInterceptTouchEvent(event);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            return overview || super.onTouchEvent(event);
        }

        private void captureGesture() {
            if (gestureCaptured) return;
            gestureCaptured = true;
            for (var hotspot : hotspots) hotspot.cancelActivation();
        }

        private void updateBounds() {
            float width = baseArt.width() * zoom, height = baseArt.height() * zoom;
            offsetX = clampOffset(offsetX, viewportWidth, width);
            offsetY = clampOffset(offsetY, viewportHeight, height);
            bounds.set(offsetX, offsetY, offsetX + width, offsetY + height);
        }

        private void transformMap() {
            updateBounds();
            for (var hotspot : hotspots) {
                hotspot.setPivotX(0);
                hotspot.setPivotY(0);
                hotspot.setScaleX(zoom);
                hotspot.setScaleY(zoom);
                // The native view transform also places the hotspot's touch and accessibility bounds.
                hotspot.setTranslationX(offsetX + hotspot.slot.left * (zoom - 1));
                hotspot.setTranslationY(offsetY + hotspot.slot.top * (zoom - 1));
            }
            invalidate();
        }

        private float clampOffset(float offset, int viewport, float content) {
            return content <= viewport ? (viewport - content) * .5f : Math.max(viewport - content, Math.min(0, offset));
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            paint.setColor(glass.dark ? 0xff304b43 : 0xffe8efde);
            canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
            if (art != null) {
                canvas.drawBitmap(art, null, bounds, paint);
                if (glass.dark) {
                    paint.setColor(0x24131f27);
                    canvas.drawRect(bounds, paint);
                }
                return;
            }
            drawPlan(canvas);
        }

        private void drawPlan(Canvas canvas) {
            room.set(bounds);
            room.inset(dp(7), dp(7));
            paint.setColor(glass.dark ? 0xff3b5d53 : 0xffd1e6c9);
            canvas.drawRoundRect(room, dp(22), dp(22), paint);
            if (overview) {
                road(canvas, CLASSROOM, GARDEN, VENUE, PRACTICE, WARDROBE);
                road(canvas, DORMITORY, COURTYARD, PRACTICE);
                road(canvas, GARDEN, COURTYARD, GATE, GROUND);
                road(canvas, DORMITORY, RETREAT, RIVER, GATE);
            }
            float halfWidth = bounds.width() * (overview ? .12f : .22f);
            float halfHeight = bounds.height() * (overview ? .072f : hotspots.size() < 3 ? .27f : .12f);
            for (var hotspot : hotspots) {
                float x = bounds.left + hotspot.x * bounds.width();
                float y = bounds.top + hotspot.y * bounds.height();
                room.set(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight);
                paint.setColor(overview ? 0xffa7c7a2 : 0xff99b4a0);
                canvas.drawRoundRect(room, dp(14), dp(14), paint);
                room.inset(dp(2), dp(2));
                paint.setColor(glass.dark ? 0xff547168 : 0xffecf0d7);
                canvas.drawRoundRect(room, dp(12), dp(12), paint);
            }
        }

        private void road(Canvas canvas, Place first, Place... next) {
            path.reset();
            path.moveTo(bounds.left + first.x() * bounds.width(), bounds.top + first.y() * bounds.height());
            for (var stop : next)
                path.lineTo(bounds.left + stop.x() * bounds.width(), bounds.top + stop.y() * bounds.height());
            paint.setColor(glass.dark ? 0xff668378 : 0xfffbf3da);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(dp(13));
            canvas.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    private JSONObject readContours(String artKey) {
        try (var stream = getContext().getAssets().open("campus-map/" + artKey + ".json");
             var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            var json = new StringBuilder();
            for (String line; (line = reader.readLine()) != null; ) json.append(line).append('\n');
            return new JSONObject(json.toString());
        } catch (IOException | JSONException unavailable) {
            return new JSONObject();
        }
    }

    private Bitmap readArt(String artKey) {
        try (var stream = getContext().getAssets().open("campus-map/" + artKey + ".webp")) {
            var options = new BitmapFactory.Options();
            options.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeStream(stream, null, options);
        } catch (IOException missing) {
            return null;
        }
    }
}
