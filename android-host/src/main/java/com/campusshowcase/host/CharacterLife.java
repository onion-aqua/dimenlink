package com.campusshowcase.host;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.json.JSONObject;

final class CharacterLife {
    static final String ACTION_CHANGED = "com.dimenlink.agent.LIFE_MESSAGE";
    static final String ACTION_OPEN = "com.dimenlink.agent.OPEN_LIFE_MESSAGE";
    static final String EXECUTION = "life_execution";
    static final String WORLD_CONTACT_ENABLED = "livingWorldProactiveContactEnabled";
    static final String EVENT_DURABILITY_ENABLED = "worldEventDurabilityEnabled";
    static final String NO_CONTACT_ENABLED = "longTimeNoContactEnabled";

    final SharedPreferences settings;
    final SharedPreferences host;
    private final Context context;
    private final HashMap<String, List<LifeSchedule.Rule>> catalog = new HashMap<>();
    private final JSONObject noContactHours;

    CharacterLife(Context context) {
        this.context = context;
        settings = context.getSharedPreferences("character_life", Context.MODE_PRIVATE);
        host = context.getSharedPreferences("host", Context.MODE_PRIVATE);
        try (var source = new BufferedReader(new InputStreamReader(
                context.getAssets().open("character_life.json"), StandardCharsets.UTF_8))) {
            var text = new StringBuilder();
            for (String line; (line = source.readLine()) != null;) text.append(line);
            var catalogJson = new JSONObject(text.toString());
            noContactHours = catalogJson.getJSONObject("no_contact_hours");
            var entries = catalogJson.getJSONObject("characters");
            var ids = entries.keys();
            while (ids.hasNext()) {
                String id = ids.next();
                var rules = new ArrayList<LifeSchedule.Rule>();
                var rows = entries.getJSONArray(id);
                for (int i = 0; i < rows.length(); i++) rules.add(LifeSchedule.Rule.from(rows.getJSONObject(i)));
                catalog.put(id, List.copyOf(rules));
            }
        } catch (Exception error) {
            throw new IllegalStateException("Invalid bundled character schedules", error);
        }
    }

    boolean phoneMode() {
        return phoneMode(host);
    }

    private static boolean phoneMode(SharedPreferences host) {
        return host.getBoolean("phone_mode", host.getString("scope", "").isEmpty());
    }

    static boolean backgroundContactEnabled(Context context) {
        return phoneMode(WorldScope.settings(context))
                && context.getSharedPreferences("character_life", Context.MODE_PRIVATE).getBoolean("enabled", false);
    }

    boolean enabled() { return settings.getBoolean("enabled", false); }
    boolean worldContactEnabled() { return host.getBoolean(WORLD_CONTACT_ENABLED, false); }
    boolean eventDurabilityEnabled() { return host.getBoolean(EVENT_DURABILITY_ENABLED, true); }
    boolean noContactEnabled() { return host.getBoolean(NO_CONTACT_ENABLED, false); }
    int noContactHours(String id) { return noContactHours.optInt(id, noContactHours.optInt("default", 96)); }
    boolean allows(String id) { return enabled() && phoneMode() && roleEnabled(id); }
    boolean roleEnabled(String id) { return settings.getBoolean("role:" + id, true); }
    int daily() { return settings.getInt("daily", 3); }
    int gap() { return settings.getInt("gap", 240); }
    int roleDaily(String id) { return settings.getInt("daily:" + id, 1); }
    int roleGap(String id) { return settings.getInt("gap:" + id, 360); }
    LocalTime quietStart() { return LocalTime.parse(settings.getString("quiet_start", "23:00")); }
    LocalTime quietEnd() { return LocalTime.parse(settings.getString("quiet_end", "07:00")); }
    boolean quiet(Instant now) {
        return LifeSchedule.quiet(now.atZone(ZoneId.systemDefault()).toLocalTime(), quietStart(), quietEnd());
    }

    String savedZone(String id) { return settings.getString("zone:" + id, ""); }
    ZoneId zone(String id) {
        String zone = savedZone(id);
        return zone.isEmpty() ? ZoneId.systemDefault() : ZoneId.of(zone);
    }

    List<LifeSchedule.Rule> rules(String id, String branch) {
        return rules(id, branch, LivingWorld.worldSaveId(host));
    }

    List<LifeSchedule.Rule> rules(String id, String branch, String world) {
        var rules = new ArrayList<>(catalog.getOrDefault(id, List.of()));
        String nicknameBirthday = UserProfile.load(context).birthday;
        if (!nicknameBirthday.isEmpty()) {
            try { rules.add(special("user-birthday", MonthDay.from(LocalDate.parse(nicknameBirthday)), "用户生日", .8)); }
            catch (java.time.DateTimeException ignored) { }
        }
        rules.add(special("valentine", MonthDay.of(2, 14), "情人节", .25));
        rules.add(special("christmas", MonthDay.of(12, 25), "圣诞节", .35));
        String custom = customEvent(world, branch, "");
        if (!custom.isEmpty()) {
            try {
                var event = new JSONObject(custom);
                if (!branch.isEmpty() && branch.equals(event.optString("branch")))
                    rules.add(LifeSchedule.Rule.from(event));
            }
            catch (Exception error) { android.util.Log.w("CharacterLife", "Invalid saved event", error); }
        }
        return rules;
    }

    String customEvent(String world, String branch, String fallback) {
        String key = eventKey(world, branch);
        if (settings.contains(key) || !world.equals(PhoneStore.legacyWorld(host)))
            return settings.getString(key, fallback);
        return settings.getString("event:" + branch, fallback);
    }

    void saveCustomEvent(String world, String branch, JSONObject event) {
        var edit = settings.edit();
        if (event == null) edit.remove(eventKey(world, branch));
        else edit.putString(eventKey(world, branch), event.toString());
        if (world.equals(PhoneStore.legacyWorld(host))) edit.remove("event:" + branch);
        edit.apply();
    }

    private static String eventKey(String world, String branch) { return "event:world:" + world + ":" + branch; }

    private static LifeSchedule.Rule special(String id, MonthDay date, String activity, double probability) {
        return new LifeSchedule.Rule(id, LifeSchedule.Repeat.YEARLY, List.of(), date, null,
                LocalTime.of(10, 0), LocalTime.of(22, 0), activity, true, probability, "CANON_INFERRED",
                "现实日历事件，角色是否庆祝取决于其设定和会话关系。", 1);
    }

    static String preferredRoom(SharedPreferences host, String id) {
        return preferredRoom(host, id, LivingWorld.worldSaveId(host));
    }

    static String preferredRoom(SharedPreferences host, String id, String world) {
        String room = PhoneStore.roomKey(world, id);
        if (host.contains(room) || !world.equals(PhoneStore.legacyWorld(host))) return host.getString(room, "");
        return host.getString(PhoneClient.SCOPE + ":room:" + id,
                id.equals(host.getString(PhoneClient.SCOPE + ":character", ""))
                        ? host.getString(PhoneClient.SCOPE + ":branch", "") : "");
    }
}
