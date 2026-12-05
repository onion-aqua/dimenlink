package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import org.json.JSONArray;
import org.json.JSONObject;

final class NarrativeArchivePage extends SecondaryPage {
    private final GlassUi glass;
    private final BiConsumer<JSONObject, JSONObject> choose;
    private final BiConsumer<NarrativeArchivePage, JSONObject> openDetails;

    NarrativeArchivePage(Context context, GlassUi glass, Runnable back, BiConsumer<JSONObject, JSONObject> choose,
                         BiConsumer<NarrativeArchivePage, JSONObject> openDetails) {
        super(context, glass, context.getString(R.string.narrative_archive), back);
        this.glass = glass;
        this.choose = choose;
        this.openDetails = openDetails;
    }

    void show(JSONArray rows) {
        body.removeAllViews();
        if (rows.length() == 0) {
            body.addView(label(getContext().getString(R.string.narrative_empty), 15, false));
        } else {
            for (int i = 0; i < rows.length(); i++) {
                var arc = rows.optJSONObject(i);
                if (arc != null) addArc(arc);
            }
        }
        finishLoading();
    }

    private void addArc(JSONObject arc) {
        var panel = glass.panel(22, 0xd4edf7f1);
        var copy = new LinearLayout(getContext());
        copy.setOrientation(VERTICAL);
        copy.setPadding(dp(16), dp(13), dp(16), dp(13));
        panel.addView(copy, new FrameLayout.LayoutParams(-1, -2));
        copy.addView(label(arc.optString("title"), 18, true));
        boolean completed = "RESOLVED".equals(arc.optString("status"));
        String objective = completed ? "" : arc.optString("objective", arc.optString("premise"));
        if (!objective.isBlank()) copy.addView(label(objective, 14, false));
        boolean reconfirm = arc.has("appointmentRecovery");
        int status = reconfirm ? R.string.narrative_reconfirm_notice : switch (arc.optString("status")) {
            case "AVAILABLE" -> R.string.narrative_available;
            case "ACTIVATED" -> arc.has("appointmentId") ? R.string.narrative_booked : R.string.narrative_underway;
            case "IN_PROGRESS" -> R.string.narrative_underway;
            case "RESOLVED" -> R.string.narrative_completed;
            case "EXPIRED" -> R.string.narrative_expired;
            default -> R.string.narrative_closed;
        };
        copy.addView(label(getContext().getString(status), 13, false));
        var slot = new LayoutParams(-1, -2);
        slot.bottomMargin = dp(10);
        body.addView(panel, slot);
        if (completed) action(getContext().getString(R.string.narrative_details), () -> openDetails.accept(this, arc));
        var choices = arc.optJSONArray("choices");
        for (int i = 0; choices != null && i < choices.length(); i++) {
            var choice = choices.optJSONObject(i);
            if (choice == null) continue;
            String type = choice.optString("action");
            int title = reconfirm && "MODIFY".equals(type) ? R.string.narrative_reconfirm : actionTitle(type);
            if (title != 0) action(getContext().getString(title), () -> choose.accept(arc, choice));
        }
    }

    record EvidenceLine(String actor, String text) {}
    record Source(String site, String timestamp, int label) {}
    record Details(JSONObject arc, List<EvidenceLine> lines, List<Source> sources, int performanceReceipts, ZoneId zone) {}

    static Details readDetails(PhoneStore store, LivingWorld world, JSONObject route, JSONObject arc) throws Exception {
        String branch = route.getString("id"), actor = route.getString("character_id"), worldId = world.worldSaveId();
        String receipt = arc.getString("receiptId");
        var history = new PhoneMemory(store).history(route);
        var lines = new ArrayList<EvidenceLine>();
        var sources = new ArrayList<Source>();
        int performanceReceipts = 0;
        switch (arc.optString("resolutionSource")) {
            case "PRESENTED_EVENT" -> {
                for (int i = 0; i < history.length(); i++) {
                    JSONObject card = history.getJSONObject(i);
                    if (!EncounterMemory.isVisibleEncounter(card, actor, worldId)
                            || !receipt.equals(card.optString("group_event_id", card.optString("id")))) continue;
                    var projection = store.get(EncounterMemory.RECORD, card.getString("id"));
                    if (projection == null || !actor.equals(projection.optString("characterId"))
                            || !worldId.equals(projection.optString("worldSaveId"))
                            || !card.optString("memory_branch_id").equals(projection.optString("memoryBranchId"))) continue;
                    JSONArray presented = projection.optJSONArray("rows");
                    if (projection.has("sharedEventId")) {
                        var event = store.get(GroupEncounterMemory.RECORD, receipt);
                        if (event == null || !worldId.equals(event.optString("worldSaveId"))
                                || !receipt.equals(projection.optString("sharedEventId"))) continue;
                        presented = GroupEncounterMemory.visibleRows(event, actor, projection.getJSONArray("visibleRowIndices"));
                    }
                    for (int rowIndex = 0; presented != null && rowIndex < presented.length(); rowIndex++) {
                        var row = presented.getJSONObject(rowIndex);
                        String type = row.optString("type");
                        if ("dialogue".equals(type) || "player_input".equals(type))
                            lines.add(new EvidenceLine(row.optString("speakerId"), row.getString("text")));
                        else if ("action".equals(type)) performanceReceipts++;
                    }
                    sources.add(new Source(card.optString("scene_name"), card.optString("ended_at"),
                            R.string.narrative_source_encounter));
                    break;
                }
            }
            case "COMPLETED_CHAT" -> {
                var turn = store.get("turn", receipt);
                if (turn != null && !turn.optBoolean("removed") && branch.equals(turn.optString("branch_id"))
                        && NarrativeDirector.visibleCompletedChat(turn)) {
                    for (int i = 0; i < history.length(); i++) {
                        JSONObject message = history.getJSONObject(i);
                        String text = message.optString("content");
                        if (!receipt.equals(message.optString("turn_id")) || message.optBoolean("deleted") || text.isBlank()) continue;
                        lines.add(new EvidenceLine("user".equals(message.optString("role")) ? "player" : actor, text));
                    }
                    if (!lines.isEmpty()) sources.add(new Source("", arc.optString("resolvedAtUtc"), R.string.narrative_source_chat));
                }
            }
            default -> { }
        }
        var sourceIds = new java.util.LinkedHashSet<>(WorldSimulationRules.strings(arc.getJSONArray("sourceFactIds")));
        if ("SIMULATED_EVENT".equals(arc.optString("resolutionSource"))) sourceIds.add(receipt);
        for (String source : sourceIds) {
            var fact = store.get(WorldSimulationEngine.EVENT_KIND, source);
            if (fact != null && worldId.equals(fact.optString("worldId")) && "PUBLIC".equals(fact.optString("playerVisibility"))
                    && "COMPLETED".equals(fact.optString("status"))) {
                var scene = world.scene(fact.optString("sceneId"));
                sources.add(new Source(scene == null ? "" : scene.displayName(), fact.optString("endAtUtc"),
                        R.string.narrative_source_world));
            } else if (source.equals(arc.optString("missedAppointmentId"))) {
                var booking = store.get(WorldAppointments.KIND, source);
                if (booking != null && worldId.equals(booking.optString("worldId"))
                        && branch.equals(booking.optString("memoryBranchId")) && actor.equals(booking.optString("ownerCharacterId"))) {
                    var scene = world.scene(booking.optString("sceneId"));
                    sources.add(new Source(scene == null ? "" : scene.displayName(), booking.optString("startAtUtc"),
                            R.string.narrative_source_appointment));
                }
            }
        }
        return new Details(arc, lines, sources, performanceReceipts, world.timezone());
    }

    void showDetails(Details details) {
        var context = getContext();
        var sheet = new LinearLayout(context);
        sheet.setOrientation(VERTICAL);
        sheet.setPaddingRelative(dp(16), dp(16), dp(16), dp(16));
        sheet.addView(label(details.arc().optString("title"), 20, true), -1, -2);

        var scroll = new ScrollView(context) {
            @Override protected void onMeasure(int width, int height) {
                int limit = dp((int) (getResources().getConfiguration().screenHeightDp * .55f));
                int available = MeasureSpec.getMode(height) == MeasureSpec.UNSPECIFIED ? limit
                        : Math.min(limit, MeasureSpec.getSize(height));
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST));
            }
        };
        var list = new LinearLayout(context);
        list.setOrientation(VERTICAL);
        list.setPadding(0, dp(8), 0, dp(8));
        scroll.addView(list);
        sheet.addView(scroll, -1, -2);

        if (details.lines().isEmpty() && details.sources().isEmpty())
            list.addView(label(context.getString(R.string.narrative_details_empty), 14, false));
        for (EvidenceLine line : details.lines()) {
            var contact = ModelContacts.find(line.actor());
            String name = "player".equals(line.actor()) ? context.getString(R.string.narrative_player)
                    : contact == null ? "" : contact.name;
            if (!name.isEmpty()) list.addView(label(name, 14, true));
            var message = label(line.text(), 16, false);
            message.setPadding(0, dp(3), 0, dp(10));
            message.setTextIsSelectable(true);
            list.addView(message, -1, -2);
        }
        if (!details.sources().isEmpty()) {
            var formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
                    .withLocale(getResources().getConfiguration().getLocales().get(0)).withZone(details.zone());
            list.addView(label(context.getString(R.string.narrative_sources), 15, true));
            if (details.performanceReceipts() > 0)
                list.addView(label(context.getString(R.string.narrative_performance_receipts, details.performanceReceipts()), 14, false));
            for (Source source : details.sources()) {
                var fields = new ArrayList<>(List.of(context.getString(source.label())));
                if (!source.site().isBlank()) fields.add(source.site());
                if (!source.timestamp().isBlank()) fields.add(formatter.format(Instant.parse(source.timestamp())));
                var item = label(String.join(" · ", fields), 14, false);
                item.setPadding(0, dp(3), 0, dp(6));
                list.addView(item);
            }
        }

        var dialog = StoryGlassDialog.create(context, glass, sheet);
        var close = glass.control(0xb6dae5e6);
        var text = label(context.getString(R.string.narrative_close_details), 16, true);
        text.setGravity(Gravity.CENTER);
        text.setMinimumHeight(dp(48));
        text.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        close.addView(text, new FrameLayout.LayoutParams(-1, -2));
        close.setContentDescription(text.getText());
        close.setFocusable(true);
        close.setOnClickListener(view -> dialog.dismiss());
        sheet.addView(close, -1, -2);
        dialog.show();
    }

    static int actionTitle(String action) {
        return switch (action) {
            case "ACCEPT" -> R.string.narrative_accept;
            case "MODIFY" -> R.string.narrative_modify;
            case "DECLINE" -> R.string.narrative_decline;
            case "LATER" -> R.string.narrative_later;
            case "ENTER" -> R.string.narrative_enter;
            case "EXPLAIN" -> R.string.narrative_explain;
            case "CONTINUE" -> R.string.narrative_continue;
            default -> 0;
        };
    }

    private TextView label(String value, int size, boolean heading) {
        var label = new TextView(getContext());
        glass.text(label, size, heading ? 0xff163b35 : 0xff49645c);
        if (heading) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        label.setText(value);
        return label;
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
