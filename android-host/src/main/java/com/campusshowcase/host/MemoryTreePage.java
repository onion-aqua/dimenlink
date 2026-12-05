package com.campusshowcase.host;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import org.json.JSONArray;
import org.json.JSONObject;

final class MemoryTreePage extends FrameLayout {
    private static final int INK = 0xff163b35;
    private static final int MUTED = 0xff49645c;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final String[] COLORS = {"#6BAEA0", "#8D87CB", "#D18B73", "#678FBF", "#B7925C"};
    private final Activity activity;
    private final GlassUi glass;
    private final B6Client client;
    private final String path, character, name, active;
    private final Runnable exit;
    private final Consumer<JSONObject> activate;
    private final Consumer<ChatTimeline.Row> media;
    private final ArrayDeque<SecondaryPage> pages = new ArrayDeque<>();
    private final SecondaryPage tree;
    private Dialog modal;
    private MemoryFlowCanvas flow;
    private LinearLayout flowPanel;
    private String shownRoute = "";
    private final HashMap<String, View> cards = new HashMap<>();
    private TextView selection;
    private String selected = "";
    private boolean mouse;
    private boolean continuing;
    private final Consumer<String> forkWorld;

    MemoryTreePage(Activity activity, GlassUi glass, B6Client client, String character, String name,
                   String active, Runnable exit, Consumer<JSONObject> activate, Consumer<ChatTimeline.Row> media) {
        this(activity, glass, client, character, name, active, exit, activate, media, checkpoint -> {});
    }

    MemoryTreePage(Activity activity, GlassUi glass, B6Client client, String character, String name,
                   String active, Runnable exit, Consumer<JSONObject> activate, Consumer<ChatTimeline.Row> media,
                   Consumer<String> forkWorld) {
        super(activity);
        this.activity = activity;
        this.glass = glass;
        this.client = client;
        this.character = character;
        this.name = name;
        this.active = active;
        this.exit = exit;
        this.activate = activate;
        this.media = media;
        this.forkWorld = forkWorld;
        path = "/v1/memory-trees/" + Uri.encode(character);
        tree = push(getContext().getString(R.string.shell_memory_tree));
        refresh(true);
    }

    private SecondaryPage push(String title) {
        var page = new SecondaryPage(activity, glass, title, this::back);
        if (!pages.isEmpty()) pages.peek().setVisibility(GONE);
        pages.push(page);
        addView(page, new LayoutParams(-1, -1));
        HostMotion.page(page);
        return page;
    }

    private void back() {
        if (!backWithinPage()) exit.run();
    }

    boolean backWithinPage() {
        if (modal != null) { modal.dismiss(); return true; }
        if (pages.size() == 1) return false;
        removeView(pages.pop());
        pages.peek().setVisibility(VISIBLE);
        return true;
    }

    @Override protected void onDetachedFromWindow() {
        if (modal != null) modal.dismiss();
        super.onDetachedFromWindow();
    }

    private void refresh() { refresh(false); }

    private void refresh(boolean firstRead) {
        if (flowPanel != null) tree.stage.removeView(flowPanel);
        tree.viewport.setVisibility(VISIBLE);
        tree.body.removeAllViews();
        if (firstRead) tree.startLoading(R.string.shell_memory_loading);
        TextView info = addText(tree.body, firstRead ? "" : getContext().getString(R.string.shell_memory_loading), 14, MUTED);
        request(path + (active.isEmpty() ? "" : "?active_branch=" + Uri.encode(active)), null, result -> {
            tree.finishLoading();
            JSONArray nodes = result.optJSONArray("nodes");
            if (nodes == null || nodes.length() == 0) {
                info.setText(getContext().getString(R.string.shell_memory_empty));
                return;
            }
            showFlow(nodes);
        }, problem -> {
            tree.finishLoading();
            info.setText(problem);
            tree.action(getContext().getString(R.string.shell_reload), () -> refresh(firstRead));
        });
    }

    private void showFlow(JSONArray nodes) {
        var items = new java.util.LinkedHashMap<String, JSONObject>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.optJSONObject(i);
            if (node != null) items.put(value(node, "id"), node);
        }
        var roots = new ArrayList<JSONObject>();
        for (JSONObject node : items.values())
            if (!items.containsKey(value(node, "parent_id"))) roots.add(node);
        if (roots.isEmpty()) return;

        if (!items.containsKey(shownRoute)) {
            JSONObject current = items.get(active);
            if (current == null) current = roots.get(0);
            while (items.containsKey(value(current, "parent_id"))) current = items.get(value(current, "parent_id"));
            shownRoute = value(current, "id");
        }

        tree.viewport.setVisibility(GONE);
        flowPanel = column();
        tree.stage.addView(flowPanel, 0, new FrameLayout.LayoutParams(-1, -1));
        var toolbar = new LinearLayout(activity);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        TextView routeTitle = new TextView(activity);
        glass.text(routeTitle, 14, INK);
        routeTitle.setSingleLine();
        routeTitle.setEllipsize(TextUtils.TruncateAt.END);
        routeTitle.setPadding(dp(12), 0, dp(8), 0);
        routeTitle.setGravity(Gravity.CENTER_VERTICAL);
        var route = glass.control(0xa2e6f3ef);
        route.addView(routeTitle, new FrameLayout.LayoutParams(-1, -1));
        toolbar.addView(route, new LinearLayout.LayoutParams(0, dp(48), 1));

        TextView reset = new TextView(activity);
        reset.setText(getContext().getString(R.string.shell_memory_reset_view));
        reset.setGravity(Gravity.CENTER);
        glass.text(reset, 13, INK);
        var resetButton = glass.control(0xa2e6f3ef);
        resetButton.addView(reset, new FrameLayout.LayoutParams(-1, -1));
        var resetSlot = new LinearLayout.LayoutParams(dp(82), dp(48));
        resetSlot.setMarginStart(dp(8));
        toolbar.addView(resetButton, resetSlot);
        resetButton.setOnClickListener(view -> flow.reset());
        flowPanel.addView(toolbar);

        flow = new MemoryFlowCanvas(activity, glass.dark);
        var field = glass.panel(22, glass.dark ? 0xd8213036 : 0xf1e9f4f1);
        field.setClipToOutline(true);
        field.addView(flow, new FrameLayout.LayoutParams(-1, -1));
        var fieldSlot = new LinearLayout.LayoutParams(-1, 0, 1);
        fieldSlot.topMargin = dp(8);
        fieldSlot.bottomMargin = dp(6);
        flowPanel.addView(field, fieldSlot);
        selection = addText(flowPanel, getContext().getString(R.string.shell_memory_gesture), 13, MUTED);
        selection.setPadding(dp(8), dp(7), dp(8), dp(8));
        selection.setMaxLines(2);
        selection.setEllipsize(TextUtils.TruncateAt.END);
        showRoute(items, shownRoute, routeTitle, roots.size());

        if (roots.size() > 1) route.setOnClickListener(view -> {
            var menu = new PopupMenu(activity, route);
            for (int i = 0; i < roots.size(); i++) {
                JSONObject root = roots.get(i);
                String id = value(root, "id");
                menu.getMenu().add(routeName(root, i + 1)).setOnMenuItemClickListener(item -> {
                    showRoute(items, id, routeTitle, roots.size());
                    return true;
                });
            }
            menu.show();
        });
        if (items.values().stream().anyMatch(node -> value(node, "status").equals("GENERATING")))
            action(flowPanel, "forward", getContext().getString(R.string.shell_memory_refresh_node), "", false, true, this::refresh);
        HostMotion.content(flowPanel);
    }

    private String routeName(JSONObject node, int index) {
        return value(node, "branch_name") + "  ·  " + formatTime(value(node, "created_at"))
                + (index > 0 ? "  (" + index + ")" : "");
    }

    private void showRoute(java.util.Map<String, JSONObject> items, String id, TextView routeTitle, int routeCount) {
        shownRoute = id;
        selected = "";
        cards.clear();
        selection.setText(getContext().getString(R.string.shell_memory_gesture));
        routeTitle.setText(value(items.get(id), "branch_name") + (routeCount > 1 ? "  ▾" : ""));
        var views = new HashMap<String, MemoryFlowCanvas.Node>();
        var children = new HashMap<String, List<JSONObject>>();
        for (JSONObject node : items.values())
            children.computeIfAbsent(value(node, "parent_id"), key -> new ArrayList<>()).add(node);
        var root = new MemoryFlowCanvas.Node(characterCard(), glass.dark ? 0xffa7d0c7 : 0xff477d74);
        var queue = new ArrayDeque<JSONObject>();
        queue.add(items.get(id));
        while (!queue.isEmpty()) {
            JSONObject node = queue.remove();
            String nodeId = value(node, "id");
            String parentId = value(node, "parent_id");
            boolean routeStart = nodeId.equals(value(node, "branch_id"));
            var card = new MemoryFlowCanvas.Node(nodeCard(node, routeStart), routeColor(node));
            views.put(nodeId, card);
            views.getOrDefault(parentId, root).children.add(card);
            List<JSONObject> next = children.get(nodeId);
            if (next != null) queue.addAll(next);
        }
        flow.show(root);
    }

    private View characterCard() {
        var tile = glass.panel(22, 0xe2c5e5dd);
        var row = column();
        row.setGravity(Gravity.CENTER);
        var avatar = new android.widget.ImageView(activity);
        var portrait = ModelContacts.find(character);
        avatar.setImageResource(portrait == null ? R.drawable.campus_chat_logo : portrait.portrait);
        avatar.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        var shape = new android.graphics.drawable.GradientDrawable();
        shape.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        shape.setColor(Color.WHITE);
        avatar.setBackground(shape);
        avatar.setClipToOutline(true);
        row.addView(avatar, new LinearLayout.LayoutParams(dp(29), dp(29)));
        TextView label = addText(row, name, 16, INK);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine();
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setTypeface(label.getTypeface(), android.graphics.Typeface.BOLD);
        tile.addView(row, new FrameLayout.LayoutParams(-1, -1));
        return tile;
    }

    private int routeColor(JSONObject node) {
        String color = value(node, "color");
        return Color.parseColor(color.matches("#[0-9A-Fa-f]{6}") ? color : COLORS[0]);
    }

    private View nodeCard(JSONObject node, boolean routeStart) {
        String id = value(node, "id");
        String state = value(node, "status");
        boolean current = state.equals("ACTIVE");
        boolean inherited = state.equals("INHERITED");
        String title = routeStart ? value(node, "branch_name") : value(node, "title");
        var tile = glass.panel(18, current ? 0xe3a6d8c9 : routeStart ? 0xdcc9e4e0 : 0xd6f1f8f7);
        var text = column();
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setPadding(dp(10), 0, dp(35), 0);
        TextView main = addText(text, title, 14, INK);
        main.setMaxLines(2);
        main.setEllipsize(TextUtils.TruncateAt.END);
        main.setTypeface(main.getTypeface(), android.graphics.Typeface.BOLD);
        TextView caption = addText(text, routeStart && !current ? getContext().getString(R.string.shell_memory_route_start) : status(state), 11, MUTED);
        caption.setSingleLine();
        caption.setEllipsize(TextUtils.TruncateAt.END);
        tile.addView(text, new FrameLayout.LayoutParams(-1, -1));
        var point = new View(activity);
        point.setBackgroundColor(routeColor(node));
        var pointSlot = new FrameLayout.LayoutParams(dp(3), dp(22), Gravity.START | Gravity.CENTER_VERTICAL);
        tile.addView(point, pointSlot);

        View more = new FrameLayout(activity);
        more.setContentDescription(getContext().getString(R.string.shell_memory_node_actions, title));
        more.setFocusable(true);
        ((FrameLayout) more).addView(glass.glyph("more", MUTED),
                new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.END | Gravity.CENTER_VERTICAL));
        var moreSlot = new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END | Gravity.CENTER_VERTICAL);
        moreSlot.setMarginEnd(dp(7));
        tile.addView(more, moreSlot);
        more.setOnClickListener(view -> openActions(id, null));
        tile.setOnClickListener(view -> selectNode(node, id));
        tile.setOnLongClickListener(view -> { openActions(id, null); return true; });
        tile.setOnContextClickListener(view -> { openActions(id, more); return true; });
        more.setOnContextClickListener(view -> { openActions(id, more); return true; });
        more.setTag("node-more");
        if (mouse) more.setAlpha(0f);
        View.OnHoverListener hover = (view, event) -> {
            if (event.getToolType(0) != MotionEvent.TOOL_TYPE_MOUSE) return false;
            if (!mouse) {
                mouse = true;
                for (View card : cards.values()) card.findViewWithTag("node-more").setAlpha(0f);
            }
            more.setAlpha(event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT ? 0f : 1f);
            return false;
        };
        tile.setOnHoverListener(hover);
        more.setOnHoverListener(hover);
        tile.setFocusable(true);
        if (inherited) point.setAlpha(.65f);
        HostMotion.press(tile);
        cards.put(id, tile);
        return tile;
    }

    private void selectNode(JSONObject node, String id) {
        if (id.equals(selected)) {
            withDetail(id, this::summary);
            return;
        }
        View previous = cards.get(selected);
        if (previous != null) previous.setForeground(null);
        selected = id;
        var outline = new android.graphics.drawable.GradientDrawable();
        outline.setColor(Color.TRANSPARENT);
        outline.setCornerRadius(dp(18));
        outline.setStroke(dp(2), routeColor(node));
        cards.get(id).setForeground(outline);
        selection.setText(value(node, "title") + " · " + value(node, "branch_name"));
        withDetail(id, detail -> {
            if (!id.equals(selected)) return;
            selection.setText(value(detail, "title") + " · " + value(detail, "branch_name") + "\n"
                    + formatTime(value(detail, "created_at")) + " · " + getContext().getString(R.string.shell_memory_message_count, detail.optInt("message_count")));
        });
    }

    private void withDetail(String id, Consumer<JSONObject> done) {
        request(nodePath(id), null, done, problem -> {
            selection.setVisibility(VISIBLE);
            selection.setText(problem);
        });
    }

    private String nodePath(String id) { return path + "/nodes/" + Uri.encode(id); }

    private void openActions(String id, View desktopAnchor) {
        withDetail(id, node -> {
            if (desktopAnchor == null) actionSheet(node);
            else desktopMenu(node, desktopAnchor);
        });
    }

    private void desktopMenu(JSONObject node, View anchor) {
        var popup = new PopupMenu(activity, anchor);
        boolean ready = node.optBoolean("can_fork");
        popup.getMenu().add(getContext().getString(R.string.shell_memory_continue)).setEnabled(ready).setOnMenuItemClickListener(item -> {
            confirm(node); return true;
        });
        popup.getMenu().add(getContext().getString(R.string.shell_memory_fork_new)).setEnabled(ready).setOnMenuItemClickListener(item -> {
            form(node); return true;
        });
        if (!checkpoint(node).isEmpty()) popup.getMenu().add("从此节点创建平行世界").setOnMenuItemClickListener(item -> {
            forkWorld.accept(checkpoint(node)); return true;
        });
        popup.getMenu().add(getContext().getString(R.string.shell_memory_view_summary)).setOnMenuItemClickListener(item -> { summary(node); return true; });
        popup.getMenu().add(getContext().getString(R.string.shell_memory_view_source)).setEnabled(node.optBoolean("source_available"))
                .setOnMenuItemClickListener(item -> { reader(node); return true; });
        if (node.optBoolean("can_retry")) popup.getMenu().add(getContext().getString(R.string.shell_memory_retry_generation)).setOnMenuItemClickListener(item -> {
            retry(node, selection); return true;
        });
        if (node.optBoolean("can_retry_summary")) popup.getMenu().add(getContext().getString(R.string.shell_memory_retry_summary)).setOnMenuItemClickListener(item -> {
            retrySummary(node, selection); return true;
        });
        popup.show();
    }

    private void actionSheet(JSONObject node) {
        LinearLayout box = sheet();
        addText(box, value(node, "title"), 21, INK);
        addText(box, value(node, "branch_name") + " · " + formatTime(value(node, "created_at")), 13, MUTED);
        addText(box, getContext().getString(R.string.shell_memory_node_counts, node.optInt("message_count"), node.optInt("descendant_count")), 13, MUTED);
        TextView preview = addText(box, preview(node), 14, INK);
        preview.setMaxLines(2);
        preview.setEllipsize(TextUtils.TruncateAt.END);
        addText(box, getContext().getString(R.string.shell_memory_node_id, value(node, "id")), 11, MUTED);
        boolean enabled = node.optBoolean("can_fork");
        sheetAction(box, "forward", getContext().getString(R.string.shell_memory_continue), getContext().getString(R.string.shell_memory_continue_hint), true, enabled, () -> confirm(node));
        sheetAction(box, "memoryTree", getContext().getString(R.string.shell_memory_fork_new), getContext().getString(R.string.shell_memory_fork_hint), false, enabled, () -> form(node));
        String worldCheckpoint = checkpoint(node);
        if (!worldCheckpoint.isEmpty()) sheetAction(box, "world", "从此节点创建平行世界", "保留原世界和角色路线",
                false, true, () -> forkWorld.accept(worldCheckpoint));
        sheetAction(box, "bookmark", getContext().getString(R.string.shell_memory_view_summary), getContext().getString(R.string.shell_memory_summary_hint), false, true, () -> summary(node));
        boolean source = node.optBoolean("source_available");
        sheetAction(box, "chat", getContext().getString(R.string.shell_memory_view_source), source ? getContext().getString(R.string.shell_memory_source_hint) : getContext().getString(R.string.shell_memory_source_missing),
                false, source, () -> reader(node));
        if (node.optBoolean("can_retry")) {
            TextView feedback = addText(box, "", 13, MUTED);
            action(box, "forward", getContext().getString(R.string.shell_memory_retry_generation), "", false, true, () -> retry(node, feedback));
        }
        if (node.optBoolean("can_retry_summary")) {
            TextView feedback = addText(box, "", 13, MUTED);
            action(box, "forward", getContext().getString(R.string.shell_memory_retry_summary), "", false, true, () -> retrySummary(node, feedback));
        }
        showSheet(box);
    }

    private static String checkpoint(JSONObject node) {
        var choices = node.optJSONArray("worldCheckpoints");
        var first = choices == null ? null : choices.optJSONObject(0);
        return first == null ? "" : first.optString("checkpointId");
    }

    private void sheetAction(LinearLayout box, String icon, String title, String detail, boolean primary,
                             boolean enabled, Runnable run) {
        action(box, icon, title, detail, primary, enabled, () -> { modal.dismiss(); run.run(); });
    }

    private LinearLayout sheet() {
        var box = column();
        box.setPadding(dp(16), dp(4), dp(16), dp(20));
        return box;
    }

    private void showSheet(LinearLayout body) {
        var dialog = new Dialog(activity);
        modal = dialog;
        var box = glass.panel(28, 0xf4edf5f3);
        var stack = column();
        var handle = new TextView(activity);
        handle.setText("━━━━");
        handle.setGravity(Gravity.CENTER);
        glass.text(handle, 13, MUTED);
        handle.setContentDescription(getContext().getString(R.string.shell_swipe_to_close));
        stack.addView(handle, new LinearLayout.LayoutParams(-1, dp(48)));
        var scroller = new ScrollView(activity) {
            @Override protected void onMeasure(int width, int height) {
                int max = Math.round(MemoryTreePage.this.getHeight() * .76f);
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST));
            }
        };
        scroller.setVerticalScrollBarEnabled(false);
        scroller.addView(body);
        stack.addView(scroller);
        box.addView(stack);
        handle.setOnTouchListener(new OnTouchListener() {
            private float start;
            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: start = event.getRawY(); return true;
                    case MotionEvent.ACTION_MOVE:
                        box.setTranslationY(Math.max(0, event.getRawY() - start)); return true;
                    case MotionEvent.ACTION_UP:
                        if (box.getTranslationY() > dp(64)) dialog.dismiss();
                        else box.animate().translationY(0).setDuration(160).start();
                        return true;
                    case MotionEvent.ACTION_CANCEL: box.setTranslationY(0); return true;
                    default: return false;
                }
            }
        });
        dialog.setContentView(box);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(value -> { if (modal == dialog) modal = null; });
        var window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        dialog.show();
        window.setLayout(Math.min(getWidth(), dp(640)), -2);
        box.post(() -> {
            box.setTranslationY(dp(70));
            box.setAlpha(.45f);
            box.animate().translationY(0).alpha(1f).setDuration(250).start();
        });
    }

    private void confirm(JSONObject node) {
        if (!node.optBoolean("will_fork")) {
            continueNode(node, false, selection);
            return;
        }
        LinearLayout box = sheet();
        addText(box, getContext().getString(R.string.shell_memory_confirm_fork_title), 21, INK);
        addText(box, getContext().getString(R.string.shell_memory_confirm_fork_hint), 15, MUTED);
        TextView feedback = addText(box, "", 13, MUTED);
        action(box, "forward", getContext().getString(R.string.shell_memory_fork_and_continue), "", true, true, () -> continueNode(node, true, feedback));
        action(box, "back", getContext().getString(R.string.shell_cancel), "", false, true, () -> modal.dismiss());
        showSheet(box);
    }

    private void continueNode(JSONObject node, boolean confirm, TextView feedback) {
        if (feedback == null || continuing) return;
        continuing = true;
        String requestId = UUID.randomUUID().toString();
        JSONObject payload = json("client_request_id", requestId, "confirm_fork", confirm);
        feedback.setVisibility(VISIBLE);
        feedback.setText(getContext().getString(R.string.shell_memory_restoring));
        request(nodePath(value(node, "id")) + "/continue", payload, result -> {
                    enterBranch(value(result, "branch_id"), feedback);
                },
                problem -> {
                    continuing = false;
                    feedback.setText(problem);
                }, confirm ? null : () -> confirm(jsonWithFork(node)));
    }

    private JSONObject jsonWithFork(JSONObject node) {
        try { return node.put("will_fork", true); }
        catch (org.json.JSONException e) { throw new IllegalStateException(e); }
    }

    private void enterBranch(String id, TextView feedback) {
        request("/v1/branches/" + Uri.encode(id), null, room -> {
            continuing = false;
            if (modal != null) modal.dismiss();
            activate.accept(room);
        }, problem -> {
            continuing = false;
            feedback.setText(problem);
        });
    }

    private void form(JSONObject node) {
        var page = push(getContext().getString(R.string.shell_memory_fork_new));
        String nodeId = value(node, "id");
        addText(page.body, getContext().getString(R.string.shell_memory_fork_location, value(node, "title"), value(node, "branch_name")), 14, MUTED);
        EditText branchName = input(page.body, getContext().getString(R.string.shell_memory_branch_name), 160, false);
        EditText description = input(page.body, getContext().getString(R.string.shell_memory_branch_description), 1000, true);
        addText(page.body, getContext().getString(R.string.shell_memory_route_color), 14, MUTED);
        var colors = new LinearLayout(activity);
        page.body.addView(colors);
        String[] captions = {getContext().getString(R.string.shell_memory_color_teal), getContext().getString(R.string.shell_memory_color_lilac), getContext().getString(R.string.shell_memory_color_orange), getContext().getString(R.string.shell_memory_color_blue), getContext().getString(R.string.shell_memory_color_gold)};
        String[] selectedColor = {COLORS[0]};
        var options = new ArrayList<TextView>();
        for (int i = 0; i < COLORS.length; i++) {
            String color = COLORS[i];
            var button = new TextView(activity);
            String caption = captions[i];
            button.setText(i == 0 ? "✓" : "●");
            button.setTextColor(Color.parseColor(color));
            button.setTextSize(24);
            button.setGravity(Gravity.CENTER);
            button.setContentDescription(caption);
            button.setSelected(i == 0);
            colors.addView(button, new LinearLayout.LayoutParams(0, dp(48), 1));
            options.add(button);
            button.setOnClickListener(view -> {
                selectedColor[0] = color;
                for (TextView option : options) {
                    option.setSelected(option == button);
                    option.setText(option == button ? "✓" : "●");
                }
            });
        }
        TextView feedback = addText(page.body, "", 13, MUTED);
        String requestId = UUID.randomUUID().toString();
        View[] save = new View[1];
        save[0] = action(page.body, "memoryTree", getContext().getString(R.string.shell_memory_create_branch), "", true, true, () -> {
            String title = branchName.getText().toString().trim();
            if (title.isEmpty()) { feedback.setText(getContext().getString(R.string.shell_memory_branch_name_required)); branchName.requestFocus(); return; }
            activity.getSystemService(android.view.inputmethod.InputMethodManager.class)
                    .hideSoftInputFromWindow(branchName.getWindowToken(), 0);
            save[0].setEnabled(false);
            request(path + "/branches", json("client_request_id", requestId, "fork_node_id", nodeId,
                    "branch_name", title, "branch_description", description.getText().toString(),
                    "branch_color", selectedColor[0]), result -> {
                if (pages.peek() != page) { refresh(); return; }
                feedback.setText(getContext().getString(R.string.shell_memory_branch_created));
                action(page.body, "chat", getContext().getString(R.string.shell_memory_enter_chat), "", true, true,
                        () -> enterBranch(value(result, "branch_id"), feedback));
                action(page.body, "memoryTree", getContext().getString(R.string.shell_memory_back_tree), "", false, true, () -> { back(); refresh(); });
            }, problem -> { feedback.setText(problem); save[0].setEnabled(true); });
        });
    }

    private void retry(JSONObject node, TextView feedback) {
        feedback.setVisibility(VISIBLE);
        feedback.setText(getContext().getString(R.string.shell_memory_retry_submitting));
        request("/v1/turns/" + Uri.encode(value(node, "id")) + "/retry", json("client_request_id",
                UUID.randomUUID().toString(), "expected_branch_revision", node.optInt("branch_revision")),
                result -> {
                    if (modal != null) modal.dismiss();
                    refresh();
                }, feedback::setText);
    }

    private void retrySummary(JSONObject node, TextView feedback) {
        feedback.setVisibility(VISIBLE);
        feedback.setText(getContext().getString(R.string.shell_memory_regenerating_summary));
        request(nodePath(value(node, "id")) + "/retry-summary", new JSONObject(), result -> {
            if (modal != null) modal.dismiss();
            refresh();
        }, feedback::setText);
    }

    private void summary(JSONObject node) {
        var page = push(getContext().getString(R.string.shell_memory_summary));
        addText(page.body, value(node, "title"), 22, INK);
        addText(page.body, value(node, "branch_name") + " · " + formatTime(value(node, "created_at")), 14, MUTED);
        if (!value(node, "branch_description").isEmpty()) addText(page.body, value(node, "branch_description"), 15, INK);
        section(page.body, getContext().getString(R.string.shell_summary), node.opt("summary"));
        if (node.optBoolean("can_generate_summary")) {
            TextView feedback = addText(page.body, "", 13, MUTED);
            action(page.body, "bookmark", getContext().getString(R.string.shell_memory_generate_summary), "", false, true, () -> retrySummary(node, feedback));
        }
        section(page.body, getContext().getString(R.string.shell_memory_events), node.opt("events"));
        section(page.body, getContext().getString(R.string.shell_memory_facts), node.opt("facts"));
        section(page.body, getContext().getString(R.string.shell_relationship_changes), node.opt("relationship_changes"));
        section(page.body, getContext().getString(R.string.shell_memory_emotions), node.opt("emotional_state"));
        section(page.body, getContext().getString(R.string.shell_memory_open_threads), node.opt("open_threads"));
        JSONObject snapshot = node.optJSONObject("state_snapshot");
        section(page.body, getContext().getString(R.string.shell_memory_snapshot), snapshot == null ? null : snapshot.opt("state"));
        if (snapshot != null && !snapshot.optBoolean("exact"))
            addText(page.body, getContext().getString(R.string.shell_memory_snapshot_only), 13, MUTED);
        if (snapshot != null && !snapshot.isNull("world")) section(page.body, getContext().getString(R.string.shell_memory_world_state), snapshot.opt("world"));
        if (node.optBoolean("source_available")) {
            section(page.body, getContext().getString(R.string.shell_memory_source_range), getContext().getString(R.string.shell_memory_readable_count, node.optInt("message_count")));
            TextView range = addText(page.body, value(node, "source_first") + "\n" + value(node, "source_last"), 12, MUTED);
            range.setTextIsSelectable(true);
            action(page.body, "chat", getContext().getString(R.string.shell_memory_jump_first), "", false, true, () -> reader(node));
        } else section(page.body, getContext().getString(R.string.shell_memory_source_range), getContext().getString(R.string.shell_memory_source_missing));
    }

    private void reader(JSONObject node) {
        var page = push(getContext().getString(R.string.shell_memory_original_chat));
        addText(page.body, value(node, "branch_name"), 19, INK);
        addText(page.body, getContext().getString(R.string.shell_memory_read_only), 13, MUTED);
        EditText jump = input(page.body, getContext().getString(R.string.shell_message_id), 36, false);
        var messages = column();
        action(page.body, "forward", getContext().getString(R.string.shell_memory_jump_message), "", false, true, () ->
                readPage(page, messages, node, 0, jump.getText().toString().trim()));
        action(page.body, "chat", getContext().getString(R.string.shell_memory_start_first), "", false, true, () -> readPage(page, messages, node, 0, ""));
        page.body.addView(messages);
        readPage(page, messages, node, 0, value(node, "source_first"));
    }

    private void readPage(SecondaryPage page, LinearLayout messages, JSONObject node, int offset, String jump) {
        messages.removeAllViews();
        TextView feedback = addText(messages, getContext().getString(R.string.shell_memory_loading_original), 13, MUTED);
        String url = nodePath(value(node, "id")) + "/conversation?offset=" + offset
                + (jump.isEmpty() ? "" : "&jump=" + Uri.encode(jump));
        request(url, null, result -> {
            if (pages.peek() != page) return;
            messages.removeAllViews();
            if (!result.isNull("previous_offset")) action(messages, "chat", getContext().getString(R.string.shell_previous_page), "", false, true,
                    () -> readPage(page, messages, node, result.optInt("previous_offset"), ""));
            JSONArray items = result.optJSONArray("items");
            for (int i = 0; items != null && i < items.length(); i++) {
                JSONObject message = items.optJSONObject(i);
                var tile = glass.panel(18, 0xa2ffffff);
                var content = column();
                content.setPadding(dp(10), dp(6), dp(10), dp(6));
                boolean own = value(message, "role").equals("user");
                addText(content, (own ? getContext().getString(R.string.shell_speaker_me) : value(message, "role").equals("assistant") ? name : getContext().getString(R.string.shell_speaker_system))
                        + " · " + formatTime(value(message, "created_at")), 13, MUTED);
                addText(content, message.optBoolean("unavailable") ? getContext().getString(R.string.shell_memory_message_missing)
                        : value(message, "content"), 15, INK);
                JSONObject data = message.optJSONObject("presentation");
                if (data != null && !data.optString("kind", "text").equals("text")) {
                    String kind = data.optString("kind");
                    String label = data.optString("name", data.optString("displayText", getContext().getString(R.string.shell_view_attachment)));
                    var row = new ChatTimeline.Row(value(message, "id"), own ? ChatTimeline.Kind.USER : ChatTimeline.Kind.REPLY,
                            label, "", value(message, "id"), "", "", 0, kind, data.optLong("durationMs"),
                            data.optString("name"), data.optString("localKey"), data.optString("localPath"), null);
                    action(content, "chevron", label, "", false, true, () -> media.accept(row));
                }
                tile.addView(content);
                var slot = new LinearLayout.LayoutParams(-1, -2);
                slot.bottomMargin = dp(8);
                messages.addView(tile, slot);
                if (value(message, "id").equals(jump)) tile.setSelected(true);
            }
            if (!result.isNull("next_offset")) action(messages, "chat", getContext().getString(R.string.shell_next_page), "", false, true,
                    () -> readPage(page, messages, node, result.optInt("next_offset"), ""));
            if (!jump.isEmpty() && messages.getChildCount() > 0) {
                View firstMessage = messages.getChildAt(result.isNull("previous_offset") ? 0 : 1);
                if (firstMessage != null) firstMessage.post(() -> firstMessage.requestRectangleOnScreen(
                        new android.graphics.Rect(0, 0, firstMessage.getWidth(), firstMessage.getHeight()), false));
            }
        }, feedback::setText);
    }

    private void section(LinearLayout body, String title, Object data) {
        addText(body, title, 16, INK);
        String content = readable(data);
        addText(body, content.isBlank() ? getContext().getString(R.string.shell_memory_no_saved_content) : content, 14, MUTED);
    }

    private String preview(JSONObject node) {
        String content = readable(node.opt("summary"));
        if (content.isBlank()) content = readable(node.opt("facts"));
        return content.isBlank() ? getContext().getString(R.string.shell_memory_no_preview) : content;
    }

    private String readable(Object data) {
        if (data == null || data == JSONObject.NULL) return "";
        if (data instanceof JSONArray rows) {
            var lines = new ArrayList<String>();
            for (int i = 0; i < rows.length(); i++) {
                String line = readable(rows.opt(i));
                if (!line.isBlank()) lines.add(line);
            }
            return TextUtils.join("\n", lines);
        }
        if (data instanceof JSONObject values) {
            if (values.has("text")) return value(values, "text");
            var lines = new ArrayList<String>();
            var keys = values.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                String content = readable(values.opt(key));
                if (!content.isBlank()) lines.add(key.equals("completed_interactions") ? getContext().getString(R.string.shell_memory_completed_interactions, content) : content);
            }
            return TextUtils.join("\n", lines);
        }
        return data.toString();
    }

    private EditText input(LinearLayout parent, String hint, int max, boolean multiline) {
        var view = new EditText(activity);
        view.setHint(hint);
        view.setInputType(InputType.TYPE_CLASS_TEXT | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        if (!multiline) view.setSingleLine(true);
        else view.setMinLines(2);
        view.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        view.setMinHeight(dp(48));
        GlassInput.style(view, glass);
        glass.text(view, 16, INK);
        view.setHintTextColor(glass.ink(MUTED));
        view.setPadding(dp(12), dp(8), dp(12), dp(8));
        var slot = new LinearLayout.LayoutParams(-1, -2);
        slot.bottomMargin = dp(8);
        parent.addView(view, slot);
        return view;
    }

    private View action(LinearLayout parent, String icon, String title, String description, boolean primary,
                        boolean enabled, Runnable run) {
        var tile = glass.control(primary ? 0xc5a3dbc7 : 0xa2ffffff);
        var row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(6), dp(10), dp(6));
        row.setMinimumHeight(dp(48));
        row.addView(glass.glyph(icon, INK), new LinearLayout.LayoutParams(dp(22), dp(22)));
        var column = column();
        column.setPadding(dp(10), 0, 0, 0);
        addText(column, title, 16, INK);
        if (!description.isEmpty()) addText(column, description, 12, MUTED);
        row.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
        tile.addView(row);
        var slot = new LinearLayout.LayoutParams(-1, -2);
        slot.topMargin = dp(8);
        parent.addView(tile, slot);
        tile.setOnClickListener(view -> run.run());
        tile.setEnabled(enabled);
        tile.setFocusable(enabled);
        tile.setAlpha(enabled ? 1f : .58f);
        HostMotion.press(tile);
        return tile;
    }

    private TextView addText(LinearLayout parent, String text, int size, int color) {
        var label = new TextView(activity);
        label.setText(text);
        glass.text(label, size, color);
        label.setPadding(0, dp(2), 0, dp(2));
        parent.addView(label, new LinearLayout.LayoutParams(-1, -2));
        return label;
    }

    private LinearLayout column() {
        var result = new LinearLayout(activity);
        result.setOrientation(LinearLayout.VERTICAL);
        return result;
    }

    private void request(String url, JSONObject body, Consumer<JSONObject> success, Consumer<String> failure) {
        request(url, body, success, failure, null);
    }

    private void request(String url, JSONObject body, Consumer<JSONObject> success,
                         Consumer<String> failure, Runnable confirmFork) {
        if (client == null) { post(() -> failure.accept(getContext().getString(R.string.shell_memory_service_required))); return; }
        new Thread(() -> {
            try {
                JSONObject reply = client.json(url, body);
                activity.runOnUiThread(() -> { if (isAttachedToWindow()) success.accept(reply); });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (!isAttachedToWindow()) return;
                    failure.accept(problem(error));
                    if (confirmFork != null && error instanceof B6Client.Failure server
                            && "memory_fork_confirmation_required".equals(server.code)) confirmFork.run();
                });
            }
        }, "memory-tree-request").start();
    }

    private String problem(Exception failure) {
        if (!(failure instanceof B6Client.Failure error)) return getContext().getString(R.string.shell_connection_failed_retry);
        return switch (error.code) {
            case "memory_fork_confirmation_required" -> getContext().getString(R.string.shell_memory_fork_required);
            case "memory_node_not_ready" -> getContext().getString(R.string.shell_memory_node_not_ready);
            case "memory_node_not_found" -> getContext().getString(R.string.shell_memory_node_not_found);
            case "memory_source_unavailable", "source_deleted" -> getContext().getString(R.string.shell_memory_source_message_missing);
            case "branch_busy" -> getContext().getString(R.string.shell_memory_branch_busy);
            case "invalid_request" -> getContext().getString(R.string.shell_invalid_input);
            default -> getContext().getString(R.string.shell_memory_operation_failed);
        };
    }

    private String status(String key) {
        return switch (key) {
            case "ACTIVE" -> getContext().getString(R.string.shell_memory_active);
            case "INHERITED" -> getContext().getString(R.string.shell_memory_inherited);
            case "GENERATING" -> getContext().getString(R.string.shell_memory_generating);
            case "GENERATION_FAILED" -> getContext().getString(R.string.shell_generation_failed);
            case "SOURCE_UNAVAILABLE" -> getContext().getString(R.string.shell_memory_source_unavailable);
            default -> getContext().getString(R.string.shell_completed);
        };
    }

    private static String formatTime(String value) {
        try { return OffsetDateTime.parse(value).atZoneSameInstant(ZoneId.systemDefault()).format(TIME); }
        catch (java.time.DateTimeException ignored) { return value; }
    }

    private static String value(JSONObject data, String key) { return data.isNull(key) ? "" : data.optString(key); }

    private static JSONObject json(Object... values) {
        var result = new JSONObject();
        try {
            for (int i = 0; i < values.length; i += 2) result.put((String) values[i], values[i + 1]);
        } catch (org.json.JSONException e) { throw new IllegalArgumentException(e); }
        return result;
    }

    private int dp(float size) { return Math.round(size * getResources().getDisplayMetrics().density); }
}
