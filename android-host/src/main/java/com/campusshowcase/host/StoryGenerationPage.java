package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class StoryGenerationPage extends SecondaryPage {
    private record Choice(String id, String name) { }
    private record Actor(Choice choice, List<Choice> outfits) { }
    private record Scene(Choice choice, List<Choice> times) { }
    private record Preference(String key, int label, List<Option> options) { }
    private record Option(String id, int label) { }
    private static final List<Option> LENGTHS = List.of(new Option("short", R.string.story_length_short),
            new Option("standard", R.string.story_length_standard), new Option("long", R.string.story_length_long));
    private static final Preference TONE = new Preference("tone", R.string.story_tone, List.of(
            new Option("warm", R.string.story_tone_warm), new Option("comedy", R.string.story_tone_comedy),
            new Option("romance", R.string.story_tone_romance), new Option("mystery", R.string.story_tone_mystery),
            new Option("bittersweet", R.string.story_tone_bittersweet)));
    private static final List<Preference> ADVANCED = List.of(
            new Preference("structure", R.string.story_structure, List.of(
                    new Option("daily", R.string.story_structure_daily), new Option("five_act", R.string.story_structure_five_act),
                    new Option("mystery", R.string.story_structure_mystery), new Option("serial", R.string.story_structure_serial))),
            new Preference("curve", R.string.story_curve, List.of(
                    new Option("warm", R.string.story_curve_warm), new Option("recovery", R.string.story_curve_recovery),
                    new Option("rise_fall", R.string.story_curve_rise_fall), new Option("romance", R.string.story_curve_romance),
                    new Option("reveal", R.string.story_curve_reveal), new Option("bittersweet", R.string.story_curve_bittersweet))),
            new Preference("ending", R.string.story_ending, List.of(
                    new Option("resolved", R.string.story_ending_resolved), new Option("open", R.string.story_ending_open),
                    new Option("bittersweet", R.string.story_ending_bittersweet), new Option("cliffhanger", R.string.story_ending_cliffhanger))));
    private static final String[] INTENSITY_KEYS = {"conflict", "emotion", "suspense", "pace", "twists", "relationship"};
    private static final int[] INTENSITY_LABELS = {R.string.story_intensity_conflict, R.string.story_intensity_emotion,
            R.string.story_intensity_suspense, R.string.story_intensity_pace, R.string.story_intensity_twists,
            R.string.story_intensity_relationship};
    private static final String[] ACTOR_KEYS = {"publicGoal", "motivation", "secret", "relationship"};
    private static final int[] ACTOR_HINTS = {R.string.story_public_goal_hint, R.string.story_motivation_hint,
            R.string.story_secret_hint, R.string.story_relationship_hint};

    private final GlassUi glass;
    private final Consumer<JSONObject> generate;
    private final Consumer<ReplyLanguages> saveLanguages;
    private final EditText synopsis, conflict, stakes;
    private final LinkedHashMap<Actor, Choice> cast = new LinkedHashMap<>();
    private final LinkedHashMap<Actor, List<EditText>> actorNotes = new LinkedHashMap<>();
    private final LinkedHashMap<String, String> preferences = new LinkedHashMap<>();
    private Option length = LENGTHS.get(1);
    private Actor expandedActor;
    private int[] intensity;
    private List<Actor> actors = List.of();
    private List<Scene> scenes = List.of();
    private Scene scene;
    private Choice time;
    private ReplyLanguages languages;
    private AgentHttp.Control generation;
    private boolean busy, languageExpanded, advancedExpanded;

    StoryGenerationPage(Context context, GlassUi glass, Runnable back, JSONObject options,
                        Consumer<JSONObject> generate) {
        this(context, glass, back, options, defaultLanguages(context), value -> {}, generate);
    }

    StoryGenerationPage(Context context, GlassUi glass, Runnable back, JSONObject options, ReplyLanguages initial,
                        Consumer<ReplyLanguages> saveLanguages, Consumer<JSONObject> generate) {
        super(context, glass, context.getString(R.string.story_generation_open), back);
        this.glass = glass;
        this.generate = generate;
        this.saveLanguages = saveLanguages;
        languages = initial;
        synopsis = field(R.string.story_generation_synopsis_hint, InputType.TYPE_CLASS_TEXT |
                InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        synopsis.setMinLines(4);
        synopsis.setMaxLines(8);
        synopsis.setGravity(Gravity.TOP | Gravity.START);
        synopsis.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1200)});
        conflict = note(R.string.story_conflict_hint);
        stakes = note(R.string.story_stakes_hint);
        try {
            readOptions(options);
            renderForm("");
        } catch (JSONException error) {
            status(text(R.string.story_generation_no_options), true);
        }
    }

    static ReplyLanguages defaultLanguages(Context context) {
        String language = switch (context.getResources().getConfiguration().getLocales().get(0).getLanguage()) {
            case "zh" -> "zh-CN";
            case "ja" -> "ja";
            default -> "en";
        };
        return new ReplyLanguages(language, language, "none", false);
    }

    private void readOptions(JSONObject options) throws JSONException {
        if (options == null) throw new JSONException("Missing story options");
        var availableActors = new ArrayList<Actor>();
        JSONArray characters = options.getJSONArray("characters");
        for (int i = 0; i < characters.length(); i++) {
            var row = characters.getJSONObject(i);
            var outfits = choices(row.getJSONArray("outfits"));
            if (!outfits.isEmpty()) availableActors.add(new Actor(choice(row), outfits));
        }
        var availableScenes = new ArrayList<Scene>();
        JSONArray places = options.getJSONArray("scenes");
        for (int i = 0; i < places.length(); i++) {
            var row = places.getJSONObject(i);
            var times = choices(row.getJSONArray("times"));
            if (!times.isEmpty()) availableScenes.add(new Scene(choice(row), times));
        }
        if (availableActors.isEmpty() || availableScenes.isEmpty())
            throw new JSONException("No available story actors or scenes");
        actors = List.copyOf(availableActors);
        scenes = List.copyOf(availableScenes);
        scene = scenes.get(0);
        time = scene.times.get(0);
    }

    AgentHttp.Control generating() {
        hideKeyboard();
        busy = true;
        generation = new AgentHttp.Control();
        startLoading(R.string.story_generation_running);
        return generation;
    }

    void generationFinished() {
        generation = null;
        finishLoading();
    }

    boolean cancelGeneration() {
        if (generation == null) return false;
        PhoneClient.stop(generation);
        generationFailed("");
        return true;
    }

    void generationFailed(String message) {
        generation = null;
        busy = false;
        renderForm(message);
        finishLoading();
    }

    @Override protected void onDetachedFromWindow() {
        if (generation != null) {
            PhoneClient.stop(generation);
            generation = null;
        }
        super.onDetachedFromWindow();
    }

    private void renderForm(String message) {
        body.removeAllViews();
        if (!message.isEmpty()) status(message, !busy);
        var outline = section();
        add(outline, heading(R.string.story_generation_synopsis));
        attach(outline, synopsis);

        var storyOptions = section();
        add(storyOptions, button(text(R.string.story_preference_value, text(R.string.story_length), text(length.label)),
                () -> pick(R.string.story_length, optionChoices(LENGTHS), selected -> {
                    length = LENGTHS.stream().filter(option -> option.id.equals(selected.id)).findFirst().orElseThrow();
                    renderForm("");
                }), !busy));
        addPreference(storyOptions, TONE);

        var castSection = section();
        add(castSection, heading(R.string.story_generation_cast));
        for (var selected : cast.entrySet()) {
            Actor actor = selected.getKey();
            Choice outfit = selected.getValue();
            add(castSection, button(text(R.string.story_generation_cast_outfit, actor.choice.name, outfit.name), () -> {
                var options = new ArrayList<>(actor.outfits);
                options.add(new Choice("", text(R.string.story_generation_remove_actor)));
                pick(R.string.story_generation_outfit, options, option -> {
                    if (option.id.isEmpty()) {
                        cast.remove(actor);
                        actorNotes.remove(actor);
                        if (expandedActor == actor) expandedActor = null;
                    }
                    else cast.put(actor, option);
                    renderForm("");
                });
            }, !busy));
        }
        var remaining = actors.stream().filter(actor -> !cast.containsKey(actor)).collect(Collectors.toList());
        if (!remaining.isEmpty() && cast.size() < 8) {
            add(castSection, button(text(R.string.story_generation_add_actor),
                    () -> pick(R.string.story_generation_cast, remaining.stream().map(Actor::choice).collect(Collectors.toList()), selected -> {
                        Actor actor = remaining.stream().filter(item -> item.choice.id.equals(selected.id)).findFirst().get();
                        if (actor.outfits.size() == 1) {
                            cast.put(actor, actor.outfits.get(0));
                            renderForm("");
                        } else pick(R.string.story_generation_outfit, actor.outfits, outfit -> {
                            cast.put(actor, outfit);
                            renderForm("");
                        });
                    }), !busy));
        }

        var location = section();
        add(location, button(text(R.string.story_generation_place_value, scene.choice.name), () ->
                pick(R.string.story_generation_place, scenes.stream().map(Scene::choice).collect(Collectors.toList()), selected -> {
                    scene = scenes.stream().filter(place -> place.choice.id.equals(selected.id)).findFirst().get();
                    time = scene.times.get(0);
                    renderForm("");
                }), !busy));
        add(location, button(text(R.string.story_generation_time_value, timeName(time)), () -> {
            var times = scene.times.stream().map(option -> new Choice(option.id, timeName(option))).collect(Collectors.toList());
            pick(R.string.story_generation_time, times, selected -> {
                time = selected;
                renderForm("");
            });
        }, !busy && scene.times.size() > 1));
        add(button(text(advancedExpanded ? R.string.story_advanced_close : R.string.story_advanced), () -> {
            hideKeyboard();
            advancedExpanded = !advancedExpanded;
            renderForm("");
        }, !busy));
        if (advancedExpanded) addAdvanced();
        add(button(text(R.string.story_generation_language), () -> {
            hideKeyboard();
            languageExpanded = !languageExpanded;
            renderForm("");
        }, !busy));
        if (languageExpanded && !busy) {
            var fields = new ReplyLanguagePage.Fields(getContext(), glass, languages);
            fields.onChanged(value -> {
                languages = value;
                saveLanguages.accept(value);
            });
            add(fields);
        }
        add(body, button(text(R.string.story_generation_submit), this::submit, !busy, true));
    }

    private void submit() {
        if (busy) return;
        String goal = synopsis.getText().toString().trim();
        if (goal.isEmpty()) {
            synopsis.setError(text(R.string.story_generation_synopsis_required));
            synopsis.requestFocus();
            return;
        }
        if (cast.isEmpty()) {
            renderForm(text(R.string.story_generation_cast_required));
            return;
        }
        try {
            var selected = new JSONArray();
            for (var item : cast.entrySet()) {
                var actor = new JSONObject().put("characterId", item.getKey().choice.id).put("outfitId", item.getValue().id);
                var notes = actorNotes.get(item.getKey());
                if (notes != null)
                    for (int i = 0; i < ACTOR_KEYS.length; i++) putNote(actor, ACTOR_KEYS[i], notes.get(i));
                selected.put(actor);
            }
            String languageTag = switch (languages.reply()) {
                case "ja" -> "ja-JP";
                case "en" -> "en-US";
                default -> "zh-CN";
            };
            var request = new JSONObject().put("storyGoal", goal).put("cast", selected)
                    .put("location", scene.choice.id).put("time", time.id).put("language", languageTag)
                    .put("reply_languages", languages.json()).put("length", length.id);
            var narrative = new JSONObject(preferences);
            putNote(narrative, "conflict", conflict);
            putNote(narrative, "stakes", stakes);
            if (intensity != null) {
                var values = new JSONObject();
                for (int i = 0; i < INTENSITY_KEYS.length; i++) values.put(INTENSITY_KEYS[i], intensity[i]);
                narrative.put("intensity", values);
            }
            if (narrative.length() > 0) request.put("narrative", narrative);
            generate.accept(request);
        } catch (JSONException error) {
            generationFailed(text(R.string.story_generation_failed));
        }
    }

    private List<Choice> optionChoices(List<Option> options) {
        return options.stream().map(option -> new Choice(option.id, text(option.label))).collect(Collectors.toList());
    }

    private void addPreference(LinearLayout section, Preference preference) {
        var options = new ArrayList<Choice>();
        options.add(new Choice("", text(R.string.story_auto)));
        options.addAll(optionChoices(preference.options));
        String value = preferences.getOrDefault(preference.key, "");
        Choice current = options.stream().filter(option -> option.id.equals(value)).findFirst().orElseThrow();
        add(section, button(text(R.string.story_preference_value, text(preference.label), current.name),
                () -> pick(preference.label, options, selected -> {
                    if (selected.id.isEmpty()) preferences.remove(preference.key);
                    else preferences.put(preference.key, selected.id);
                    renderForm("");
                }), !busy));
    }

    private void addAdvanced() {
        var plot = section();
        for (Preference preference : ADVANCED) addPreference(plot, preference);
        attach(plot, conflict);
        attach(plot, stakes);

        if (!cast.isEmpty()) {
            var people = section();
            for (Actor actor : cast.keySet()) {
                add(people, button(text(R.string.story_actor_narrative, actor.choice.name), () -> {
                    hideKeyboard();
                    expandedActor = expandedActor == actor ? null : actor;
                    renderForm("");
                }, !busy));
                if (expandedActor != actor) continue;
                var notes = actorNotes.computeIfAbsent(actor, ignored -> {
                    var fields = new ArrayList<EditText>();
                    for (int hint : ACTOR_HINTS) fields.add(note(hint));
                    return fields;
                });
                for (EditText field : notes) attach(people, field);
            }
        }

        var controls = section();
        String tone = preferences.getOrDefault("tone", "");
        if (!tone.isEmpty()) add(controls, button(text(R.string.story_tone_preset), () -> {
            intensity = switch (tone) {
                case "warm" -> new int[]{22, 62, 18, 40, 20, 50};
                case "comedy" -> new int[]{34, 48, 24, 73, 62, 30};
                case "romance" -> new int[]{39, 80, 44, 47, 34, 82};
                case "mystery" -> new int[]{60, 49, 86, 65, 79, 49};
                default -> new int[]{57, 78, 32, 45, 42, 67};
            };
            renderForm("");
        }, !busy));
        if (intensity == null) {
            add(controls, button(text(R.string.story_intensity_customize), () -> {
                intensity = new int[]{50, 50, 50, 50, 50, 50};
                renderForm("");
            }, !busy));
            return;
        }
        add(controls, heading(R.string.story_intensity));
        var chart = new IntensityChart(getContext());
        controls.addView(chart, -1, dp(176));
        for (int i = 0; i < INTENSITY_LABELS.length; i++) addIntensitySlider(controls, chart, i);
        add(controls, button(text(R.string.story_intensity_reset), () -> {
            intensity = null;
            renderForm("");
        }, !busy));
    }

    private void addIntensitySlider(LinearLayout controls, View chart, int index) {
        String title = text(INTENSITY_LABELS[index]);
        var row = new LinearLayout(getContext());
        row.addView(label(title, 15, true), new LinearLayout.LayoutParams(0, -2, 1));
        var value = label("", 14, false);
        row.addView(value);
        controls.addView(row, -1, -2);
        SeekBar slider = LiquidControls.slider(getContext(), glass, value.getTextColors());
        slider.setMax(100);
        slider.setProgress(intensity[index]);
        slider.setEnabled(!busy);
        slider.setContentDescription(title);
        updateSliderValue(slider, value, intensity[index]);
        controls.addView(slider, -1, dp(48));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser) return;
                intensity[index] = progress;
                updateSliderValue(bar, value, progress);
                chart.invalidate();
            }

            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
    }

    private void updateSliderValue(SeekBar slider, TextView value, int progress) {
        String amount = Integer.toString(progress);
        value.setText(amount);
        if (Build.VERSION.SDK_INT >= 30) slider.setStateDescription(text(R.string.story_intensity_value, amount));
    }

    private final class IntensityChart extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int ink = glass.ink(0xff275b50);
        private final String[] names = java.util.Arrays.stream(INTENSITY_LABELS)
                .mapToObj(StoryGenerationPage.this::text).toArray(String[]::new);

        IntensityChart(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            float x = getWidth() / 2f;
            float y = getHeight() / 2f;
            float radius = Math.min(getWidth() / 4f, getHeight() / 2f - dp(24));
            paint.setStrokeWidth(dp(1));
            paint.setColor(ink);
            paint.setAlpha(70);
            paint.setStyle(Paint.Style.STROKE);
            for (int ring = 1; ring <= 4; ring++) {
                polygon(x, y, radius * ring / 4f, false);
                canvas.drawPath(path, paint);
            }
            polygon(x, y, radius, true);
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(64);
            canvas.drawPath(path, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            paint.setAlpha(235);
            canvas.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setTextSize(12 * getResources().getDisplayMetrics().scaledDensity);
            paint.setAlpha(255);
            for (int i = 0; i < names.length; i++) {
                double angle = axis(i);
                float labelX = x + (float)Math.cos(angle) * (radius + dp(9));
                float labelY = y + (float)Math.sin(angle) * (radius + dp(9)) + dp(4);
                paint.setTextAlign(i % 3 == 0 ? Paint.Align.CENTER : i < 3 ? Paint.Align.LEFT : Paint.Align.RIGHT);
                canvas.drawText(names[i], labelX, labelY, paint);
            }
        }

        private void polygon(float x, float y, float radius, boolean values) {
            path.rewind();
            for (int i = 0; i < INTENSITY_KEYS.length; i++) {
                double angle = axis(i);
                float magnitude = values ? radius * intensity[i] / 100f : radius;
                float px = x + (float)Math.cos(angle) * magnitude;
                float py = y + (float)Math.sin(angle) * magnitude;
                if (i == 0) path.moveTo(px, py);
                else path.lineTo(px, py);
            }
            path.close();
        }

        private double axis(int index) {
            return Math.PI * (index / 3.0 - .5);
        }
    }

    private EditText note(int hint) {
        var field = field(hint, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE |
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setMaxLines(4);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(200)});
        return field;
    }

    private void attach(LinearLayout parent, EditText field) {
        if (field.getParent() instanceof LinearLayout previous) previous.removeView(field);
        field.setEnabled(!busy);
        add(parent, field);
    }

    private static void putNote(JSONObject target, String key, EditText input) throws JSONException {
        String value = input.getText().toString().trim();
        if (!value.isEmpty()) target.put(key, value);
    }

    private void pick(int title, List<Choice> options, Consumer<Choice> selected) {
        hideKeyboard();
        var column = new LinearLayout(getContext());
        column.setOrientation(VERTICAL);
        column.setPadding(dp(16), dp(16), dp(16), dp(10));
        var titleView = heading(title);
        var titleSlot = new LinearLayout.LayoutParams(-2, -2);
        titleSlot.bottomMargin = dp(8);
        column.addView(titleView, titleSlot);
        var dialog = StoryGlassDialog.overPage(this, glass, column, null);

        var optionsList = new LinearLayout(getContext());
        optionsList.setOrientation(VERTICAL);
        for (Choice option : options) {
            var choice = dialogButton(option.name, () -> {
                dialog.dismiss();
                selected.accept(option);
            });
            add(optionsList, choice);
        }
        var scroll = new ScrollView(getContext()) {
            @Override protected void onMeasure(int width, int height) {
                int limit = StoryGenerationPage.this.getHeight() / 2;
                int size = MeasureSpec.getMode(height) == MeasureSpec.UNSPECIFIED
                        ? limit : Math.min(limit, MeasureSpec.getSize(height));
                super.onMeasure(width, MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST));
            }
        };
        scroll.addView(optionsList, -1, -2);
        add(column, scroll);
        add(column, dialogButton(text(android.R.string.cancel), dialog::dismiss));
        dialog.show();
    }

    private EditText field(int hint, int type) {
        var field = new EditText(getContext());
        field.setHint(hint);
        field.setInputType(type);
        field.setMinHeight(dp(48));
        glass.text(field, 16, 0xff163c32);
        GlassInput.style(field, glass);
        field.setHintTextColor(glass.ink(0xff53665f));
        field.setPadding(dp(14), dp(12), dp(14), dp(12));
        field.setOnFocusChangeListener((view, focused) -> {
            if (focused) view.postDelayed(() -> {
                if (view.hasFocus() && isAttachedToWindow())
                    view.requestRectangleOnScreen(new Rect(0, -dp(12), view.getWidth(), view.getHeight() + dp(36)), false);
            }, 250);
        });
        return field;
    }

    private View button(String title, Runnable action, boolean enabled) {
        return button(title, action, enabled, false);
    }

    private View button(String title, Runnable action, boolean enabled, boolean primary) {
        return button(glass.control(primary ? 0xb5abd8c7 : 0x82e6f0ec), title, action, enabled);
    }

    private View dialogButton(String title, Runnable action) {
        return button(StoryGlassDialog.control(this, glass, 0x82e6f0ec), title, action, true);
    }

    private View button(FrameLayout button, String title, Runnable action, boolean enabled) {
        var content = label(title, 16, true);
        content.setGravity(Gravity.CENTER);
        content.setMinimumHeight(dp(48));
        content.setPadding(dp(14), dp(9), dp(14), dp(9));
        content.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        button.addView(content, new FrameLayout.LayoutParams(-1, -2));
        button.setContentDescription(title);
        button.setOnClickListener(view -> action.run());
        button.setEnabled(enabled);
        button.setFocusable(enabled);
        button.setAlpha(enabled ? 1f : .58f);
        if (glass.experimentalGlass()) GlassPress.attach(button);
        else HostMotion.press(button);
        return button;
    }

    private TextView label(String value, int size, boolean emphasized) {
        var view = new TextView(getContext());
        view.setText(value);
        glass.text(view, size, emphasized ? 0xff183b37 : 0xff3b5550);
        if (emphasized) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private void status(String value, boolean error) {
        var view = label(value, 15, error);
        view.setPadding(dp(14), dp(10), dp(14), dp(10));
        view.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        var panel = glass.panel(18, 0x80eef7f2);
        panel.addView(view, new FrameLayout.LayoutParams(-1, -2));
        add(panel);
    }

    private TextView heading(int title) {
        var label = label(text(title), 16, true);
        androidx.core.view.ViewCompat.setAccessibilityHeading(label, true);
        return label;
    }

    private LinearLayout section() {
        var panel = glass.panel(24, 0x66f1faf5);
        var column = new LinearLayout(getContext());
        column.setOrientation(VERTICAL);
        column.setPadding(dp(12), dp(12), dp(12), dp(8));
        panel.addView(column, new FrameLayout.LayoutParams(-1, -2));
        add(panel);
        return column;
    }

    private void add(View child) {
        add(body, child);
    }

    private void add(LinearLayout parent, View child) {
        var slot = new LinearLayout.LayoutParams(-1, -2);
        slot.bottomMargin = dp(8);
        parent.addView(child, slot);
    }

    private void hideKeyboard() {
        View focused = findFocus();
        if (focused == null) return;
        var keyboard = getContext().getSystemService(InputMethodManager.class);
        keyboard.hideSoftInputFromWindow(focused.getWindowToken(), 0);
        focused.clearFocus();
    }

    private String timeName(Choice option) {
        return "noon".equals(option.id) ? text(R.string.story_generation_noon) : option.name;
    }

    private static List<Choice> choices(JSONArray values) throws JSONException {
        var list = new ArrayList<Choice>();
        for (int i = 0; i < values.length(); i++) list.add(choice(values.getJSONObject(i)));
        return List.copyOf(list);
    }

    private static Choice choice(JSONObject value) throws JSONException {
        String id = value.getString("id");
        return new Choice(id, value.optString("name", id));
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private String text(int key, Object... values) { return getResources().getString(key, values); }
}
