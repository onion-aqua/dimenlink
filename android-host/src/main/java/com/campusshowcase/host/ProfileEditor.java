package com.campusshowcase.host;

import android.app.Activity;
import android.app.DatePickerDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

public final class ProfileEditor extends Activity {
    public static final int REQUEST = 75;
    private static final String PICK_AVATAR = "pickAvatar";
    private static final int PICK_IMAGE = 1;
    private static final int INK = 0xff123c31, SECONDARY = 0xff46645b, GREEN = 0xff146248;
    // Android restores both editors and the scroll position through these IDs.
    private static final int SCROLL_ID = android.R.id.list, NAME_ID = android.R.id.text1, BIO_ID = android.R.id.text2;

    private UserProfile original;
    private String birthday, stagedAvatar;
    private Uri pendingImage;
    private boolean pickOnOpen, importing, stateSaved;
    private DatePickerDialog datePicker;
    private GlassUi glass;

    private EditText nickname, bio;
    private ImageView portrait;
    private FrameLayout avatarRow;
    private TextView avatarAction;
    private TextView saveError, birthdayError;
    private String avatarError = "";
    private Button chooseDate, clearDate;
    private View save;

    public static void open(Activity activity, boolean pickAvatar) {
        Intent edit = new Intent(activity, ProfileEditor.class).putExtra(PICK_AVATAR, pickAvatar);
        activity.startActivityForResult(edit, REQUEST);
    }

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(AppLocale.wrap(AppTheme.interfaceContext(base, AppTheme.load(base).uiScale)));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle(R.string.shell_profile);
        original = UserProfile.load(this);
        birthday = state == null ? original.birthday : state.getString("birthday", original.birthday);
        stagedAvatar = state == null ? "" : state.getString("stagedAvatar", "");
        if (state != null) pendingImage = state.getParcelable("pendingImage");
        pickOnOpen = state == null ? getIntent().getBooleanExtra(PICK_AVATAR, false)
                : state.getBoolean("pickOnOpen");
        AppTheme theme = AppTheme.load(this);
        glass = new GlassUi(this, theme);
        setTheme(glass.dark ? R.style.HostDark : R.style.HostLight);
        int bar = glass.systemBar();
        getWindow().setStatusBarColor(bar);
        getWindow().setNavigationBarColor(bar);
        getWindow().getDecorView().setSystemUiVisibility(Color.luminance(bar) > .4f
                ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
        FrameLayout root = new FrameLayout(this);
        root.addView(glass.backdrop());
        LinearLayout layout = column();
        layout.setFocusableInTouchMode(true);
        root.addView(layout);
        if (Build.VERSION.SDK_INT >= 35) {
            layout.setOnApplyWindowInsetsListener((view, insets) -> {
                var safe = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        save = glass.navIcon("check", getString(R.string.shell_save), this::saveProfile);
        DetailHeader header = new DetailHeader(this, glass, getString(R.string.shell_profile), "", this::finish, save);
        LinearLayout.LayoutParams headerSlot = spaced(8);
        headerSlot.setMarginStart(dp(12));
        headerSlot.setMarginEnd(dp(12));
        layout.addView(header, headerSlot);
        saveError = fieldHint();
        layout.addView(saveError);

        ScrollView scroll = ElasticViewport.vertical(this);
        scroll.setId(SCROLL_ID);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = column();
        body.setPadding(dp(16), dp(8), dp(16), dp(24));
        body.addView(makeAvatarRow());
        nickname = addField(body, getString(R.string.shell_nickname), getString(R.string.shell_nickname_hint), original.nickname, false);

        body.addView(label(getString(R.string.shell_birthday), 13, SECONDARY), spaced(14));
        LinearLayout dates = new LinearLayout(this);
        chooseDate = button("", false);
        chooseDate.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        chooseDate.setOnClickListener(v -> showBirthdayPicker(null));
        dates.addView(chooseDate, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
        clearDate = button(getString(R.string.shell_clear), false);
        clearDate.setContentDescription(getString(R.string.shell_birthday_clear));
        clearDate.setOnClickListener(v -> setBirthday(""));
        LinearLayout.LayoutParams clearSlot = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        clearSlot.setMarginStart(dp(8));
        dates.addView(clearDate, clearSlot);
        body.addView(dates, spaced(5));
        birthdayError = fieldHint();
        body.addView(birthdayError);
        setBirthday(birthday);

        bio = addField(body, getString(R.string.shell_bio), getString(R.string.shell_bio_hint), original.bio, true);
        nickname.setNextFocusForwardId(BIO_ID);
        scroll.addView(body);
        layout.addView(ElasticViewport.wrap(scroll), new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        updateImportControls();
        UserProfile.showAvatar(portrait, avatarPath());
        setContentView(root);
        if (state == null) HostMotion.page(layout);
        if (state != null && state.containsKey("datePicker")) showBirthdayPicker(state.getBundle("datePicker"));
    }

    private FrameLayout makeAvatarRow() {
        avatarRow = glass.panel(20, 0xa2ffffff);
        LinearLayout line = new LinearLayout(this);
        line.setPadding(dp(12), dp(9), dp(14), dp(9));
        line.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout badge = new FrameLayout(this);
        portrait = glass.fullGlass() ? new GlassPortrait(this, glass, 0xbde4f1e9) : new ImageView(this);
        portrait.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (!glass.fullGlass()) portrait.setBackground(shape(32, 0xffe4f1e9, 0xffd2eadc, Color.WHITE));
        portrait.setClipToOutline(true);
        portrait.setForeground(shape(26, Color.TRANSPARENT, Color.TRANSPARENT, Color.WHITE));
        badge.addView(portrait, new FrameLayout.LayoutParams(dp(50), dp(50)));
        FrameLayout camera = new FrameLayout(this);
        camera.setBackground(glass.fullGlass() ? glass.surfaceDrawable(camera, GREEN, 14)
                : shape(14, 0xff369a71, GREEN, Color.WHITE));
        camera.addView(glass.glyph("camera", Color.WHITE),
                new FrameLayout.LayoutParams(dp(14), dp(14), Gravity.CENTER));
        badge.addView(camera, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.BOTTOM | Gravity.END));
        line.addView(badge, new LinearLayout.LayoutParams(dp(54), dp(54)));
        avatarAction = label(getString(R.string.shell_change_avatar), 15, GREEN);
        LinearLayout.LayoutParams copy = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
        copy.setMarginStart(dp(12));
        line.addView(avatarAction, copy);
        line.addView(glass.glyph("chevron", SECONDARY), new LinearLayout.LayoutParams(dp(14), dp(14)));
        line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        avatarRow.addView(line, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        avatarRow.setForeground(new RippleDrawable(ColorStateList.valueOf(0x26298660), null,
                shape(20, Color.WHITE, Color.WHITE, Color.WHITE)));
        avatarRow.setFocusable(true);
        avatarRow.setOnClickListener(v -> pickImage());
        return avatarRow;
    }

    private EditText addField(LinearLayout fields, String title, String hint, String value, boolean multiline) {
        EditText input = new EditText(this);
        input.setId(multiline ? BIO_ID : NAME_ID);
        TextView caption = label(title, 13, SECONDARY);
        caption.setLabelFor(input.getId());
        fields.addView(caption, spaced(14));
        input.setSingleLine(!multiline);
        input.setInputType(InputType.TYPE_CLASS_TEXT | (multiline ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        input.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | (multiline ? EditorInfo.IME_ACTION_NONE : EditorInfo.IME_ACTION_NEXT));
        input.setMinLines(multiline ? 3 : 1);
        input.setMinHeight(dp(48));
        input.setGravity(Gravity.START | (multiline ? Gravity.TOP : Gravity.CENTER_VERTICAL));
        glass.text(input, 15, INK);
        input.setHintTextColor(glass.ink(SECONDARY));
        input.setHint(hint);
        input.setText(value);
        GlassInput.style(input, glass);
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        fields.addView(input, spaced(5));
        return input;
    }

    private void setBirthday(String value) {
        birthday = value;
        birthdayError.setVisibility(View.GONE);
        chooseDate.setText(value.isEmpty() ? getString(R.string.shell_choose_date) : value);
        chooseDate.setContentDescription(value.isEmpty() ? getString(R.string.shell_choose_birthday)
                : getString(R.string.shell_change_birthday, value));
        clearDate.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void showBirthdayPicker(Bundle state) {
        LocalDate date = LocalDate.now();
        if (!birthday.isEmpty()) {
            try {
                date = LocalDate.parse(birthday);
            } catch (DateTimeParseException ignored) {
                // Let the user replace an older free-form birthday.
            }
        }
        datePicker = new DatePickerDialog(this, (picker, year, month, day) ->
                setBirthday(LocalDate.of(year, month + 1, day).toString()),
                date.getYear(), date.getMonthValue() - 1, date.getDayOfMonth());
        datePicker.setOnDismissListener(dialog -> datePicker = null);
        if (state != null) datePicker.onRestoreInstanceState(state);
        datePicker.show();
    }

    @Override protected void onResume() {
        super.onResume();
        stateSaved = false;
        if (pickOnOpen) {
            pickOnOpen = false;
            pickImage();
        }
        importPendingImage();
    }

    private void pickImage() {
        avatarError = "";
        updateImportControls();
        Intent intent = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? new Intent(MediaStore.ACTION_PICK_IMAGES)
                : new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        try {
            startActivityForResult(intent, PICK_IMAGE);
        } catch (ActivityNotFoundException error) {
            avatarError = getString(R.string.shell_image_picker_retry);
            updateImportControls();
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_IMAGE || result != Activity.RESULT_OK || data == null || data.getData() == null) return;
        pendingImage = data.getData();
        importPendingImage();
    }

    private void importPendingImage() {
        if (pendingImage == null || importing || stateSaved) return;
        importing = true;
        updateImportControls();
        Uri source = pendingImage;
        Context app = getApplicationContext();
        new Thread(() -> {
            String path;
            try {
                path = UserProfile.importAvatar(app, source);
            } catch (IOException | SecurityException error) {
                path = null;
            }
            String result = path;
            runOnUiThread(() -> finishImport(app, result));
        }, "profile-avatar-import").start();
    }

    private void finishImport(Context app, String path) {
        importing = false;
        // The saved draft still owns its staged file and will retry the pending URI.
        if (stateSaved || isFinishing() || isDestroyed()) {
            if (path != null) UserProfile.discard(app, path);
            return;
        }
        pendingImage = null;
        if (path == null) {
            avatarError = getString(R.string.shell_image_read_retry);
        } else {
            avatarError = "";
            discardStaged(app);
            stagedAvatar = path;
            UserProfile.showAvatar(portrait, path);
        }
        updateImportControls();
    }

    private void updateImportControls() {
        boolean ready = pendingImage == null;
        String action = ready ? (avatarError.isEmpty() ? getString(R.string.shell_change_avatar) : avatarError) : getString(R.string.shell_avatar_importing);
        avatarAction.setText(action);
        avatarRow.setContentDescription(action);
        avatarRow.setEnabled(ready);
        save.setEnabled(ready);
        save.setAlpha(ready ? 1f : .55f);
    }

    private String avatarPath() {
        return stagedAvatar.isEmpty() ? original.avatar : stagedAvatar;
    }

    private void saveProfile() {
        saveError.setVisibility(View.GONE);
        try {
            UserProfile.save(this, nickname.getText().toString(), birthday, bio.getText().toString(), avatarPath());
        } catch (DateTimeParseException error) {
            showHint(birthdayError, getString(R.string.shell_birthday_error));
            birthdayError.requestRectangleOnScreen(new android.graphics.Rect(0, 0, dp(48), dp(28)));
            return;
        } catch (IllegalArgumentException error) {
            avatarError = getString(R.string.shell_avatar_unavailable);
            updateImportControls();
            avatarRow.requestRectangleOnScreen(new android.graphics.Rect(0, 0, avatarRow.getWidth(), avatarRow.getHeight()));
            return;
        } catch (UncheckedIOException error) {
            showHint(saveError, getString(R.string.shell_profile_save_error));
            return;
        }
        stagedAvatar = "";
        setResult(RESULT_OK);
        finish();
    }

    private void discardStaged(Context context) {
        if (!stagedAvatar.isEmpty()) UserProfile.discard(context, stagedAvatar);
        stagedAvatar = "";
    }

    private TextView fieldHint() {
        TextView hint = label("", 14, SECONDARY);
        hint.setPadding(dp(12), dp(4), dp(12), dp(4));
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hint.setVisibility(View.GONE);
        return hint;
    }

    private void showHint(TextView hint, String message) {
        hint.setVisibility(View.VISIBLE);
        hint.setText(message);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        stateSaved = true;
        out.putString("birthday", birthday);
        out.putString("stagedAvatar", stagedAvatar);
        out.putParcelable("pendingImage", pendingImage);
        out.putBoolean("pickOnOpen", pickOnOpen);
        if (datePicker != null && datePicker.isShowing()) out.putBundle("datePicker", datePicker.onSaveInstanceState());
    }

    @Override protected void onDestroy() {
        if (datePicker != null) datePicker.dismiss();
        if (isFinishing()) discardStaged(this);
        super.onDestroy();
    }

    private Button button(String text, boolean primary) {
        Button button = new GlassPress.TextButton(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        glass.text(button, 15, primary ? Color.WHITE : GREEN);
        button.setMinHeight(dp(48));
        button.setMinWidth(dp(48));
        button.setPadding(dp(14), dp(8), dp(14), dp(8));
        button.setStateListAnimator(null);
        int tint = primary ? 0xff217d5e : glass.surfaceColor(0xedffffff, .9f);
        button.setBackgroundTintList(null);
        var face = glass.controlDrawable(button, tint);
        if (glass.experimentalGlass()) {
            button.setBackground(face);
            GlassPress.attach(button);
        } else {
            button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2416332c), face, null));
        }
        return button;
    }

    private GradientDrawable shape(int radius, int light, int shade, int rim) {
        GradientDrawable shape;
        if (glass.experimentalGlass()) {
            shape = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[]{glass.surfaceColor(light,.9f), glass.surfaceColor(shade,.9f)});
        } else {
            shape = new GradientDrawable();
            shape.setColor(glass.surfaceColor(shade, .9f));
        }
        shape.setCornerRadius(dp(radius));
        shape.setStroke((rim | 0xff000000) == Color.WHITE ? 1 : dp(1),
                (rim | 0xff000000) == Color.WHITE ? glass.edge(rim) : glass.ink(rim));
        return shape;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(String text, int size, int color) {
        TextView label = new TextView(this);
        label.setText(text);
        glass.text(label, size, color);
        label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return label;
    }

    private LinearLayout.LayoutParams spaced(int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        params.topMargin = dp(top);
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
