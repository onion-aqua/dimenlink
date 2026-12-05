package com.campusshowcase.host;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONObject;

final class GroupChats {
    static final int NAME_LIMIT = 40;
    static final int REMARK_LIMIT = 40;
    static final int ANNOUNCEMENT_LIMIT = 1200;
    static final int RULES_LIMIT = 1200;
    static final int MESSAGE_LIMIT = 4000;
    private static final int HISTORY_LIMIT = 50;
    private static final int CONTEXT_LIMIT = 24;
    private static final String GROUP = "group_chat";
    private static final String MESSAGE = "group_message";
    private static final String PASS = "[[PASS]]";

    record Group(String id, String title, List<String> members, String rules, int replyLimit,
                 boolean respectSchedule, long updatedAt, String preview, String remark, String announcement,
                 String avatar) {
        String displayTitle() { return remark.isBlank() ? title : remark; }
    }

    record Message(String id, String sender, String text, long createdAt,
                   String attachmentName, String mime, String localKey, long duration, ChatTimeline.Quote quote) {
        Message(String id, String sender, String text, long createdAt, String attachmentName, String mime, String localKey) {
            this(id, sender, text, createdAt, attachmentName, mime, localKey, 0, null);
        }

        Message(String id, String sender, String text) {
            this(id, sender, text, System.currentTimeMillis(), "", "", "");
        }

        String kind() {
            if (attachmentName.isEmpty() && localKey.isEmpty()) return "text";
            if (mime.startsWith("image/")) return "image";
            if (mime.startsWith("video/")) return "video";
            if (duration > 0) return "voice";
            if (mime.startsWith("audio/")) return "audio";
            return "file";
        }

        static Message read(JSONObject row) throws Exception {
            return new Message(row.getString("id"), row.getString("sender"), row.getString("text"),
                    row.optLong("created_at"), row.optString("attachment_name"), row.optString("mime"), row.optString("local_key"),
                    row.optLong("duration"), ChatTimeline.Quote.read(row.optJSONObject("quote")));
        }

        JSONObject json() throws Exception {
            var row = PhoneClient.object("id", id, "sender", sender, "text", text, "created_at", createdAt);
            if (!localKey.isEmpty()) row.put("attachment_name", attachmentName).put("mime", mime).put("local_key", localKey);
            if (duration > 0) row.put("duration", duration);
            if (quote != null) row.put("quote", PhoneClient.object("author", quote.author(), "text", quote.text(),
                    "messageId", quote.messageId()));
            return row;
        }
    }
    record Progress(String sender, String partial) {}
    enum Outcome { NONE, QUIET, FAILED }

    private record GroupKey(WorldScope scope, String id) {}

    private static final class Round {
        final GroupKey key;
        final Group group;
        final Message input;
        final String anchor;
        final AgentHttp.Control control = new AgentHttp.Control();
        volatile Progress progress = new Progress("", "");

        Round(GroupKey key, Group group, Message input, String anchor) {
            this.key = key;
            this.group = group;
            this.input = input;
            this.anchor = anchor;
        }
    }

    private final Context context;
    private final PhoneStore store;
    private final PhoneProviders providers;
    private final PhoneCards cards;
    private final CharacterLife life;
    private final java.util.concurrent.ExecutorService worker = Executors.newFixedThreadPool(2);
    private final Map<GroupKey, Round> active = new ConcurrentHashMap<>();
    private final Map<GroupKey, Outcome> outcomes = new ConcurrentHashMap<>();
    private final Map<GroupKey, Consumer<Boolean>> listeners = new ConcurrentHashMap<>();
    private final Set<GroupKey> updates = ConcurrentHashMap.newKeySet();
    private final Handler main = new Handler(Looper.getMainLooper());

    GroupChats(Context context, PhoneStore store, PhoneProviders providers, PhoneCards cards, CharacterLife life) {
        this.context = context;
        this.store = store;
        this.providers = providers;
        this.cards = cards;
        this.life = life;
    }

    List<Group> groups() throws Exception {
        var groups = new ArrayList<Group>();
        JSONArray rows = store.list(GROUP, null);
        for (int i = 0; i < rows.length(); i++) groups.add(read(rows.getJSONObject(i)));
        groups.sort(Comparator.comparingLong(Group::updatedAt).reversed());
        return groups;
    }

    Group group(String id) throws Exception {
        JSONObject item = store.get(GROUP, id);
        return item == null ? null : read(item);
    }

    Group save(String id, String title, List<String> selected, String rules, int replyLimit,
               boolean respectSchedule) throws Exception {
        var members = members(selected);
        if (title.isBlank()) throw new IllegalArgumentException();
        return store.transaction(() -> {
            Group previous = group(id);
            if (previous == null && !id.isEmpty()) throw new IllegalArgumentException("Unknown group");
            String groupId = previous == null ? UUID.randomUUID().toString() : previous.id();
            Group next = new Group(groupId, limit(title.strip(), NAME_LIMIT), members,
                    limit(rules.strip(), RULES_LIMIT), Math.max(1, Math.min(3, replyLimit)), respectSchedule,
                    System.currentTimeMillis(), previous == null ? "" : previous.preview(),
                    previous == null ? "" : previous.remark(), previous == null ? "" : previous.announcement(),
                    previous == null ? "" : previous.avatar());
            put(next);
            return next;
        });
    }

    Group updateInfo(String id, String title, String remark, String announcement, List<String> selected) throws Exception {
        var members = members(selected);
        if (title.isBlank()) throw new IllegalArgumentException();
        return store.transaction(() -> {
            Group current = group(id);
            if (current == null) throw new IllegalArgumentException("Unknown group");
            var updated = new Group(id, limit(title.strip(), NAME_LIMIT), members, current.rules(), current.replyLimit(),
                    current.respectSchedule(), current.updatedAt(), current.preview(), limit(remark.strip(), REMARK_LIMIT),
                    limit(announcement.strip(), ANNOUNCEMENT_LIMIT), current.avatar());
            put(updated);
            return updated;
        });
    }

    Group setAvatar(String id, String path) throws Exception {
        return store.transaction(() -> {
            Group current = group(id);
            if (current == null) throw new IllegalArgumentException("Unknown group");
            var updated = new Group(id, current.title(), current.members(), current.rules(), current.replyLimit(),
                    current.respectSchedule(), current.updatedAt(), current.preview(), current.remark(),
                    current.announcement(), path);
            put(updated);
            return updated;
        });
    }

    private static List<String> members(List<String> selected) {
        var unique = new LinkedHashSet<String>();
        for (String member : selected) if (ModelContacts.find(member) != null) unique.add(member);
        if (unique.size() < 2) throw new IllegalArgumentException();
        return List.copyOf(unique);
    }

    private void put(Group group) throws Exception {
        store.put(GROUP, group.id(), "", PhoneClient.object("id", group.id(), "title", group.title(),
                "members", new JSONArray(group.members()), "rules", group.rules(), "reply_limit", group.replyLimit(),
                "respect_schedule", group.respectSchedule(), "updated_at", group.updatedAt(), "preview", group.preview(),
                "remark", group.remark(), "announcement", group.announcement(), "avatar", group.avatar()));
    }

    private static Group read(JSONObject item) throws Exception {
        var members = new ArrayList<String>();
        var stored = item.getJSONArray("members");
        for (int i = 0; i < stored.length(); i++) members.add(stored.getString(i));
        return new Group(item.getString("id"), item.getString("title"), List.copyOf(members),
                item.optString("rules"), item.optInt("reply_limit", 2), item.optBoolean("respect_schedule", true),
                item.optLong("updated_at"), item.optString("preview"), item.optString("remark"), item.optString("announcement"),
                item.optString("avatar"));
    }

    List<Message> messages(String group) throws Exception { return messages(group, HISTORY_LIMIT); }

    private List<Message> messages(String group, int count) throws Exception {
        var messages = new ArrayList<Message>();
        JSONArray stored = store.recent(MESSAGE, group, count);
        for (int i = 0; i < stored.length(); i++) {
            messages.add(Message.read(stored.getJSONObject(i)));
        }
        return List.copyOf(messages);
    }

    List<Message> history(String groupId) throws Exception {
        var messages = new ArrayList<Message>();
        try (var rows = store.getReadableDatabase().rawQuery("SELECT data FROM world_records "
                + "WHERE world_id=? AND kind=? AND owner=? ORDER BY rowid DESC", new String[]{store.world(), MESSAGE, groupId})) {
            while (rows.moveToNext()) messages.add(Message.read(new JSONObject(rows.getString(0))));
        }
        return messages;
    }

    List<Message> messagesAround(String groupId, String messageId) throws Exception {
        String world = store.world();
        String scope = "world_id=? AND kind=? AND owner=?";
        String query = "WITH anchor AS (SELECT rowid FROM world_records WHERE " + scope + " AND id=?) "
                + "SELECT data FROM (SELECT * FROM (SELECT rowid AS position,data FROM world_records WHERE " + scope
                + " AND rowid <= (SELECT rowid FROM anchor) ORDER BY rowid DESC LIMIT 26) UNION ALL "
                + "SELECT * FROM (SELECT rowid AS position,data FROM world_records WHERE " + scope
                + " AND rowid > (SELECT rowid FROM anchor) ORDER BY rowid LIMIT 25)) ORDER BY position";
        String[] values = {world, MESSAGE, groupId, messageId, world, MESSAGE, groupId, world, MESSAGE, groupId};
        var messages = new ArrayList<Message>();
        try (var rows = store.getReadableDatabase().rawQuery(query, values)) {
            while (rows.moveToNext()) messages.add(Message.read(new JSONObject(rows.getString(0))));
        }
        return messages;
    }

    private void append(String groupId, Message message) throws Exception {
        store.transaction(() -> {
            Group current = group(groupId);
            store.put(MESSAGE, message.id(), groupId, message.json());
            put(new Group(current.id(), current.title(), current.members(), current.rules(), current.replyLimit(),
                    current.respectSchedule(), System.currentTimeMillis(), limit(message.text(), 160),
                    current.remark(), current.announcement(), current.avatar()));
            return null;
        });
    }

    boolean send(Group group, String text) throws Exception {
        return send(group, text, null);
    }

    boolean send(Group group, String text, ChatTimeline.Quote quote) throws Exception {
        text = limit(text.strip(), MESSAGE_LIMIT);
        if (text.isEmpty()) return false;
        return send(group, new Message(UUID.randomUUID().toString(), "", text, System.currentTimeMillis(),
                "", "", "", 0, quote));
    }

    boolean sendAttachment(Group group, ChatAttachments.Item item) throws Exception {
        return sendAttachment(group, item, "", null);
    }

    boolean sendAttachment(Group group, ChatAttachments.Item item, String text, ChatTimeline.Quote quote) throws Exception {
        String caption = text.isBlank() ? item.name() : limit(text.strip(), MESSAGE_LIMIT);
        var message = new Message(UUID.randomUUID().toString(), "", caption, System.currentTimeMillis(),
                item.name(), item.mime(), item.id(), 0, quote);
        return send(group, message);
    }

    boolean sendVoice(Group group, String text, String path, long duration, ChatTimeline.Quote quote) throws Exception {
        var file = new java.io.File(path);
        return send(group, new Message(UUID.randomUUID().toString(), "", limit(text.strip(), MESSAGE_LIMIT),
                System.currentTimeMillis(), file.getName(), "audio/wav", file.getName(), duration, quote));
    }

    boolean recall(Group group, Message message) throws Exception {
        if (!message.sender().isEmpty() || progress(group.id()) != null) return false;
        boolean removed = store.transaction(() -> {
            var recent = messages(group.id());
            int index = recent.size() - 1;
            while (index >= 0 && !recent.get(index).sender().isEmpty()) index--;
            if (index < 0 || !recent.get(index).id().equals(message.id())) return false;
            for (int position = index; position < recent.size(); position++)
                store.remove(MESSAGE, recent.get(position).id());
            Group current = group(group.id());
            Message last = index > 0 ? recent.get(index - 1) : null;
            put(new Group(current.id(), current.title(), current.members(), current.rules(), current.replyLimit(),
                    current.respectSchedule(), last == null ? current.updatedAt() : last.createdAt(),
                    last == null ? "" : limit(last.text(), 160), current.remark(), current.announcement(), current.avatar()));
            return true;
        });
        if (removed) changed(key(group.id()), true);
        return removed;
    }

    String translate(String text, String language, AgentHttp.Control control) throws Exception {
        return providers.translate(text, language, control);
    }

    private boolean send(Group group, Message message) throws Exception {
        return send(group, message, "");
    }

    boolean continueFrom(Group group, String anchor) throws Exception {
        Message selected = null;
        for (var item : messagesAround(group.id(), anchor)) {
            if (anchor.equals(item.id())) {
                selected = item;
                break;
            }
        }
        if (selected == null) return false;
        String author = selected.sender().isEmpty() ? context.getString(R.string.gh_me) : name(selected.sender());
        var quote = new ChatTimeline.Quote(author, limit(selected.text(), 1200), selected.id(), "", "", -1);
        var message = new Message(UUID.randomUUID().toString(), "", context.getString(R.string.group_history_continue_message),
                System.currentTimeMillis(), "", "", "", 0, quote);
        return send(group, message, anchor);
    }

    private boolean send(Group group, Message message, String anchor) throws Exception {
        GroupKey key = key(group.id());
        var round = new Round(key, group, message, anchor);
        if (active.putIfAbsent(key, round) != null) return false;
        try {
            if (!commit(round, round.input)) {
                active.remove(key, round);
                return false;
            }
        } catch (Exception error) {
            active.remove(key, round);
            throw error;
        }
        outcomes.remove(key);
        changed(key, true);
        worker.execute(() -> generate(round));
        return true;
    }

    Progress progress(String id) {
        Round round = active.get(key(id));
        return round == null ? null : round.progress;
    }

    Outcome outcome(String id) { return outcomes.getOrDefault(key(id), Outcome.NONE); }
    void listen(String id, Consumer<Boolean> listener) { listeners.put(key(id), listener); }
    void unlisten(String id, Consumer<Boolean> listener) {
        listeners.entrySet().removeIf(entry -> entry.getKey().id().equals(id) && entry.getValue() == listener);
    }

    private GroupKey key(String id) { return new GroupKey(WorldScope.capture(context), id); }

    void cancelWorldWork(WorldScope scope) {
        for (Round round : active.values()) if (round.key.scope().equals(scope)) PhoneClient.stop(round.control);
        outcomes.keySet().removeIf(key -> key.scope().equals(scope));
        listeners.keySet().removeIf(key -> key.scope().equals(scope));
    }

    private void changed(GroupKey key, boolean history) {
        if (!history && !updates.add(key)) return;
        main.postDelayed(() -> {
            if (!history) updates.remove(key);
            if (!key.scope().current(context)) return;
            Consumer<Boolean> listener = listeners.get(key);
            if (listener != null) listener.accept(history);
        }, history ? 0 : 55);
    }

    private boolean commit(Round round, Message message) throws Exception {
        return Boolean.TRUE.equals(WorldScope.whenCurrent(context, round.key.scope(), () ->
                store.inWorld(round.key.scope().worldId(), () -> {
                    if (round.control.isCancelled()) return false;
                    append(round.key.id(), message);
                    return true;
                })));
    }

    private boolean isActive(Round round) {
        return !round.control.isCancelled() && round.key.scope().current(context);
    }

    private void generate(Round round) {
        try { store.inWorld(round.key.scope().worldId(), () -> { generateInWorld(round); return null; }); }
        catch (Exception error) { android.util.Log.w("GroupChats", "Group round scope", error); }
    }

    private void generateInWorld(Round round) {
        Group group = round.group;
        int posted = 0;
        boolean failed = false;
        try {
            if (!isActive(round)) return;
            var context = new ArrayList<Message>();
            if (round.anchor.isEmpty()) context.addAll(messages(group.id(), CONTEXT_LIMIT));
            else {
                for (var message : messagesAround(group.id(), round.anchor)) {
                    context.add(message);
                    if (round.anchor.equals(message.id())) break;
                }
                context.add(round.input);
            }
            var members = participants(group, context, Instant.now());
            var speakers = GroupReplyPolicy.speakers(members, round.input.text(), group.replyLimit(),
                    ThreadLocalRandom.current()::nextDouble);
            if (!round.anchor.isEmpty() && speakers.isEmpty())
                speakers = members.stream().filter(member -> !member.busy()).limit(1).collect(Collectors.toList());
            for (var speaker : speakers) {
                if (!isActive(round)) return;
                try {
                    String reply = reply(round, speaker, context);
                    round.progress = new Progress("", "");
                    if (reply.isEmpty() || reply.equalsIgnoreCase(PASS)) continue;
                    var message = new Message(UUID.randomUUID().toString(), speaker.id(), reply);
                    if (!commit(round, message)) return;
                    context.add(message);
                    posted++;
                    changed(round.key, true);
                } catch (Exception error) {
                    if (!isActive(round)) return;
                    android.util.Log.w("GroupChats", "Group reply failed", error);
                    failed = true;
                    // A provider failure also applies to the remaining members of this round.
                    break;
                }
            }
        } catch (Exception error) {
            android.util.Log.w("GroupChats", "Could not prepare group replies", error);
            failed = true;
        } finally {
            active.remove(round.key, round);
            if (isActive(round)) {
                if (failed) outcomes.put(round.key, Outcome.FAILED);
                else if (posted == 0) outcomes.put(round.key, Outcome.QUIET);
                changed(round.key, false);
            }
        }
    }

    private List<GroupReplyPolicy.Member> participants(Group group, List<Message> recent, Instant time) {
        var participants = new ArrayList<GroupReplyPolicy.Member>();
        for (String id : group.members()) {
            int owned = 0;
            for (int i = Math.max(0, recent.size() - 6); i < recent.size(); i++)
                if (id.equals(recent.get(i).sender())) owned++;
            boolean busy = group.respectSchedule() && LifeSchedule.current(id,
                    life.rules(id, CharacterLife.preferredRoom(life.host, id, store.world()), store.world()), life.zone(id), time)
                    .stream().anyMatch(slot -> !slot.rule().available());
            participants.add(new GroupReplyPolicy.Member(id, name(id), busy, owned));
        }
        return participants;
    }

    private String reply(Round round, GroupReplyPolicy.Member speaker, List<Message> history) throws Exception {
        var persona = cards.promptPersona(speaker.id(), store.world());
        var prompt = new StringBuilder("你是多人群聊中的「").append(speaker.name())
                .append("」。只在自己的气泡中发言，直接输出聊天正文，不代替其他成员或用户发言。")
                .append("群聊记录按顺序提供，author 标明说话者，最后一条用户消息是本轮起点。")
                .append("结合其他成员刚说过的内容，自然接话，避免重复或每次轮流发言。默认使用用户正在使用的语言。\n");
        for (String key : new String[]{"description", "personality", "scenario", "mes_example", "system_prompt"}) {
            String data = persona.optString(key);
            if (!data.isBlank()) prompt.append(limit(data, 2200)).append('\n');
        }
        if (!round.group.rules().isBlank()) prompt.append("群规：").append(round.group.rules()).append('\n');
        if (!round.anchor.isEmpty()) {
            prompt.append("最后一条消息引用了玩家选择的进度。沿着这段群聊历史自然继续。");
        } else if (GroupReplyPolicy.mentioned(round.input.text(), speaker)) {
            prompt.append("这条消息直接 @ 了你，请回应。 ");
            if (speaker.busy()) prompt.append("你当前有活动，用一两句简短回应即可。 ");
        } else prompt.append("话题与自己无关、或者此刻插话不自然时，只输出 ").append(PASS).append('。');
        var members = new JSONArray();
        for (String member : round.group.members()) members.put(name(member));
        var transcript = new JSONArray();
        for (int i = Math.max(0, history.size() - CONTEXT_LIMIT); i < history.size(); i++) {
            Message turn = history.get(i);
            var entry = PhoneClient.object("role", turn.sender().isEmpty() ? "user" : "member",
                    "author", turn.sender().isEmpty() ? "群聊用户" : name(turn.sender()),
                    "text", limit(turn.text(), turn.id().equals(round.input.id()) ? MESSAGE_LIMIT : 1200));
            if (!turn.localKey().isEmpty()) entry.put("attachment", PhoneClient.object("type", turn.kind(),
                    "name", turn.attachmentName(), "mime", turn.mime()));
            if (turn.quote() != null) entry.put("quoted_message", PhoneClient.object("author", turn.quote().author(),
                    "text", limit(turn.quote().text(), 1200)));
            transcript.put(entry);
        }
        var request = new JSONArray().put(PhoneProviders.message("system", prompt.toString()))
                .put(PhoneProviders.message("user", PhoneClient.object("group", round.group.title(),
                        "members", members, "messages", transcript).toString()));
        WorldRelationshipMap.attach(request, WorldRelationshipMap.prompt(context, store, store.world(), Set.of(speaker.id())));
        round.progress = new Progress(speaker.id(), "");
        changed(round.key, false);
        var partial = new StringBuilder();
        boolean streaming = PhoneClient.streamingReplies(context, speaker.id());
        var result = providers.chat(request, delta -> {
            if (!isActive(round)) throw new InterruptedException();
            partial.append(delta);
            String text = limit(partial.toString().stripLeading(), MESSAGE_LIMIT);
            if (PASS.startsWith(text) || text.startsWith(PASS)) return;
            round.progress = new Progress(speaker.id(), text);
            changed(round.key, false);
        }, streaming, round.control);
        return limit(result.text().strip(), MESSAGE_LIMIT);
    }

    static String name(String id) {
        var contact = ModelContacts.find(id);
        return contact == null ? id : contact.name;
    }

    private static String limit(String text, int max) {
        if (text.length() <= max) return text;
        int end = Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max;
        return text.substring(0, end);
    }
}
