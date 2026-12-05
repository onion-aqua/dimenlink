package com.campusshowcase.host;

import android.content.Context;
import android.util.Log;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class WorldScenes {
    private static final String CATALOG = "world-scenes/catalog.json";
    private static RuntimeAssets runtimeAssets;
    private static final Pattern SLUG = Pattern.compile(
            "([a-z]+)_([a-z]+)([0-9]*)(?:-([0-9]{2})(?:-([0-9]{2}))?)?(?:-([a-z]+))?");
    private static final Pattern TIME_SUFFIX = Pattern.compile("-(morning|noon|evening|night)$");
    private static final List<Integer> TIME_ORDER = List.of(R.string.world_scene_time_morning,
            R.string.world_scene_time_daytime, R.string.world_scene_time_evening, R.string.world_scene_time_night);

    record Scene(String id, String slug, String category, String title, String detail, String location, String cover,
                 int timeLabel) {}

    record Group(Scene defaultScene, List<Scene> variants) {
        String id() { return defaultScene.id(); }
    }

    private record BuiltIn(String id, int title, int cover) {}
    private record RuntimeAssets(Map<String, String> scenes, Map<String, String> backgrounds) {}

    private static final List<BuiltIn> BUILT_INS = List.of(
            new BuiltIn("dressing_room", R.string.world_ui_dressing_room, R.drawable.world_dressing_room),
            new BuiltIn("academy", R.string.world_ui_academy, R.drawable.world_academy),
            new BuiltIn("classroom", R.string.world_ui_classroom, R.drawable.world_classroom),
            new BuiltIn("garden", R.string.world_ui_garden, R.drawable.world_garden));

    private WorldScenes() {}

    static boolean canExplore(Context context, Group group, Scene scene) {
        if ("dressing_room".equals(group.id())) return "dressing_room".equals(scene.id());
        return !runtimeSceneId(context, scene).isEmpty();
    }

    static String runtimeSceneId(Context context, Scene scene) {
        return runtimeAssets(context).scenes().getOrDefault("env_3d_" + scene.slug(), "");
    }

    static String runtimeBackgroundId(Context context, Scene scene) {
        return runtimeAssets(context).backgrounds().getOrDefault("env_3d_" + scene.slug(), "");
    }

    static String registeredBackground(Context context, String id) {
        return runtimeAssets(context).backgrounds().containsValue(id) ? id : "";
    }

    static String closestBackground(Context context, List<Scene> variants, String period) {
        int wanted = TIME_ORDER.indexOf(timeLabel(period));
        int bestDistance = TIME_ORDER.size() + 1;
        String best = "";
        for (Scene scene : variants) {
            int actual = TIME_ORDER.indexOf(scene.timeLabel());
            int distance = actual < 0 ? TIME_ORDER.size() : Math.abs(actual - wanted);
            if (distance >= bestDistance) continue;
            String id = runtimeBackgroundId(context, scene);
            if (id.isEmpty()) continue;
            if (distance == 0) return id;
            bestDistance = distance;
            best = id;
        }
        return best;
    }

    private static synchronized RuntimeAssets runtimeAssets(Context context) {
        if (runtimeAssets != null) return runtimeAssets;
        var scenes = new LinkedHashMap<String, String>();
        var backgrounds = new LinkedHashMap<String, String>();
        try {
            var registry = LivingWorld.readAsset(context, StoryPackageStore.REGISTRY_ASSET);
            for (var ids = registry.keys(); ids.hasNext();) {
                String id = ids.next();
                var entry = registry.getJSONObject(id);
                switch (entry.optString("type")) {
                    case "scene" -> scenes.put(entry.getString("sourceAssetId"), id);
                    case "background" -> backgrounds.put(entry.getString("sourceAssetId"), id);
                }
            }
        } catch (IOException | JSONException error) {
            Log.w("CampusWorld", "Unable to load campus scene assets", error);
        }
        runtimeAssets = new RuntimeAssets(Map.copyOf(scenes), Map.copyOf(backgrounds));
        return runtimeAssets;
    }

    static List<Group> read(Context context) {
        try (var reader = new InputStreamReader(context.getAssets().open(CATALOG), StandardCharsets.UTF_8)) {
            var json = new StringBuilder();
            char[] buffer = new char[4096];
            for (int count; (count = reader.read(buffer)) != -1; ) json.append(buffer, 0, count);
            var array = new JSONArray(json.toString());
            var rows = new ArrayList<JSONObject>(array.length());
            for (int index = 0; index < array.length(); index++) rows.add(array.getJSONObject(index));
            rows.sort(Comparator.comparingInt(WorldScenes::priority)
                    .thenComparing(row -> row.optString("category"))
                    .thenComparing(row -> row.optString("slug")));
            var grouped = new LinkedHashMap<String, List<Scene>>();
            for (var row : rows) {
                Scene scene = scene(context, row);
                String key = TIME_SUFFIX.matcher(scene.slug()).replaceFirst("");
                grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(scene);
            }
            var groups = new ArrayList<Group>(grouped.size());
            for (var variants : grouped.values()) {
                Scene cover = variants.get(0);
                variants.sort(Comparator.comparingInt(scene -> TIME_ORDER.indexOf(scene.timeLabel())));
                groups.add(new Group(cover, List.copyOf(variants)));
            }
            return List.copyOf(groups);
        } catch (IOException | JSONException error) {
            Log.w("CampusWorld", "Unable to read bundled world scenes", error);
            var groups = new ArrayList<Group>(BUILT_INS.size());
            for (var entry : BUILT_INS) {
                var scene = new Scene(entry.id(), entry.id(), "", context.getString(entry.title()), "", "", null, 0);
                groups.add(new Group(scene, List.of(scene)));
            }
            return List.copyOf(groups);
        }
    }

    static int legacyCover(String id) {
        var entry = builtIn(id);
        return entry == null ? 0 : entry.cover();
    }

    private static int priority(JSONObject row) {
        int featured = row.optInt("featured");
        return featured > 0 ? featured : Integer.MAX_VALUE;
    }

    private static Scene scene(Context context, JSONObject row) throws JSONException {
        String id = row.getString("id");
        String slug = row.getString("slug");
        var match = SLUG.matcher(slug);
        boolean knownSlug = match.matches();
        String group = knownSlug ? match.group(1) : row.optString("category");
        String location = knownSlug ? match.group(2) : slug;
        String number = knownSlug ? match.group(3) : "";
        String period = knownSlug ? match.group(6) : null;
        String category = category(context, group);
        var detail = new StringJoiner(" · ");
        if (!category.isEmpty()) detail.add(category);
        int time = timeLabel(period == null ? row.optString("time") : period);
        if (time != 0) detail.add(context.getString(time));
        if (knownSlug) {
            int variant = ordinal(match.group(4));
            int camera = ordinal(match.group(5));
            if (variant > 1) detail.add(context.getString(R.string.world_scene_variant, variant));
            if (camera > 1) detail.add(context.getString(R.string.world_scene_camera, camera));
        }

        int locationName = locationLabel(group, row.optString("location"), number);
        if (locationName == 0) locationName = locationLabel(group, location, number);
        String localizedLocation = locationName == 0 ? readable(location) : context.getString(locationName);
        var builtIn = builtIn(id);
        String title;
        if (builtIn != null) title = context.getString(builtIn.title());
        else {
            if (locationName == 0) {
                String supplied = row.optString("title");
                title = supplied.isEmpty() || supplied.equals(slug) ? localizedLocation : supplied;
            } else title = localizedLocation;

            if (!number.isEmpty()) {
                int stage = Integer.parseInt(number);
                int format = characterLabel(location) == 0 ? R.string.world_scene_number : R.string.world_scene_character_stage;
                title = context.getString(format, title, stage);
            }
        }
        String cover = row.optString("cover", "");
        return new Scene(id, slug, category, title, detail.toString(), localizedLocation,
                cover.isEmpty() ? null : cover, time);
    }

    private static BuiltIn builtIn(String id) {
        for (var entry : BUILT_INS) if (entry.id().equals(id)) return entry;
        return null;
    }

    private static int ordinal(String part) {
        return part == null ? 0 : Integer.parseInt(part) + 1;
    }

    private static String readable(String token) {
        String words = token.replace('_', ' ').replace('-', ' ');
        if (words.isEmpty()) return "";
        return words.substring(0, 1).toUpperCase(Locale.ROOT) + words.substring(1);
    }

    private static String category(Context context, String group) {
        int label = switch (group) {
            case "adv", "剧情" -> R.string.world_scene_category_adv;
            case "angya", "行脚" -> R.string.world_scene_category_angya;
            case "dress", "更衣室" -> R.string.world_ui_dressing_room;
            case "gasha", "招募" -> R.string.world_scene_category_gasha;
            case "home", "主页" -> R.string.world_scene_category_home;
            case "lesson", "课程" -> R.string.world_scene_category_lesson;
            case "live", "Live 舞台" -> R.string.world_scene_category_live;
            case "photo", "摄影" -> R.string.world_scene_category_photo;
            case "prod", "养成" -> R.string.world_scene_category_prod;
            case "tour", "巡演" -> R.string.world_scene_category_tour;
            default -> 0;
        };
        return label == 0 ? readable(group) : context.getString(label);
    }

    private static int timeLabel(String time) {
        return switch (time) {
            case "morning", "清晨" -> R.string.world_scene_time_morning;
            case "noon", "白天" -> R.string.world_scene_time_daytime;
            case "evening", "黄昏" -> R.string.world_scene_time_evening;
            case "night", "夜间" -> R.string.world_scene_time_night;
            default -> 0;
        };
    }

    private static int locationLabel(String group, String location, String number) {
        int character = characterLabel(location);
        if (character != 0) return character;
        return switch (location) {
            case "all" -> switch (group) {
                case "live" -> "001".equals(number) ? R.string.world_scene_auditorium_stage : R.string.world_scene_stage;
                case "gasha" -> R.string.world_scene_recruitment_stage;
                default -> R.string.world_scene_story_setting;
            };
            case "audition" -> R.string.world_scene_audition;
            case "ceremony" -> R.string.world_scene_ceremony;
            case "classroom" -> switch (group) {
                case "adv" -> R.string.world_scene_story_classroom;
                case "home" -> R.string.world_scene_clubroom;
                default -> R.string.world_ui_classroom;
            };
            case "clb" -> R.string.world_scene_travel_stage;
            case "consultingroom" -> R.string.world_scene_consultingroom;
            case "corridor" -> R.string.world_scene_corridor;
            case "councilroom" -> R.string.world_scene_councilroom;
            case "courtyard" -> R.string.world_scene_courtyard;
            case "danceroom" -> R.string.world_scene_danceroom;
            case "dormitory" -> R.string.world_scene_dormitory;
            case "dormterrace" -> R.string.world_scene_dormterrace;
            case "dressroom", "dressing_room" -> R.string.world_ui_dressing_room;
            case "garden" -> R.string.world_ui_garden;
            case "ground" -> R.string.world_scene_ground;
            case "hallexterior" -> R.string.world_scene_hallexterior;
            case "hallway" -> R.string.world_scene_hallway;
            case "hatsuboshi" -> R.string.world_scene_hatsuboshi;
            case "hifstage" -> R.string.world_scene_hifstage;
            case "hotspring" -> R.string.world_scene_hotspring;
            case "nagoya" -> R.string.world_scene_nagoya;
            case "offstage" -> R.string.world_scene_offstage;
            case "osaka" -> R.string.world_scene_osaka;
            case "photobooth" -> R.string.world_scene_photobooth;
            case "riverbed" -> R.string.world_scene_riverbed;
            case "rooftop" -> R.string.world_scene_rooftop;
            case "schoolgarden" -> R.string.world_scene_schoolgarden;
            case "schoolroom" -> R.string.world_scene_schoolroom;
            case "seats" -> R.string.world_scene_seats;
            case "sharedspace" -> R.string.world_scene_sharedspace;
            case "shibuya" -> R.string.world_scene_shibuya;
            case "studio" -> "photo".equals(group) ? R.string.world_scene_photo_studio : R.string.world_scene_studio;
            case "toschool" -> R.string.world_scene_toschool;
            case "toschoolop" -> R.string.world_scene_toschoolop;
            case "trainingroom" -> R.string.world_scene_trainingroom;
            case "unit", "unitstage" -> R.string.world_scene_unitstage;
            case "visualroom" -> R.string.world_scene_visualroom;
            case "vocalroom" -> R.string.world_scene_vocalroom;
            case "waitingroom" -> R.string.world_scene_waitingroom;
            default -> 0;
        };
    }

    static int characterLabel(String id) {
        return switch (id) {
            case "amao" -> R.string.world_scene_character_amao;
            case "atbm" -> R.string.world_scene_character_atbm;
            case "fktn" -> R.string.world_scene_character_fktn;
            case "hmsz" -> R.string.world_scene_character_hmsz;
            case "hrnm" -> R.string.world_scene_character_hrnm;
            case "hski" -> R.string.world_scene_character_hski;
            case "hume" -> R.string.world_scene_character_hume;
            case "jsna" -> R.string.world_scene_character_jsna;
            case "kcna" -> R.string.world_scene_character_kcna;
            case "kllj" -> R.string.world_scene_character_kllj;
            case "nasr" -> R.string.world_scene_character_nasr;
            case "shro" -> R.string.world_scene_character_shro;
            case "ssmk" -> R.string.world_scene_character_ssmk;
            case "trda" -> R.string.encounter_coach;
            case "ttmr" -> R.string.world_scene_character_ttmr;
            default -> 0;
        };
    }
}
