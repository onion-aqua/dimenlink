package com.campusshowcase.host;

import android.content.Context;
import java.util.LinkedHashMap;
import java.util.Map;

final class AsrVocabularyProvider {
    private static final Map<String, String> GLOBAL = Map.of(
            "次元通讯", "次元通信",
            "Fish audio", "Fish Audio",
            "fish audio", "Fish Audio");
    private static final Map<String, String> ROLE = Map.of(
            "藤田琴茵", "藤田琴音",
            "蕾米艾尔", "蕾米埃尔",
            "古都吹壽子", "古都吹寿子");

    static AsrTextNormalizer from(Context context, String roleId, String roleName, String scene) {
        return new AsrTextNormalizer(rules(roleId, roleName, scene,
                AsrConfig.preferences(context).getString(AsrConfig.ALIASES, "")));
    }

    static Map<String, String> rules(String roleId, String roleName, String scene, String local) {
        var result = new LinkedHashMap<>(GLOBAL);
        ROLE.forEach((alias, word) -> { if (word.equals(roleName)) result.put(alias, word); });
        if (roleName.length() > 1 && !roleName.contains(" ")) {
            for (int i = 1; i < roleName.length(); i++) {
                if (!Character.isLowSurrogate(roleName.charAt(i)))
                    result.put(roleName.substring(0, i) + " " + roleName.substring(i), roleName);
            }
        }
        for (String line : local.split("\\R")) {
            int separator = line.indexOf('=');
            if (separator < 1) continue;
            String alias = line.substring(0, separator).strip();
            String target = line.substring(separator + 1).strip();
            int scopeEnd = alias.indexOf('|');
            if (scopeEnd >= 0) {
                String scope = alias.substring(0, scopeEnd).strip();
                if (scope.isEmpty() || !scope.equals(roleId) && !scope.equals(roleName) && !scope.equals(scene)) continue;
                alias = alias.substring(scopeEnd + 1).strip();
            }
            if (!alias.isEmpty() && !target.isEmpty()) result.put(alias, target);
        }
        return result;
    }
}
