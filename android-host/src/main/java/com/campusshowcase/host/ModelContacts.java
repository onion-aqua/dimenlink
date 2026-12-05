package com.campusshowcase.host;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;

final class ModelContacts {
    static final class Person {
        final String id, modelId, name;
        final int portrait;

        Person(String id, String name, int portrait) {
            this(id, id, name, portrait);
        }

        Person(String id, String modelId, String name, int portrait) {
            this.id = id;
            this.modelId = modelId;
            this.name = name;
            this.portrait = portrait;
        }

        boolean hasModel() { return find(modelId) != null; }
    }

    // Chat contacts in B6 catalog order.
    static final List<Person> ALL = Collections.unmodifiableList(Arrays.asList(
            new Person("fktn", "藤田琴音", R.drawable.portrait_fktn),
            new Person("amao", "有村麻央", R.drawable.portrait_amao),
            new Person("atbm", "雨夜燕", R.drawable.portrait_atbm),
            new Person("hmsz", "秦谷美铃", R.drawable.portrait_hmsz),
            new Person("hrnm", "姬崎莉波", R.drawable.portrait_hrnm),
            new Person("hski", "花海咲季", R.drawable.portrait_hski),
            new Person("hume", "花海佑芽", R.drawable.portrait_hume),
            new Person("jsna", "十王星南", R.drawable.portrait_jsna),
            new Person("kcna", "仓本千奈", R.drawable.portrait_kcna),
            new Person("kllj", "葛城莉莉亚", R.drawable.portrait_kllj),
            new Person("nasr", "根绪亚纱里", R.drawable.portrait_nasr),
            new Person("shro", "篠泽广", R.drawable.portrait_shro),
            new Person("ssmk", "紫云清夏", R.drawable.portrait_ssmk),
            new Person("trda", "舞蹈教练", R.drawable.portrait_trda),
            new Person("ttmr", "月村手毬", R.drawable.portrait_ttmr),
            new Person("krnh", "贺阳燐羽", R.drawable.portrait_krnh)
    ));

    // The Robin trial scene uses this Unity model ID for local presentation.
    static final Person ROBIN = new Person("robin-trial-0000", "知更鸟 · Robin", R.drawable.portrait_robin);

    static Person find(String id) {
        for (Person person : ALL) {
            if (person.id.equals(id)) return person;
        }
        return ROBIN.id.equals(id) ? ROBIN : null;
    }

    static Person findByName(String name) {
        if (name == null) return null;
        for (Person person : ALL) if (person.name.equals(name.trim())) return person;
        return ROBIN.name.equals(name.trim()) ? ROBIN : null;
    }

    static String modelIdFor(JSONObject persona) {
        return modelIdFor(persona, "");
    }

    static String modelIdFor(JSONObject persona, String stored) {
        if (persona == null) return "";
        JSONObject extensions = persona.optJSONObject("extensions");
        JSONObject app = extensions == null ? null : extensions.optJSONObject(CharacterCardFile.NAMESPACE);
        if (app != null && (app.has("model_id") || app.has("modelId"))) {
            String explicit = app.optString("model_id", app.optString("modelId", "")).trim();
            if (explicit.isEmpty() || find(explicit) != null) return explicit;
        }
        if (find(stored) != null) return stored;
        Person named = findByName(persona.optString("name"));
        return named == null ? "" : named.modelId;
    }

    static Person instance(String instanceId, String name, String modelId) {
        Person model = find(modelId);
        return model == null
                ? new Person(instanceId, modelId == null ? "" : modelId, name, R.drawable.campus_chat_logo)
                : new Person(instanceId, model.modelId, name, model.portrait);
    }

    static int cover(String id) {
        Person person = find(id);
        if (person == null) return R.drawable.campus_chat_logo;
        switch (person.id) {
            case "fktn": return R.drawable.cover_fktn;
            case "amao": return R.drawable.cover_amao;
            case "atbm": return R.drawable.cover_atbm;
            case "hmsz": return R.drawable.cover_hmsz;
            case "hrnm": return R.drawable.cover_hrnm;
            case "hski": return R.drawable.cover_hski;
            case "hume": return R.drawable.cover_hume;
            case "jsna": return R.drawable.cover_jsna;
            case "kcna": return R.drawable.cover_kcna;
            case "kllj": return R.drawable.cover_kllj;
            case "nasr": return R.drawable.cover_nasr;
            case "shro": return R.drawable.cover_shro;
            case "ssmk": return R.drawable.cover_ssmk;
            case "trda": return R.drawable.cover_trda;
            case "ttmr": return R.drawable.cover_ttmr;
            case "krnh": return R.drawable.cover_krnh;
            case "robin-trial-0000": return R.drawable.cover_robin;
            default: return person.portrait;
        }
    }

    static int cover(Person person) {
        return person == null ? R.drawable.campus_chat_logo : cover(person.modelId);
    }

    private ModelContacts() {}
}
