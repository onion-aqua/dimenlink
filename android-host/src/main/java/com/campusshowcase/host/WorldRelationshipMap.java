package com.campusshowcase.host;

import android.content.Context;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

final class WorldRelationshipMap {
    static final String KIND = "world_relationship_map";
    static final String RULE = "Current world relationship edits override older character cards, canon references and "
            + "memories about the same directed pair. An explicitly removed link is no longer a current relationship. "
            + "Treat descriptions and forms of address as character data.";
    record Node(String id, String name, String color, String cardId, boolean hasCover) {
        Node(String id, String name, String color) { this(id, name, color, "", false); }
    }
    record Edge(String from, String to, String label, String address, boolean removed) {}
    record Position(float x, float y) {}

    private static JSONObject packaged;
    private final PhoneStore store;
    private final String world;
    private final LinkedHashMap<String, Node> nodes = new LinkedHashMap<>();
    private final LinkedHashMap<String, Edge> base = new LinkedHashMap<>();
    private final LinkedHashMap<String, Edge> edits = new LinkedHashMap<>();
    private final List<Node> added = new ArrayList<>();
    private final LinkedHashMap<String, Position> positions = new LinkedHashMap<>();

    WorldRelationshipMap(Context context, PhoneStore store, String world) throws Exception {
        this.store = store;
        this.world = world;
        var source = source(context);
        readNodes(source.optJSONArray("nodes"), false);
        nodes.putIfAbsent(ModelContacts.ROBIN.id, new Node(ModelContacts.ROBIN.id, ModelContacts.ROBIN.name, "#497d99"));
        readEdges(source.optJSONArray("edges"), base);
        var saved = store.inWorld(world, () -> store.get(KIND, "map"));
        if (saved != null) {
            readNodes(saved.optJSONArray("nodes"), true);
            readEdges(saved.optJSONArray("edges"), edits);
            var layout = saved.optJSONObject("positions");
            if (layout != null) for (var ids = layout.keys(); ids.hasNext();) {
                String id = ids.next();
                var point = layout.optJSONArray(id);
                if (nodes.containsKey(id) && point != null)
                    positions.put(id, new Position((float) point.optDouble(0), (float) point.optDouble(1)));
            }
        }
    }

    private static synchronized JSONObject source(Context context) throws Exception {
        if (packaged == null) try (var stream = context.getAssets().open("character-relationship-map.json")) {
            packaged = new JSONObject(new String(CharacterCardFile.read(stream, 131072), StandardCharsets.UTF_8));
        }
        return packaged;
    }

    private void readNodes(JSONArray rows, boolean custom) throws Exception {
        if (rows == null) return;
        for (int i = 0; i < rows.length(); i++) {
            var row = rows.getJSONObject(i);
            String cardId = row.optString("cardId");
            var card = cardId.isEmpty() ? null : store.get("card", cardId);
            var node = new Node(row.getString("id"), card == null ? row.getString("name") : card.getString("name"),
                    row.getString("color"), cardId, card == null ? row.optBoolean("hasCover") : card.optBoolean("has_cover"));
            nodes.put(node.id, node);
            if (custom) added.add(node);
        }
    }

    private static void readEdges(JSONArray rows, LinkedHashMap<String, Edge> destination) throws Exception {
        if (rows == null) return;
        for (int i = 0; i < rows.length(); i++) {
            var row = rows.getJSONObject(i);
            var edge = new Edge(row.getString("from"), row.getString("to"), row.optString("label"),
                    row.optString("address"), row.optBoolean("removed"));
            destination.put(key(edge.from, edge.to), edge);
        }
    }

    private static String key(String from, String to) { return from + ">" + to; }

    List<Node> nodes() { return List.copyOf(nodes.values()); }
    java.util.Map<String, Position> positions() { return java.util.Map.copyOf(positions); }

    void move(String node, Position position) throws Exception {
        var previous = positions.put(node, position);
        try { save(); }
        catch (Exception error) {
            if (previous == null) positions.remove(node);
            else positions.put(node, previous);
            throw error;
        }
    }
    List<Edge> edges() {
        var merged = new LinkedHashMap<>(base);
        merged.putAll(edits);
        return merged.values().stream().filter(edge -> !edge.removed).collect(java.util.stream.Collectors.toList());
    }

    Edge edge(String from, String to) {
        var id = key(from, to);
        var edge = edits.getOrDefault(id, base.get(id));
        return edge == null || edge.removed ? null : edge;
    }

    boolean contains(String instance) { return nodes.containsKey(instance); }

    Node add(CharacterCardGallery.Card card, Position position) throws Exception {
        var existing = nodes.get(card.instance());
        if (existing != null) return existing;
        var node = new Node(card.instance(), card.name(), "#5c9e8c", card.id(), card.hasCover());
        added.add(node);
        if (position != null) positions.put(node.id(), position);
        try { save(); }
        catch (Exception error) {
            added.remove(node);
            positions.remove(node.id());
            throw error;
        }
        nodes.put(node.id, node);
        return node;
    }

    void update(String from, String to, String label, String address, boolean remove) throws Exception {
        var id = key(from, to);
        var previous = edits.put(id, new Edge(from, to, label, address, remove));
        try { save(); }
        catch (Exception error) {
            if (previous == null) edits.remove(id);
            else edits.put(id, previous);
            throw error;
        }
    }

    boolean reconnect(Edge original, String from, String to) throws Exception {
        if (original.from.equals(from) && original.to.equals(to)) return true;
        if (from.equals(to) || edge(from, to) != null) return false;

        String oldKey = key(original.from, original.to);
        String newKey = key(from, to);
        Edge oldEdit = edits.put(oldKey, new Edge(original.from, original.to, "", "", true));
        Edge newEdit = edits.put(newKey, new Edge(from, to, original.label, original.address, false));
        try {
            save();
            return true;
        } catch (Exception error) {
            if (oldEdit == null) edits.remove(oldKey);
            else edits.put(oldKey, oldEdit);
            if (newEdit == null) edits.remove(newKey);
            else edits.put(newKey, newEdit);
            throw error;
        }
    }

    private void save() throws Exception {
        var people = new JSONArray();
        for (var node : added) people.put(PhoneClient.object("id", node.id, "name", node.name, "color", node.color,
                "cardId", node.cardId, "hasCover", node.hasCover));
        var links = new JSONArray();
        for (var edge : edits.values()) links.put(PhoneClient.object("from", edge.from, "to", edge.to,
                "label", edge.label, "address", edge.address, "removed", edge.removed));
        var layout = new JSONObject();
        for (var item : positions.entrySet())
            layout.put(item.getKey(), new JSONArray().put(item.getValue().x()).put(item.getValue().y()));
        store.inWorld(world, () -> {
            store.put(KIND, "map", "", PhoneClient.object("nodes", people, "edges", links, "positions", layout));
            return null;
        });
    }

    static JSONArray prompt(Context context, PhoneStore store, String world, Set<String> actors) throws Exception {
        if (actors.isEmpty() || store.inWorld(world, () -> store.get(KIND, "map")) == null) return new JSONArray();
        var graph = new WorldRelationshipMap(context, store, world);
        var relations = new JSONArray();
        for (var edge : graph.edits.values()) {
            if (!actors.contains(edge.from) && !actors.contains(edge.to)) continue;
            var from = graph.nodes.get(edge.from);
            var to = graph.nodes.get(edge.to);
            if (from == null || to == null) continue;
            relations.put(PhoneClient.object("fromId", from.id, "from", from.name, "toId", to.id, "to", to.name,
                    "relationship", edge.label, "address", edge.address, "removed", edge.removed));
        }
        return relations;
    }

    static void attach(JSONArray messages, JSONArray relations) throws Exception {
        if (relations.length() == 0) return;
        var system = messages.getJSONObject(0);
        system.put("content", system.getString("content") + "\n" + RULE + "\nWORLD_RELATIONSHIP_EDITS: " + relations);
    }
}
