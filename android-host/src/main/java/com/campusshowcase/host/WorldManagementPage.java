package com.campusshowcase.host;

import android.app.Activity;
import android.app.Dialog;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.UUID;
import java.util.function.Consumer;

final class WorldManagementPage {
    private static final int CHECKPOINTS_PER_PAGE = 20;
    interface Operation { void run(PhoneStore store) throws Exception; }
    interface Host {
        void run(boolean checkpointBoundary, Operation action, Runnable complete);
        void switchTo(String world);
        void backup(boolean restore);
    }

    private final Activity activity;
    private final GlassUi glass;
    private final GlassScene liveMap;
    private final LivingWorld living;
    private final Host host;
    private final String active;
    private Dialog dialog;
    private LinearLayout body;
    private final DateTimeFormatter date = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    WorldManagementPage(Activity activity, GlassUi glass, LivingWorld living, GlassScene liveMap, Host host) {
        this.activity = activity;
        this.glass = glass;
        this.living = living;
        this.liveMap = liveMap;
        this.host = host;
        active = WorldScope.capture(activity).worldId();
    }

    void open() {
        show("世界时间线");
        try (var store = new PhoneStore(activity)) {
            var registry = new WorldRegistry(activity, store);
            var worlds = registry.entries();
            var entries = new HashMap<String, WorldRegistry.Entry>();
            for (var world : worlds) entries.put(world.id(), world);
            for (var world : worlds) {
                int depth = 0;
                for (String parent = world.parent(); entries.containsKey(parent) && depth < 4; depth++)
                    parent = entries.get(parent).parent();
                String state = world.id().equals(active) ? " · 当前" : world.archived() ? " · 已归档" : "";
                String from = entries.containsKey(world.parent()) ? "\n源自 " + entries.get(world.parent()).name() : "";
                String type = world.clock().mode() == WorldClock.Mode.OFFSET_TIME ? "平行时间" : "现实时间";
                var time = WorldClock.now(activity, world.id(), world.clock(), java.time.Instant.now())
                        .atZone(world.clock().zone()).format(date);
                button("　".repeat(depth) + world.name() + state + "\n" + type + "  " + time + from, () -> detail(world));
            }
            button("新建空白世界", () -> name("新建空白世界", "", value -> perform(false,
                    db -> new WorldRegistry(activity, db).createBlank(value, living.timezone()), this::open)));
            if (entries.containsKey(active)) {
                button("保存当前检查点", () -> perform(true, db ->
                        new WorldCheckpoint(activity, db).create(WorldScope.capture(activity), living.now(), "MANUAL_SAVE"),
                        () -> detail(entries.get(active))));
                button("复制当前世界", () -> name("复制当前世界", entries.get(active).name() + " · 平行",
                        value -> {
                            UUID operation = UUID.randomUUID();
                            perform(true, db -> {
                                var checkpoints = new WorldCheckpoint(activity, db);
                                var snapshot = checkpoints.create(WorldScope.capture(activity), living.now(), "FORK");
                                checkpoints.fork(snapshot.id(), value, operation, living);
                            }, this::open);
                        }));
            }
            button("导出世界存档", () -> { dialog.dismiss(); host.backup(false); });
            button("从备份恢复", () -> { dialog.dismiss(); host.backup(true); });
            var preferences = WorldScope.settings(activity);
            boolean automatic = WorldCheckpoint.automaticEnabled(preferences);
            button(automatic ? "关闭自动检查点" : "启用自动检查点", () -> {
                preferences.edit().putBoolean(WorldCheckpoint.AUTOMATIC_ENABLED, !automatic).apply();
                open();
            });
            button("自动检查点容量", this::checkpointBudget);
            String paused = WorldCheckpoint.pauseReason(preferences, active);
            if (!paused.isEmpty()) label("自动检查点已暂停。请调整容量或检查设备的可用空间。");
            int pending = store.list("world_migration_pending", null).length();
            if (pending > 0) label("有 " + pending + " 条旧记录等待确认所属世界，原始内容已保留。");
        } catch (Exception failure) { label("世界存档当前不可读取。"); }
    }

    private void checkpointBudget() {
        show("自动检查点容量");
        var preferences = WorldScope.settings(activity);
        var count = number("每个世界的检查点数量（1–50）",
                preferences.getInt(WorldCheckpoint.MAX_COUNT, WorldCheckpoint.DEFAULT_COUNT));
        var storage = number("每个世界的快照容量（1–512 MiB）",
                preferences.getInt(WorldCheckpoint.MAX_MIB, WorldCheckpoint.DEFAULT_MIB));
        button("保存设置", () -> {
            int maxCount = readNumber(count, 50), maxMib = readNumber(storage, 512);
            if (maxCount == 0 || maxMib == 0) return;
            preferences.edit().putInt(WorldCheckpoint.MAX_COUNT, maxCount)
                    .putInt(WorldCheckpoint.MAX_MIB, maxMib).apply();
            open();
        });
        button("取消", this::open);
    }

    private EditText number(String title, int value) {
        var heading = label(title);
        var field = new EditText(activity);
        field.setId(android.view.View.generateViewId());
        heading.setLabelFor(field.getId());
        field.setSingleLine();
        field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});
        field.setText(Integer.toString(value));
        styleField(field);
        body.addView(field, -1, -2);
        return field;
    }

    private static int readNumber(EditText field, int max) {
        String text = field.getText().toString();
        int value = text.isEmpty() ? 0 : Integer.parseInt(text);
        if (value >= 1 && value <= max) return value;
        field.setError("请输入 1–" + max + " 的整数");
        return 0;
    }

    private void detail(WorldRegistry.Entry world) {
        detail(world, 0);
    }

    private void detail(WorldRegistry.Entry world, int offset) {
        show(world.name());
        boolean current = world.id().equals(active);
        if (!current && !world.archived()) button("打开此世界", () -> {
            dialog.dismiss();
            host.switchTo(world.id());
        });
        label("最近打开 " + world.opened().atZone(world.clock().zone()).format(date));
        if (!world.checkpoint().isEmpty()) label("分叉时间 " + world.clock().worldAnchor().atZone(world.clock().zone()).format(date));
        button("重命名", () -> name("重命名世界", world.name(), value -> perform(false,
                db -> new WorldRegistry(activity, db).edit(world.id(), value, world.archived(), world.proactive()), this::open)));
        if (!current) button(world.archived() ? "取消归档" : "归档世界", () -> perform(false,
                db -> new WorldRegistry(activity, db).edit(world.id(), world.name(), !world.archived(), world.proactive()), this::open));
        if (world.archived()) button("删除空白存档", () -> confirmDelete("删除世界",
                "删除「" + world.name() + "」？有历史、检查点或分叉的世界可继续保留在归档中。",
                () -> perform(false, db -> new WorldRegistry(activity, db).deleteEmpty(world.id()), this::open)));
        button(world.proactive() ? "关闭主动联系" : "启用主动联系", () -> perform(false,
                db -> new WorldRegistry(activity, db).edit(world.id(), world.name(), world.archived(), !world.proactive()), this::open));
        try (var store = new PhoneStore(activity)) {
            var checkpoints = store.recent(WorldCheckpoint.KIND, world.id(), CHECKPOINTS_PER_PAGE + 1, offset);
            if (checkpoints.length() > 0) label("检查点");
            for (int i = checkpoints.length() - 1; i >= Math.max(0, checkpoints.length() - CHECKPOINTS_PER_PAGE); i--) {
                var record = checkpoints.getJSONObject(i);
                var point = WorldCheckpoint.Entry.read(record);
                String time = point.worldTime().atZone(world.clock().zone()).format(date);
                String size = record.has("snapshotBytes")
                        ? " · " + android.text.format.Formatter.formatShortFileSize(activity, record.getLong("snapshotBytes")) : "";
                button(time + size, () -> checkpointOptions(world, point, time + size));
            }
            if (offset > 0) button("较新的检查点", () -> detail(world, offset - CHECKPOINTS_PER_PAGE));
            if (checkpoints.length() > CHECKPOINTS_PER_PAGE) button("更早的检查点", () -> detail(world, offset + CHECKPOINTS_PER_PAGE));
        } catch (Exception error) { label("检查点当前不可读取。"); }
        button("返回世界列表", this::open);
    }

    private void checkpointOptions(WorldRegistry.Entry world, WorldCheckpoint.Entry point, String title) {
        LinearLayout sheet = sheet(title);
        Dialog menu = StoryGlassDialog.create(activity, glass, sheet, liveMap);
        button(sheet, "从此处创建平行世界", () -> {
            menu.dismiss();
            name("创建平行世界", world.name() + " · 平行", value -> {
                UUID operation = UUID.randomUUID();
                perform(false, db -> new WorldCheckpoint(activity, db).fork(point.id(), value, operation, living),
                        this::open);
            });
        });
        button(sheet, "删除此检查点", () -> {
            menu.dismiss();
            confirmDelete("删除此检查点？", "当前世界的进度和角色记忆会保留。",
                    () -> perform(false, db -> new WorldCheckpoint(activity, db).removeUnused(point.id()),
                            () -> detail(world)));
        });
        menu.show();
    }

    private void confirmDelete(String title, String message, Runnable action) {
        LinearLayout sheet = sheet(title);
        label(sheet, message);
        Dialog confirmation = StoryGlassDialog.create(activity, glass, sheet, liveMap);
        button(sheet, "删除", () -> {
            confirmation.dismiss();
            action.run();
        });
        button(sheet, "取消", confirmation::dismiss);
        confirmation.show();
    }

    private void perform(boolean checkpoint, Operation action, Runnable complete) {
        dialog.dismiss();
        host.run(checkpoint, action, complete);
    }

    private void show(String title) {
        if (dialog != null) dialog.dismiss();
        var scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        body = sheet(title);
        scroll.addView(body);
        dialog = StoryGlassDialog.create(activity, glass, scroll, liveMap);
        dialog.show();
        int limit = activity.getResources().getDisplayMetrics().heightPixels * 4 / 5;
        var window = dialog.getWindow();
        if (window != null) window.setLayout(-1, Math.min(limit, dp(600)));
    }

    private LinearLayout sheet(String title) {
        var sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPaddingRelative(dp(18), dp(18), dp(18), dp(22));
        TextView heading = label(sheet, title);
        glass.text(heading, 22, 0xff183b37);
        return sheet;
    }

    private TextView label(String value) {
        return label(body, value);
    }

    private TextView label(LinearLayout parent, String value) {
        var text = new TextView(activity);
        glass.text(text, 15, 0xff183b37);
        text.setText(value);
        text.setPadding(0, dp(8), 0, dp(8));
        parent.addView(text, -1, -2);
        return text;
    }

    private void button(String value, Runnable action) {
        button(body, value, action);
    }

    private void button(LinearLayout parent, String value, Runnable action) {
        var control = GlassScene.worldControl(activity, glass, null,
                glass.dark ? 0x4755786e : 0x90eaf5ef, GlassUi.PILL);
        var text = new TextView(activity);
        glass.text(text, 16, 0xff183b37);
        text.setText(value);
        text.setMinimumHeight(dp(48));
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setPaddingRelative(dp(14), dp(8), dp(14), dp(8));
        text.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        control.addView(text, new FrameLayout.LayoutParams(-1, -2));
        control.setContentDescription(value);
        control.setFocusable(true);
        control.setOnClickListener(v -> action.run());
        var params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(8);
        parent.addView(control, params);
    }

    private void name(String title, String seed, Consumer<String> accept) {
        LinearLayout form = sheet(title);
        var field = new EditText(activity);
        field.setSingleLine();
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(64)});
        field.setText(seed);
        field.setSelection(field.length());
        field.setHint("世界名称");
        styleField(field);
        form.addView(field, -1, -2);
        Dialog confirm = StoryGlassDialog.create(activity, glass, form, liveMap);
        button(form, "保存", () -> {
            String result = field.getText().toString().strip();
            if (result.isEmpty()) { field.setError("请输入世界名称"); return; }
            confirm.dismiss();
            accept.accept(result);
        });
        button(form, "取消", confirm::dismiss);
        confirm.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        confirm.show();
    }

    private void styleField(EditText field) {
        glass.text(field, 16, 0xff183b37);
        field.setHintTextColor(glass.ink(0xff526860));
        GlassInput.style(field, glass, GlassScene.worldTint(activity, glass,
                glass.dark ? 0x7455786e : 0xafecf5ef, 16));
        field.setPaddingRelative(dp(12), 0, dp(12), 0);
        field.setMinimumHeight(AppTheme.touchSize(activity));
    }

    private int dp(int value) { return Math.round(value * activity.getResources().getDisplayMetrics().density); }
}
