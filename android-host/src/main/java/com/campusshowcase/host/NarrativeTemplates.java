package com.campusshowcase.host;

import android.content.Context;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

final class NarrativeTemplates {
    static final String TRAINING = "joint_training_challenge";
    static final String MISSED = "missed_appointment_followup";
    static final String HELP = "companion_help_thanks";
    static final String MEAL = "shared_meal_followup";
    static final String COOPERATION = "companion_conversation_followup";
    enum Action { ACCEPT, MODIFY, DECLINE, LATER, ENTER, CONTINUE, EXPLAIN }
    record Node(String type, String objective, List<String> actions, List<String> next) {}
    record Template(String id, String type, String title, String premise, Duration expiry, Duration cooldown,
                    int priority, String followupActivity, Map<String, Node> nodes) {}
    record Config(int version, int trainingFacts, Duration trainingWindow, int dailyLimit, Map<String, Template> templates) {}
    private static Config bundled;

    static synchronized Config load(Context context) throws Exception {
        if (bundled == null) bundled = read(LivingWorld.readAsset(context, "narrative-templates-v1.json"));
        return bundled;
    }

    static Config read(JSONObject source) throws Exception {
        var templates = new LinkedHashMap<String, Template>();
        var rows = source.getJSONArray("templates");
        for (int i = 0; i < rows.length(); i++) {
            var row = rows.getJSONObject(i);
            var graph = new LinkedHashMap<String, Node>();
            var nodes = row.getJSONArray("nodes");
            for (int j = 0; j < nodes.length(); j++) {
                var node = nodes.getJSONObject(j);
                List<String> actions = WorldSimulationRules.strings(node.getJSONArray("actions"));
                for (String action : actions) Action.valueOf(action);
                String id = node.getString("id");
                if (graph.putIfAbsent(id, new Node(node.getString("type"), node.getString("objective"), actions,
                        WorldSimulationRules.strings(node.getJSONArray("next")))) != null)
                    throw new IllegalArgumentException("narrative_duplicate_node");
            }
            validateGraph(graph);
            String id = row.getString("id");
            templates.put(id, new Template(id, row.getString("type"), row.getString("title"), row.getString("premise"),
                    Duration.ofHours(row.getInt("expiryHours")), Duration.ofHours(row.getInt("cooldownHours")),
                    row.getInt("priority"), row.optString("followupActivity"), Map.copyOf(graph)));
        }
        return new Config(source.getInt("version"), source.getInt("trainingFacts"),
                Duration.ofHours(source.getInt("trainingWindowHours")), source.getInt("dailyLimit"),
                Map.copyOf(templates));
    }

    static void validateGraph(Map<String, Node> graph) {
        var nodes = List.copyOf(graph.keySet());
        if (nodes.isEmpty() || nodes.size() > 12 || !nodes.get(0).equals("invitation")
                || !nodes.get(nodes.size() - 1).equals("resolution"))
            throw new IllegalArgumentException("narrative_graph_endpoints");
        for (int i = 0; i < nodes.size(); i++) {
            for (String target : graph.get(nodes.get(i)).next()) {
                if (nodes.indexOf(target) <= i) throw new IllegalArgumentException("narrative_graph_edge");
            }
        }
        if (!graph.get("resolution").actions().isEmpty() || !graph.get("resolution").next().isEmpty())
            throw new IllegalArgumentException("narrative_graph_terminal");
    }

    private NarrativeTemplates() {}
}
