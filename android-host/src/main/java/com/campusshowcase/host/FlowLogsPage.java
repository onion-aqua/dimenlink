package com.campusshowcase.host;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Function;

public final class FlowLogsPage extends LinearLayout {
    private static final int INK = 0xff193b33, MUTED = 0xff49645b, PEARL = 0xadf9fffc;
    private record StageStyle(String kind, int title, String glyph) {}

    private static final StageStyle[] STAGES = {
            new StageStyle("context", R.string.shell_logs_stage_context, "document"),
            new StageStyle("memory", R.string.shell_logs_stage_memory, "search"),
            new StageStyle("llm", R.string.shell_logs_stage_llm, "chat"),
            new StageStyle("tools", R.string.shell_logs_stage_tools, "settings"),
            new StageStyle("behavior", R.string.shell_logs_stage_behavior, "smile"),
            new StageStyle("tts", R.string.shell_logs_stage_speech, "replayVoice")
    };

    private final GlassUi glass;
    private final B6Client client;
    private final Function<String, String> characterName;
    private final Runnable back;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Request listRequest = new Request(), turnRequest = new Request();
    private final ArrayList<FlowLog> rows = new ArrayList<>();
    private final Rows adapter = new Rows();
    private final FrameLayout header;
    private View copyButton;
    private View copyGlyph, copiedGlyph;
    private final Runnable endCopyFeedback = () -> {
        copyGlyph.setVisibility(VISIBLE);
        copiedGlyph.setVisibility(GONE);
        updateCopy();
    };
    private View refreshButton;
    private final HashSet<String> expandedStages = new HashSet<>();
    private final FlowLogClipboard clipboard;
    private final ListView list;
    private final View listViewport, detailViewport;
    private final LinearLayout footer, detailBody, listFailure, turnFailure;
    private final ScrollView detailScroll;
    private ExecutorService workers;
    private String nextCursor, listError;
    private boolean listed, inDetail, copyFailed, replacingList;
    private FlowLog selected;
    private FlowLog.Detail detail;
    private final Runnable updateRunningDetail = () -> {
        if (inDetail && hasWindowFocus() && !turnRequest.busy()) loadTurn(false);
    };

    public FlowLogsPage(Context context, GlassUi glass, B6Client client,
                        Function<String, String> characterName, Runnable back) {
        super(context);
        this.glass = glass;
        this.client = client;
        this.characterName = characterName;
        this.back = back;
        clipboard = new FlowLogClipboard(this);
        setOrientation(VERTICAL);
        setPadding(dp(12), dp(6), dp(12), dp(4));
        header = new FrameLayout(context);
        addView(header, -1, -2);
        listFailure = column();
        turnFailure = column();
        addView(listFailure, -1, -2);
        addView(turnFailure, -1, -2);

        list = ElasticViewport.list(context);
        list.setDivider(null);
        list.setSelector(new ColorDrawable(0));
        list.setItemsCanFocus(true);
        footer = column();
        list.addFooterView(footer, null, false);
        list.setAdapter(adapter);
        listViewport = ElasticViewport.wrap(list);
        addView(listViewport, new LayoutParams(-1, 0, 1));
        detailScroll = ElasticViewport.vertical(context);
        detailBody = column();
        detailScroll.addView(detailBody);
        detailViewport = ElasticViewport.wrap(detailScroll);
        addView(detailViewport, new LayoutParams(-1, 0, 1));
        showScreen();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        workers = Executors.newFixedThreadPool(2);
        if (client != null && !listed) loadPage(true);
        else showFooter();
        if (inDetail) loadTurn(false);
        else updateCopy();
    }

    @Override protected void onDetachedFromWindow() {
        listRequest.cancel();
        resetTurn();
        workers.shutdownNow();
        workers = null;
        super.onDetachedFromWindow();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused && !inDetail && turnRequest.busy()) {
            turnRequest.cancel();
            updateCopy();
        }
        scheduleRunningDetail();
    }

    public boolean backWithinPage() {
        if (!inDetail) return false;
        resetTurn();
        inDetail = false;
        detailBody.removeAllViews();
        showScreen();
        HostMotion.page(listViewport);
        return true;
    }

    private void showScreen() {
        header.removeAllViews();
        copyButton = copyIcon();
        DetailHeader bar = new DetailHeader(getContext(), glass, inDetail ? getContext().getString(R.string.shell_logs_details) : getContext().getString(R.string.shell_logs_flows), "", () -> {
            if (!backWithinPage()) back.run();
        }, copyButton);
        TextView refreshText = label(getContext().getString(R.string.shell_refresh), 14, INK);
        refreshButton = action(refreshText, () -> {
            if (inDetail) loadTurn(false);
            else loadPage(true);
        });
        refreshText.setPadding(dp(2), 0, dp(2), 0);
        refreshButton.setContentDescription(inDetail ? getContext().getString(R.string.shell_logs_refresh_details) : getContext().getString(R.string.shell_logs_refresh_list));
        int touch = AppTheme.touchSize(getContext());
        int actionGap = dp(8);
        int refreshWidth = Math.max(dp(64), touch);
        FrameLayout.LayoutParams refreshSlot = new FrameLayout.LayoutParams(refreshWidth, touch, Gravity.END | Gravity.CENTER_VERTICAL);
        refreshSlot.setMarginEnd(touch + actionGap);
        FrameLayout.LayoutParams titleSlot = (FrameLayout.LayoutParams) bar.identity.getLayoutParams();
        titleSlot.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        titleSlot.setMarginStart(touch + actionGap);
        titleSlot.setMarginEnd(touch + refreshWidth + 2 * actionGap);
        bar.identity.setLayoutParams(titleSlot);
        bar.addView(refreshButton, refreshSlot);
        header.addView(bar);
        listViewport.setVisibility(inDetail ? GONE : VISIBLE);
        detailViewport.setVisibility(inDetail ? VISIBLE : GONE);
        showFooter();
        updateCopy();
    }

    private void loadPage(boolean replace) {
        if (listRequest.busy() || client == null || (!replace && nextCursor == null)) return;
        final String before = replace ? null : nextCursor;
        replacingList = replace;
        listError = null;
        listRequest.start(() -> new FlowLog.Page(client, before), page -> {
            if (replace) {
                FlowLog previous = selected;
                selected = page.rows.stream().filter(row -> previous != null && previous.id.equals(row.id))
                        .findFirst().orElse(null);
                if (selected == null) resetTurn();
                rows.clear();
            }
            int firstAdded = rows.size();
            listed = true;
            rows.addAll(page.rows);
            nextCursor = page.next;
            if (selected == null && !rows.isEmpty()) selected = rows.get(0);
            adapter.notifyDataSetChanged();
            if (replace) list.setSelection(0);
            showFooter();
            updateCopy();
            if (!inDetail) {
                list.post(() -> {
                    if (!list.isShown() || !list.isAttachedToWindow()) return;
                    for (int i = 0; i < list.getChildCount(); i++) {
                        if (list.getFirstVisiblePosition() + i >= firstAdded) HostMotion.content(list.getChildAt(i));
                    }
                });
            }
        }, error -> {
            listError = errorText(error);
            showFooter();
            updateCopy();
        });
        showFooter();
        updateCopy();
    }

    private void showFooter() {
        footer.removeAllViews();
        listFailure.removeAllViews();
        if (client == null) notice(footer, getContext().getString(R.string.shell_service_disconnected), getContext().getString(R.string.shell_logs_connect_hint));
        else if (listRequest.busy()) notice(footer, replacingList ? getContext().getString(R.string.shell_logs_refreshing) : getContext().getString(R.string.shell_loading_more), "");
        else if (listError != null) {
            if (!replacingList || !inDetail) {
                retry(replacingList ? listFailure : footer, getContext().getString(R.string.shell_logs_load_list_failed) + " · " + listError,
                        replacingList ? getContext().getString(R.string.shell_logs_retry_refresh) : getContext().getString(R.string.shell_logs_retry_more), () -> loadPage(replacingList));
            }
        } else {
            if (rows.isEmpty() && nextCursor == null) notice(footer, getContext().getString(R.string.shell_logs_no_flows), "");
            if (nextCursor != null) footer.addView(action(label(getContext().getString(R.string.shell_load_more), 15, INK), () -> loadPage(false)), spaced());
        }
    }

    private void select(FlowLog row) {
        if (selected == row) return;
        resetTurn();
        selected = row;
        adapter.notifyDataSetChanged();
        updateCopy();
    }

    private void open(FlowLog row) {
        if (listRequest.busy() && replacingList) {
            listRequest.cancel();
            showFooter();
        }
        resetTurn();
        expandedStages.clear();
        selected = row;
        adapter.notifyDataSetChanged();
        inDetail = true;
        showScreen();
        detailScroll.scrollTo(0, 0);
        loadTurn(false);
        HostMotion.page(detailViewport);
    }

    private void resetTurn() {
        turnRequest.cancel();
        main.removeCallbacks(updateRunningDetail);
        detail = null;
        copyFailed = false;
        turnFailure.removeAllViews();
        main.removeCallbacks(endCopyFeedback);
        copyGlyph.setVisibility(VISIBLE);
        copiedGlyph.setVisibility(GONE);
    }

    private void loadTurn(boolean forCopy) {
        String id = selected.id;
        main.removeCallbacks(updateRunningDetail);
        copyFailed = false;
        turnFailure.removeAllViews();
        if (!forCopy && detail == null) {
            detailBody.removeAllViews();
            notice(detailBody, getContext().getString(R.string.shell_logs_loading_details), "");
        }
        turnRequest.start(() -> new FlowLog.Detail(client, id), result -> {
            boolean firstRead = detail == null;
            boolean contentChanged = firstRead || !detail.jsonText.equals(result.jsonText);
            detail = result;
            if (forCopy) copySelected();
            else {
                int index = rows.indexOf(selected);
                selected = result.summary;
                if (index >= 0) rows.set(index, selected);
                adapter.notifyDataSetChanged();
                if (contentChanged) showDetail();
                if (firstRead) HostMotion.content(detailBody);
                scheduleRunningDetail();
            }
            updateCopy();
        }, error -> {
            if (!forCopy && detail == null) detailBody.removeAllViews();
            copyFailed = forCopy;
            retry(turnFailure, (forCopy ? getContext().getString(R.string.shell_logs_read_selected_failed) : getContext().getString(R.string.shell_logs_details_failed)) + " · " + errorText(error),
                    forCopy ? getContext().getString(R.string.shell_logs_retry_copy) : getContext().getString(R.string.shell_logs_retry_details), () -> loadTurn(forCopy));
            updateCopy();
        });
        updateCopy();
    }

    private void scheduleRunningDetail() {
        main.removeCallbacks(updateRunningDetail);
        if (!inDetail || detail == null || !hasWindowFocus()) return;
        if (isRunning(detail.summary.status) || detail.stages.stream().anyMatch(stage -> isRunning(stage.status)))
            main.postDelayed(updateRunningDetail, 2200);
    }

    private static boolean isRunning(String status) {
        return "queued".equals(status) || "pending".equals(status) || "running".equals(status);
    }

    private void showDetail() {
        detailBody.removeAllViews();
        FlowLog row = detail.summary;
        LinearLayout identity = card(detailBody);
        TextView preview = heading(row.preview.isEmpty() ? getContext().getString(R.string.shell_logs_details) : row.preview);
        preview.setMaxLines(2);
        preview.setEllipsize(TextUtils.TruncateAt.END);
        identity.addView(preview);
        identity.addView(label(sourceTitle(row) + " · " + FlowLog.statusLabel(getContext(), row.status)
                + " · " + row.time, 15, statusInk(row.status)));
        ArrayList<String> metrics = new ArrayList<>(3);
        if (detail.elapsedMs >= 0) metrics.add(getContext().getString(R.string.shell_logs_elapsed, detail.elapsedMs));
        if (detail.totalTokens >= 0) metrics.add(getContext().getString(R.string.shell_logs_total_tokens, detail.totalTokens));
        if (detail.toolCalls >= 0) metrics.add(getContext().getString(R.string.shell_logs_tool_count, detail.toolCalls));
        if (!metrics.isEmpty()) identity.addView(label(TextUtils.join(" · ", metrics), 14, INK));
        identity.addView(label(getContext().getString(R.string.shell_logs_identity, characterName.apply(row.character), row.id), 14, MUTED));
        int recordedKinds = 0;
        for (StageStyle stage : STAGES) {
            ArrayList<FlowLog.Stage> records = new ArrayList<>();
            for (FlowLog.Stage entry : detail.stages) {
                if (stage.kind().equals(entry.kind)) records.add(entry);
            }
            if (!records.isEmpty()) recordedKinds++;
            addStage(stage.kind(), getContext().getString(stage.title()), stage.glyph(), records);
        }
        identity.addView(label(getContext().getString(R.string.shell_logs_stage_counts, recordedKinds,
                STAGES.length, detail.stages.size()), 14, MUTED));
    }

    private void addStage(String kind, String title, String glyph, ArrayList<FlowLog.Stage> records) {
        LinearLayout group = card(detailBody);
        group.setPadding(0, 0, 0, 0);
        LinearLayout toggle = new LinearLayout(getContext());
        toggle.setPadding(dp(16), 0, dp(12), 0);
        toggle.setGravity(Gravity.CENTER_VERTICAL);
        toggle.setMinimumHeight(dp(48));
        toggle.setFocusable(true);
        LayoutParams iconSlot = new LayoutParams(dp(22), dp(22));
        iconSlot.setMarginEnd(dp(10));
        toggle.addView(glass.glyph(glyph, INK), iconSlot);
        toggle.addView(heading(title), new LayoutParams(0, -2, 1));
        String status = getContext().getString(R.string.shell_logs_unrecorded);
        if (records.size() == 1) status = FlowLog.statusLabel(getContext(), records.get(0).status);
        else if (!records.isEmpty()) status = getContext().getString(R.string.shell_logs_record_count, records.size());
        toggle.addView(label(status, 14, records.isEmpty() ? MUTED : statusInk(records.get(records.size() - 1).status)));
        View arrow = glass.glyph("chevron", MUTED);
        LayoutParams arrowSlot = new LayoutParams(dp(16), dp(16));
        arrowSlot.setMarginStart(dp(8));
        toggle.addView(arrow, arrowSlot);
        group.addView(toggle);
        LinearLayout data = column();
        data.setPadding(dp(16), 0, dp(16), dp(12));
        group.addView(data);
        String stageStatus = status;
        Runnable render = () -> {
            boolean expanded = expandedStages.contains(kind);
            arrow.setRotation(expanded ? 90 : 0);
            toggle.setContentDescription(getContext().getString(
                    expanded ? R.string.shell_logs_stage_expanded : R.string.shell_logs_stage_collapsed, title, stageStatus));
            data.setVisibility(expanded ? VISIBLE : GONE);
            if (!expanded || data.getChildCount() > 0) return;
            if (records.isEmpty()) data.addView(label(getContext().getString(R.string.shell_logs_empty_stage), 14, MUTED));
            for (FlowLog.Stage record : records) {
                if (records.size() > 1) data.addView(label(FlowLog.statusLabel(getContext(), record.status), 14, INK));
                showData(data, record.data);
            }
        };
        toggle.setOnClickListener(v -> {
            if (!expandedStages.remove(kind)) expandedStages.add(kind);
            render.run();
            if (data.getVisibility() == VISIBLE) HostMotion.content(data);
        });
        HostMotion.press(toggle);
        render.run();
    }

    private void showData(LinearLayout parent, String data) {
        LinearLayout lines = column();
        parent.addView(lines);
        class Reveal implements Runnable {
            int start;
            View more;

            public void run() {
                int end = FlowLog.chunkEnd(data, start, 4096);
                TextView text = label(data.substring(start, end), 14, INK);
                text.setTypeface(Typeface.MONOSPACE);
                text.setTextIsSelectable(true);
                lines.addView(text);
                if (start > 0) HostMotion.content(text);
                start = end;
                if (end < data.length() && more == null) {
                    more = action(label(getContext().getString(R.string.shell_logs_show_data), 14, INK), this);
                    parent.addView(more, spaced());
                } else if (end == data.length() && more != null) parent.removeView(more);
            }
        }
        new Reveal().run();
    }

    private void updateCopy() {
        boolean canRefresh = client != null && !(inDetail ? turnRequest.busy() : listRequest.busy());
        refreshButton.setEnabled(canRefresh);
        refreshButton.setAlpha(canRefresh ? 1f : .50f);
        boolean enabled = selected != null && !turnRequest.busy() && (!inDetail || detail != null);
        String title = inDetail ? getContext().getString(R.string.shell_logs_copy_current) : getContext().getString(R.string.shell_logs_copy_selected);
        if (selected == null) title += ", " + getContext().getString(R.string.shell_logs_copy_none);
        else if (turnRequest.busy()) title += ", " + getContext().getString(R.string.shell_logs_copy_loading);
        else if (!enabled) title += ", " + getContext().getString(R.string.shell_logs_copy_need_retry);
        else {
            if (copyFailed) title = getContext().getString(R.string.shell_logs_retry_copy_flow);
            title += ", " + selected.time + ", " + selected.id;
        }
        copyButton.setContentDescription(copiedGlyph.getVisibility() == VISIBLE ? getContext().getString(R.string.shell_logs_copied) : title);
        copyButton.setEnabled(enabled);
        copyButton.setAlpha(enabled ? 1f : .50f);
    }

    private void copySelected() {
        if (!isAttachedToWindow() || !hasWindowFocus()) return;
        if (detail == null) {
            loadTurn(true);
            return;
        }
        main.removeCallbacks(endCopyFeedback);
        copyFailed = !clipboard.copy(detail);
        turnFailure.removeAllViews();
        copyGlyph.setVisibility(copyFailed ? VISIBLE : GONE);
        copiedGlyph.setVisibility(copyFailed ? GONE : VISIBLE);
        updateCopy();
        if (copyFailed) {
            retry(turnFailure, getContext().getString(R.string.shell_logs_copy_failed), getContext().getString(R.string.shell_logs_retry_copy), this::copySelected);
            return;
        }
        copyButton.announceForAccessibility(getContext().getString(R.string.shell_logs_copied));
        main.postDelayed(endCopyFeedback, 1800);
        if (!inDetail) detail = null;
    }

    private View copyIcon() {
        FrameLayout hit = new FrameLayout(getContext()) {
            @Override public CharSequence getAccessibilityClassName() {
                return android.widget.Button.class.getName();
            }
        };
        FrameLayout face = glass.control(0xb6dae5e6);
        FrameLayout.LayoutParams inset = new FrameLayout.LayoutParams(-1, -1);
        inset.setMargins(dp(2), dp(2), dp(2), dp(2));
        hit.addView(face, inset);
        copyGlyph = glass.glyph("copy", INK);
        copiedGlyph = glass.glyph("check", INK);
        copiedGlyph.setVisibility(GONE);
        face.addView(copyGlyph, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        face.addView(copiedGlyph, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        face.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        face.setDuplicateParentStateEnabled(true);
        hit.setFocusable(true);
        hit.setOnClickListener(v -> copySelected());
        if (glass.experimentalGlass()) GlassPress.attach(face);
        else HostMotion.press(hit);
        return hit;
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public FlowLog getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Row view = recycled instanceof Row ? (Row) recycled : new Row();
            view.bind(getItem(position));
            return view;
        }
    }

    private final class Row extends FrameLayout {
        final TextView preview, info;
        final RadioButton radio;
        FlowLog item;

        Row() {
            super(FlowLogsPage.this.getContext());
            setPadding(0, 0, 0, dp(8));
            FrameLayout tile = glass.panel(20, PEARL);
            addView(tile, -1, -2);
            LinearLayout line = new LinearLayout(getContext());
            line.setGravity(Gravity.CENTER_VERTICAL);
            tile.addView(line, -1, -2);
            radio = new RadioButton(getContext());
            radio.setButtonTintList(ColorStateList.valueOf(glass.ink(MUTED)));
            radio.setOnClickListener(v -> select(item));
            HostMotion.press(radio);
            LinearLayout.LayoutParams hit = new LinearLayout.LayoutParams(dp(48), dp(48));
            hit.setMarginStart(dp(6));
            hit.setMarginEnd(dp(8));
            line.addView(radio, hit);
            LinearLayout open = new LinearLayout(getContext());
            open.setGravity(Gravity.CENTER_VERTICAL);
            open.setMinimumHeight(AppTheme.touchSize(getContext()));
            open.setPadding(0, dp(8), dp(14), dp(8));
            open.setFocusable(true);
            open.setOnClickListener(v -> open(item));
            HostMotion.press(open);
            line.addView(open, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout summary = column();
            open.addView(summary, new LinearLayout.LayoutParams(0, -2, 1));
            preview = heading("");
            preview.setMaxLines(2);
            preview.setEllipsize(TextUtils.TruncateAt.END);
            summary.addView(preview);
            info = label("", 13, MUTED);
            summary.addView(info);
            open.addView(glass.glyph("chevron", MUTED), dp(14), dp(14));
        }

        void bind(FlowLog row) {
            item = row;
            preview.setText(row.preview.isEmpty() ? row.id : row.preview);
            info.setText(sourceTitle(row) + " · " + characterName.apply(row.character) + "\n"
                    + row.time + " · " + FlowLog.statusLabel(getContext(), row.status));
            info.setTextColor(glass.ink(statusInk(row.status)));
            radio.setChecked(selected == item);
            radio.setContentDescription(getContext().getString(R.string.shell_logs_select_copy, row.id));
        }
    }

    private String sourceTitle(FlowLog row) {
        return getContext().getString(switch (row.source) {
            case "encounter" -> R.string.shell_logs_source_encounter;
            case "call" -> R.string.shell_logs_source_call;
            default -> R.string.shell_logs_source_chat;
        });
    }

    private int statusInk(String status) {
        return switch (status) {
            case "failed", "interrupted" -> glass.dark ? 0xffffa6a7 : 0xffa33038;
            case "running", "queued", "pending" -> glass.dark ? 0xffb7d7fb : 0xff245e8b;
            case "completed", "succeeded" -> glass.dark ? 0xffaadcc5 : 0xff25644f;
            default -> MUTED;
        };
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(VERTICAL);
        return layout;
    }

    private LinearLayout card(LinearLayout parent) {
        FrameLayout panel = glass.panel(22, PEARL);
        LinearLayout body = column();
        body.setPadding(dp(16), dp(14), dp(16), dp(14));
        panel.addView(body, -1, -2);
        parent.addView(panel, spaced());
        return body;
    }

    private void notice(LinearLayout parent, String title, String message) {
        LinearLayout body = card(parent);
        body.addView(heading(title));
        if (!message.isEmpty()) body.addView(label(message, 14, MUTED));
    }

    private TextView label(String value, int size, int ink) {
        TextView text = new TextView(getContext());
        glass.text(text, size, ink);
        text.setText(value);
        return text;
    }

    private TextView heading(String value) {
        TextView text = label(value, 15, INK);
        text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    private FrameLayout action(TextView caption, Runnable click) {
        FrameLayout button = glass.control(0xb6dae5e6);
        caption.setGravity(Gravity.CENTER);
        caption.setPadding(dp(12), dp(8), dp(12), dp(8));
        caption.setMinHeight(dp(48));
        button.addView(caption, -1, -2);
        button.setFocusable(true);
        button.setOnClickListener(v -> click.run());
        if (glass.experimentalGlass()) GlassPress.attach(button);
        else HostMotion.press(button);
        return button;
    }

    private LayoutParams spaced() {
        LayoutParams params = new LayoutParams(-1, -2);
        params.bottomMargin = dp(8);
        return params;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void retry(LinearLayout parent, String message, String caption, Runnable click) {
        LinearLayout body = card(parent);
        TextView error = label(message, 14, INK);
        error.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(error);
        FrameLayout button = action(label(caption, 15, INK), click);
        button.setContentDescription(caption);
        LayoutParams slot = new LayoutParams(-1, -2);
        slot.topMargin = dp(8);
        body.addView(button, slot);
    }

    private String errorText(Exception error) {
        if (error instanceof B6Client.Failure failure) return "HTTP " + failure.status + " · " + failure.code;
        return error.getMessage() == null ? getContext().getString(R.string.shell_logs_read_failed) : error.getMessage();
    }

    // List pagination and the selected turn have independent lifetimes.
    private final class Request {
        private int version;
        private Future<?> task;

        boolean busy() { return task != null; }

        void cancel() {
            version++;
            if (task != null) task.cancel(true);
            task = null;
        }

        <T> void start(Callable<T> read, Consumer<T> success, Consumer<Exception> failure) {
            cancel();
            int expected = version;
            task = workers.submit(() -> {
                try {
                    T result = read.call();
                    deliver(expected, () -> success.accept(result));
                } catch (Exception error) {
                    deliver(expected, () -> failure.accept(error));
                }
            });
        }

        private void deliver(int expected, Runnable result) {
            main.post(() -> {
                if (expected != version || !isAttachedToWindow()) return;
                task = null;
                result.run();
            });
        }
    }
}
