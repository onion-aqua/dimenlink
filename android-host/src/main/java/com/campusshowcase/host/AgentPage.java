package com.campusshowcase.host;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.TextView;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

final class AgentPage extends SettingsSubpage {
    static final int PICK_SKILL = 85;
    enum Section {
        SETTINGS(R.string.shell_settings_agent), TASKS(R.string.shell_agent_tasks),
        TASK(R.string.shell_agent_task_details), SEARCH(R.string.shell_agent_search),
        SKILLS(R.string.shell_agent_skills), MCP(R.string.shell_agent_mcp), LINUX(R.string.shell_agent_linux),
        FILES(R.string.shell_agent_files), ROLE(R.string.shell_agent_role);

        final int title;
        Section(int title) { this.title = title; }
    }

    private final Activity activity;
    private final GlassUi glass;
    private final PhoneAgent agent;
    private final Section section;
    private final Consumer<Section> navigate;
    private final Consumer<String> openTask;
    private final Runnable llm;
    private final Runnable terminal;
    private final String taskId, owner, ownerName;
    private TextView feedback, mcpCount;
    private String lastTask;
    private boolean busy;
    private AgentHttp.Control connection;
    private final Runnable poll = this::renderTask;

    AgentPage(Activity activity, GlassUi glass, PhoneAgent agent, Section section, String taskId,
              String owner, String ownerName, Runnable back, Consumer<Section> navigate,
              Consumer<String> openTask, Runnable llm, Runnable terminal) {
        super(activity, glass, activity.getString(section == Section.TASKS && !owner.isEmpty() ? R.string.shell_agent_history : section.title), back);
        this.activity = activity;
        this.glass = glass;
        this.agent = agent;
        this.section = section;
        this.taskId = taskId;
        this.owner = owner;
        this.ownerName = ownerName;
        this.navigate = navigate;
        this.openTask = openTask;
        this.llm = llm;
        this.terminal = terminal;
        if (section != Section.TASK) render();
    }

    private void render() {
        body.removeAllViews();
        feedback = null;
        try {
            switch (section) {
                case SETTINGS -> settings();
                case TASKS -> tasks();
                case SEARCH -> search();
                case SKILLS -> skills();
                case MCP -> mcp();
                case LINUX -> linux();
                case FILES -> files();
                case ROLE -> roleCapabilities();
                default -> { }
            }
        } catch (Exception error) { status(PhoneAgent.error(error)); }
    }

    private void settings() {
        action(getContext().getString(R.string.shell_agent_tasks), () -> navigate.accept(Section.TASKS));
        action(getContext().getString(R.string.shell_llm_settings), llm);
        action(getContext().getString(R.string.shell_agent_search) + " · "
                + getContext().getString(agent.settings.getBoolean("search", false) ? R.string.shell_enabled : R.string.shell_disabled),
                () -> navigate.accept(Section.SEARCH));
        action(getContext().getString(R.string.shell_agent_skills), () -> navigate.accept(Section.SKILLS));
        action(getContext().getString(R.string.shell_agent_mcp), () -> navigate.accept(Section.MCP));
        action(getContext().getString(R.string.shell_agent_linux_optional), () -> navigate.accept(Section.LINUX));
        caption(getContext().getString(R.string.shell_agent_local_hint), false);
    }

    private void tasks() throws Exception {
        if (owner.isEmpty()) {
            var goal = field(getContext().getString(R.string.shell_agent_goal), "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            goal.setMinLines(3);
            action(getContext().getString(R.string.shell_agent_start), () -> {
                hideKeyboard();
                try { openTask.accept(agent.start(goal.getText().toString())); }
                catch (Exception error) { status(PhoneAgent.error(error)); }
            });
        } else {
            caption(ownerName, true);
            action(getContext().getString(R.string.shell_agent_role), () -> navigate.accept(Section.ROLE));
            action(getContext().getString(R.string.shell_agent_files), () -> navigate.accept(Section.FILES));
        }
        caption(getContext().getString(R.string.shell_agent_recent_tasks), true);
        var tasks = agent.tasks(owner);
        if (tasks.length() == 0) caption(getContext().getString(R.string.shell_agent_empty_tasks), false);
        for (int i = tasks.length() - 1; i >= 0; i--) {
            JSONObject row = tasks.getJSONObject(i);
            String id = row.getString("id");
            JSONObject task = agent.task(id);
            String role = owner.isEmpty() && !task.optString("character_id").isEmpty()
                    ? task.optString("character_name") + " · " : "";
            action(role + label(task.optString("status")) + " · " + PhoneAgent.bound(task.getString("goal"), 54),
                    () -> openTask.accept(id));
        }
    }

    private void renderTask() {
        if (!isAttachedToWindow()) return;
        try {
            JSONObject task = agent.task(taskId);
            if (task == null || !owner.isEmpty() && !owner.equals(task.optString("character_id"))) {
                status(getContext().getString(R.string.shell_agent_task_unavailable));
                return;
            }
            boolean running = "running".equals(task.optString("status"));
            if (!task.toString().equals(lastTask)) {
                lastTask = task.toString();
                body.removeAllViews();
                feedback = null;
                caption(label(task.optString("status")), true);
                if (!task.optString("character_name").isEmpty()) caption(task.optString("character_name"), false);
                caption(task.optString("goal"), false);
                if (task.has("skill")) caption("Skill · " + task.optString("skill"), false);
                if (running) action(getContext().getString(R.string.shell_agent_stop), () -> {
                    agent.stop(taskId);
                    status(getContext().getString(R.string.shell_agent_stopping));
                });
                JSONArray plan = task.getJSONArray("plan");
                if (plan.length() > 0) {
                    caption(getContext().getString(R.string.shell_agent_plan), true);
                    for (int i = 0; i < plan.length(); i++) caption((i + 1) + ". " + plan.getString(i), false);
                }
                if (task.has("answer")) {
                    caption(getContext().getString(R.string.shell_agent_result), true);
                    caption(task.getString("answer"), false).setTextIsSelectable(true);
                }
                if (task.has("error")) status(task.getString("error"));
                JSONArray sources = task.getJSONArray("sources");
                if (sources.length() > 0) caption(getContext().getString(R.string.shell_agent_sources), true);
                for (int i = 0; i < sources.length(); i++) {
                    var source = sources.getJSONObject(i);
                    String url = source.getString("url");
                    action(source.optString("title", url), () -> launch(url));
                }
                JSONArray events = task.getJSONArray("events");
                if (events.length() > 0) caption(getContext().getString(R.string.shell_agent_tool_calls), true);
                for (int i = 0; i < events.length(); i++) {
                    var event = events.getJSONObject(i);
                    String title = event.optString("tool") + " · " + label(event.optString("status"));
                    var detail = caption("", false);
                    body.removeView(detail);
                    action(title, () -> detail.setVisibility(detail.getVisibility() == VISIBLE ? GONE : VISIBLE));
                    String arguments = event.has("arguments") ? event.optString("arguments") + "\n\n" : "";
                    detail.setText(arguments + event.optString("result"));
                    detail.setTextIsSelectable(true);
                    detail.setVisibility(GONE);
                    body.addView(detail);
                }
            }
            if (running) postDelayed(poll, 700);
        } catch (Exception error) { status(PhoneAgent.error(error)); }
    }

    private String label(String status) {
        return switch (status) {
            case "running" -> getContext().getString(R.string.shell_in_progress);
            case "completed" -> getContext().getString(R.string.shell_completed);
            case "cancelled" -> getContext().getString(R.string.shell_stopped);
            case "interrupted" -> getContext().getString(R.string.shell_interrupted);
            default -> getContext().getString(R.string.shell_failed);
        };
    }

    private void search() {
        var search = toggle(getContext().getString(R.string.shell_agent_enable_search), agent.settings.getBoolean("search", false));
        search.setOnCheckedChangeListener((view, checked) ->
                agent.settings.edit().putBoolean("search", checked).apply());
        caption(getContext().getString(R.string.shell_agent_search_hint), false);
    }

    private void skills() throws Exception {
        action(getContext().getString(R.string.shell_agent_skill_import), () -> {
            var intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            activity.startActivityForResult(intent, PICK_SKILL);
        });
        caption(getContext().getString(R.string.shell_agent_skill_hint), false);
        String selected = agent.settings.getString("skill", "");
        var entries = agent.skills();
        if (entries.length() == 0) caption(getContext().getString(R.string.shell_agent_skill_empty), false);
        if (!selected.isEmpty()) action(getContext().getString(R.string.shell_agent_skill_clear), () -> { agent.selectSkill(""); render(); });
        for (int i = 0; i < entries.length(); i++) {
            JSONObject skill = entries.getJSONObject(i);
            String id = skill.getString("id");
            if (id.equals(selected)) {
                caption(getContext().getString(R.string.shell_agent_skill_active, skill.getString("name")), true);
                action(getContext().getString(R.string.shell_agent_skill_remove), () -> { agent.removeSkill(id); render(); });
            } else action(getContext().getString(R.string.shell_agent_skill_use, skill.getString("name")), () -> { agent.selectSkill(id); render(); });
        }
    }

    void picked(Uri uri) {
        if (section != Section.SKILLS || uri == null) return;
        String name = uri.getLastPathSegment();
        try (var cursor = activity.getContentResolver().query(uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        } catch (RuntimeException ignored) { }
        if (name == null || !name.toLowerCase(java.util.Locale.ROOT).endsWith(".md")) {
            status(getContext().getString(R.string.shell_agent_skill_pick));
            return;
        }
        try (var input = activity.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new java.io.IOException(getContext().getString(R.string.shell_file_read_failed));
            String source = new String(CharacterCardFile.read(input, 96000), StandardCharsets.UTF_8);
            agent.importSkill(name, source);
            render();
            status(getContext().getString(R.string.shell_agent_skill_imported));
        } catch (Exception error) { status(PhoneAgent.error(error)); }
    }

    private void mcp() throws Exception {
        String saved = agent.settings.getString("mcp", "");
        caption(getContext().getString(R.string.shell_agent_mcp_hint), false);
        var address = field(getContext().getString(R.string.shell_agent_mcp_address), saved, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        var token = secretField(getContext().getString(R.string.shell_agent_mcp_token), !agent.secret("mcp").isEmpty());
        action(getContext().getString(R.string.shell_agent_mcp_connect), () -> {
            if (busy) return;
            hideKeyboard();
            String url = address.getText().toString().trim();
            String entered = token.getText().toString().trim();
            try {
                AgentHttp.endpoint(url, true);
                String key = entered.isEmpty() && url.equals(saved) ? agent.secret("mcp") : entered;
                discover(() -> {
                    var server = new AgentMcp(AgentHttp.endpoint(url, true), key, connection);
                    server.connect();
                    return server.tools();
                }, tools -> {
                    try {
                        agent.saveMcp(url, entered);
                        render();
                        mcpTools(tools);
                    } catch (Exception error) { status(PhoneAgent.error(error)); }
                });
            } catch (Exception error) { status(PhoneAgent.error(error)); }
        });
        if (!saved.isEmpty()) {
            mcpCount = caption(mcpCountLabel(), false);
            action(getContext().getString(R.string.shell_agent_mcp_disconnect), () -> {
                if (busy) return;
                agent.disconnectMcp();
                render();
            });
        }
    }

    private String mcpCountLabel() {
        return getContext().getString(R.string.shell_agent_tools_count,
                agent.settings.getStringSet("mcp_tools", java.util.Collections.emptySet()).size());
    }

    private void mcpTools(JSONArray items) {
        caption(getContext().getString(R.string.shell_agent_tools_available), true);
        boolean any = false;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null || !PhoneAgent.readonly(item)) continue;
            any = true;
            String name = item.optString("name");
            var toggle = LiquidControls.toggle(activity, glass);
            toggle.setText(name);
            styleSettingToggle(toggle);
            toggle.setChecked(agent.settings.getStringSet("mcp_tools", java.util.Set.of()).contains(name));
            toggle.setOnCheckedChangeListener((view, checked) -> {
                var selected = new HashSet<>(agent.settings.getStringSet("mcp_tools", java.util.Set.of()));
                if (checked) selected.add(name);
                else selected.remove(name);
                agent.settings.edit().putStringSet("mcp_tools", selected).apply();
                mcpCount.setText(mcpCountLabel());
            });
            addSettingCard(body, toggle);
            String description = PhoneAgent.bound(item.optString("description"), 260);
            if (!description.isEmpty()) caption(description, false);
        }
        if (!any) caption(getContext().getString(R.string.shell_agent_no_readonly_tools), false);
    }

    private void linux() {
        action(getContext().getString(R.string.terminal_title), terminal);
        caption(agent.settings.getBoolean("linux", false) ? getContext().getString(R.string.shell_agent_linux_enabled) : getContext().getString(R.string.shell_agent_linux_disabled), true);
        caption(getContext().getString(R.string.shell_agent_linux_hint), false);
        action(getContext().getString(R.string.shell_agent_termux_download), () -> launch("https://f-droid.org/packages/com.termux/"));
        action(getContext().getString(R.string.shell_agent_linux_copy), () -> {
            try {
                var clipboard = activity.getSystemService(ClipboardManager.class);
                var clip = ClipData.newPlainText(getContext().getString(R.string.shell_agent_linux_clip), agent.linuxSetup());
                var metadata = new android.os.PersistableBundle();
                metadata.putBoolean("android.content.extra.IS_SENSITIVE", true);
                clip.getDescription().setExtras(metadata);
                clipboard.setPrimaryClip(clip);
                status(getContext().getString(R.string.shell_agent_linux_copied));
            } catch (Exception error) { status(PhoneAgent.error(error)); }
        });
        action(getContext().getString(R.string.shell_agent_termux_open), () -> {
            Intent intent = activity.getPackageManager().getLaunchIntentForPackage("com.termux");
            if (intent == null) status(getContext().getString(R.string.shell_agent_termux_required));
            else activity.startActivity(intent);
        });
        action(getContext().getString(R.string.shell_agent_linux_enable), () -> discover(() -> agent.discover(true, connection), tools -> {
            if (tools.length() == 0) { status(getContext().getString(R.string.shell_agent_linux_no_tools)); return; }
            agent.settings.edit().putBoolean("linux", true).apply();
            render();
            status(getContext().getString(R.string.shell_agent_linux_enabled));
        }));
        if (agent.settings.getBoolean("linux", false)) action(getContext().getString(R.string.shell_agent_linux_disable), () -> {
            agent.settings.edit().putBoolean("linux", false).apply();
            render();
        });
    }

    private void roleCapabilities() throws Exception {
        caption(ownerName, true);
        roleToggle(getContext().getString(R.string.shell_agent_role_tasks), "enabled");
        caption(getContext().getString(R.string.shell_agent_role_hint), false);
        caption(getContext().getString(R.string.shell_tools), true);
        roleToggle(getContext().getString(R.string.shell_agent_role_search), "search");
        roleToggle(getContext().getString(R.string.shell_agent_role_mcp), "mcp");
        roleToggle(getContext().getString(R.string.shell_agent_role_linux), "linux");
        roleToggle(getContext().getString(R.string.shell_agent_role_linux_write), "linux_write");
        String endpoint = agent.settings.getString("mcp", "");
        var configuredTools = agent.settings.getStringSet("mcp_tools", java.util.Collections.emptySet());
        if (!endpoint.isEmpty() && !configuredTools.isEmpty()) {
            caption(getContext().getString(R.string.shell_agent_mcp_tools), true);
            for (String tool : new java.util.TreeSet<>(configuredTools)) {
                var toggle = toggle(tool, agent.characterMcpTool(owner, endpoint, tool));
                toggle.setOnCheckedChangeListener((view, checked) ->
                        agent.setCharacterMcpTool(owner, endpoint, tool, checked));
            }
        }

        caption(getContext().getString(R.string.shell_agent_role_skill), true);
        String selected = agent.characterSkill(owner);
        skillOption(getContext().getString(R.string.shell_agent_follow_global), null, selected);
        skillOption(getContext().getString(R.string.shell_agent_no_skill), "", selected);
        JSONArray entries = agent.skills();
        boolean available = selected == null || selected.isEmpty();
        for (int i = 0; i < entries.length(); i++) {
            JSONObject item = entries.getJSONObject(i);
            String id = item.getString("id");
            if (id.equals(selected)) available = true;
            skillOption(item.getString("name"), id, selected);
        }
        if (!available) caption(getContext().getString(R.string.shell_agent_skill_missing), false);
    }

    private void roleToggle(String title, String option) {
        var toggle = toggle(title, agent.characterOption(owner, option));
        toggle.setOnCheckedChangeListener((view, checked) -> agent.setCharacterOption(owner, option, checked));
    }

    private android.widget.CompoundButton toggle(String title, boolean checked) {
        var toggle = LiquidControls.toggle(activity, glass);
        toggle.setText(title);
        toggle.setChecked(checked);
        styleSettingToggle(toggle);
        addSettingCard(body, toggle);
        return toggle;
    }

    private void skillOption(String label, String id, String selected) {
        boolean active = java.util.Objects.equals(id, selected);
        action(active ? getContext().getString(R.string.shell_selected_format, label) : label, () -> {
            if (active) return;
            agent.setCharacterSkill(owner, id);
            render();
        });
    }

    private void files() {
        caption(ownerName, true);
        action(getContext().getString(R.string.shell_agent_workspace_read), () -> discover(() -> agent.workspaceFiles(owner, null, connection).getJSONArray("files"),
                entries -> {
                    body.removeAllViews();
                    feedback = null;
                    caption(ownerName, true);
                    action(getContext().getString(R.string.shell_agent_workspace_refresh), this::render);
                    if (entries.length() == 0) caption(getContext().getString(R.string.shell_agent_workspace_empty), false);
                    for (int i = 0; i < entries.length(); i++) {
                        JSONObject entry = entries.optJSONObject(i);
                        if (entry == null) continue;
                        String filename = entry.optString("name");
                        action(filename, () -> openFile(filename));
                    }
                }));
    }

    private void openFile(String filename) {
        discover(() -> new JSONArray().put(agent.workspaceFiles(owner, filename, connection)), result -> {
            body.removeAllViews();
            feedback = null;
            action(getContext().getString(R.string.shell_agent_workspace_back), this::render);
            caption(filename, true);
            var entry = result.optJSONObject(0);
            if (entry != null) caption(entry.optString("text"), false).setTextIsSelectable(true);
        });
    }

    private interface Discover { JSONArray run() throws Exception; }

    private void discover(Discover request, Consumer<JSONArray> result) {
        if (busy) return;
        busy = true;
        connection = new AgentHttp.Control();
        var connected = connection;
        status(getContext().getString(R.string.shell_connecting));
        new Thread(() -> {
            try {
                JSONArray tools = request.run();
                activity.runOnUiThread(() -> {
                    if (connected != connection || !isAttachedToWindow()) return;
                    busy = false;
                    status(getContext().getString(R.string.shell_connection_success));
                    result.accept(tools);
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (connected != connection || !isAttachedToWindow()) return;
                    busy = false;
                    status(PhoneAgent.error(error));
                });
            }
        }, "agent-connect").start();
    }

    private void launch(String url) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return;
        try { activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (android.content.ActivityNotFoundException error) { status(getContext().getString(R.string.shell_browser_unavailable)); }
    }

    private EditText secretField(String label, boolean stored) {
        var edit = field(label, "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        if (stored) edit.setHint(getContext().getString(R.string.shell_stored_hint));
        return edit;
    }

    private EditText field(String label, String value, int type) {
        caption(label, true);
        var edit = new EditText(activity);
        edit.setInputType(type);
        edit.setHint(label);
        edit.setText(value);
        edit.setMinHeight(dp(48));
        glass.text(edit, 15, 0xff163b35);
        GlassInput.style(edit, glass);
        edit.setPadding(dp(12), dp(10), dp(12), dp(10));
        var layout = new LayoutParams(-1, -2);
        layout.bottomMargin = dp(10);
        body.addView(edit, layout);
        return edit;
    }

    private TextView caption(String text, boolean heading) {
        var view = new TextView(activity);
        view.setText(text);
        glass.text(view, heading ? 15 : 13, heading ? 0xff163b35 : 0xff45635b);
        if (heading) view.setTypeface(view.getTypeface(), android.graphics.Typeface.BOLD);
        view.setPadding(dp(10), dp(6), dp(10), dp(7));
        body.addView(view);
        return view;
    }

    private void status(String text) {
        if (feedback == null) {
            feedback = caption("", false);
            feedback.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        }
        feedback.setText(text);
    }

    private void hideKeyboard() {
        activity.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getWindowToken(), 0);
        body.clearFocus();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (section == Section.TASK) post(poll);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(poll);
        if (connection != null) {
            var activeConnection = connection;
            activeConnection.requestCancel();
            new Thread(activeConnection::cancel, "agent-connect-cancel").start();
        }
        super.onDetachedFromWindow();
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}

