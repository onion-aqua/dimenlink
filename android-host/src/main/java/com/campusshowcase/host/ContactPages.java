package com.campusshowcase.host;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

public final class ContactPages {
    public interface Actions {
        void chat(String id);
        void profile(String id);
        void addFriends();
        boolean groupChatsAvailable();
        void createGroup();
        void openGroup(String id);
        void timeline();
        void back();
        boolean unread(String id);
        boolean pinned(String id);
        void setPinned(String id, boolean value);
    }

    private static final int INK = 0xff152f26, MUTED = 0xff465f56, GREEN = 0xff125c3c;
    private static final int PEARL = 0xadf9fffc;
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final Context context;
    private final GlassUi glass;
    private final Actions actions;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Directory currentInbox;
    private Directory currentDiscovery;
    private Filter inboxFilter = Filter.ALL;

    public ContactPages(Context context, GlassUi glass, Actions actions) {
        this.context = context;
        this.glass = glass;
        this.actions = actions;
    }

    public View inbox(List<ModelContacts.Person> contacts, Map<String, String> previews, Map<String, Long> replyTimes,
                      List<GroupChats.Group> groups) {
        Directory page = new Directory(true);
        page.replace(new ArrayList<>(contacts), new HashMap<>(previews), Map.copyOf(replyTimes), List.copyOf(groups));
        currentInbox = page;
        return page.root;
    }

    void resetInboxFilter() {
        inboxFilter = Filter.ALL;
    }

    /** Accepts a new snapshot for the last inbox view, including from a worker thread. */
    public void refreshInbox(List<ModelContacts.Person> contacts, Map<String, String> previews,
                             Map<String, Long> replyTimes, List<GroupChats.Group> groups) {
        Directory page = currentInbox;
        if (page == null) return;
        List<ModelContacts.Person> people = new ArrayList<>(contacts);
        Map<String, String> summaries = new HashMap<>(previews);
        Map<String, Long> replies = Map.copyOf(replyTimes);
        List<GroupChats.Group> groupSnapshot = List.copyOf(groups);
        main.post(() -> {
            if (page == currentInbox) page.replace(people, summaries, replies, groupSnapshot);
        });
    }

    public View discover(List<ModelContacts.Person> people, Map<String, String> summaries) {
        currentDiscovery = new Directory(false);
        refreshDiscovery(people, summaries);
        return currentDiscovery.root;
    }

    void refreshDiscovery(List<ModelContacts.Person> people, Map<String, String> summaries) {
        if (currentDiscovery != null) currentDiscovery.replace(people, summaries, Map.of(), List.of());
    }

    private enum Filter {
        ALL(R.string.shell_filter_all), UNREAD(R.string.shell_filter_unread),
        TIMELINE(R.string.life_calendar_shortcut), GROUPS(R.string.inbox_groups);

        final int label;
        Filter(int label) { this.label = label; }
    }

    private record Entry(String id, String title, String summary, int portrait, boolean group,
                         boolean unread, boolean pinned, long activityAt, List<String> members, String avatar) {}

    private final class Directory extends BaseAdapter {
        final boolean home;
        final LinearLayout root = page();
        final ListView list = ElasticViewport.list(context);
        final TextView empty = text("", 15, MUTED, false);
        final EditText search = new EditText(context);
        final FrameLayout searchPanel;
        final LinearLayout filters = row();
        List<Entry> visible = Collections.emptyList();
        List<Entry> drawn = visible;
        List<ModelContacts.Person> people = Collections.emptyList();
        List<GroupChats.Group> groups = Collections.emptyList();
        Map<String, String> summaries = Collections.emptyMap();
        Map<String, Long> replyTimes = Map.of();
        Filter selected;
        int rowHeight = dp(82);

        Directory(boolean home) {
            this.home = home;
            selected = home && (inboxFilter != Filter.GROUPS || actions.groupChatsAvailable())
                    ? inboxFilter : Filter.ALL;
            searchPanel = glass.panel(24, home ? GlassUi.CLEAR_GLASS : PEARL);
            root.addView(home ? inboxHeader() : subheader(context.getString(R.string.shell_add_friend)));
            setupSearch();
            root.addView(searchPanel, spaced(MATCH_PARENT, WRAP_CONTENT, 8));
            if (home) {
                searchPanel.setVisibility(View.GONE);
                root.addView(filters, spaced(MATCH_PARENT, WRAP_CONTENT, 5));
                showFilters();
            }

            FrameLayout results = new FrameLayout(context);
            root.addView(results, spaced(MATCH_PARENT, MATCH_PARENT, 8));
            list.setDivider(null);
            list.setSelector(new ColorDrawable(0));
            list.setVerticalScrollBarEnabled(false);
            list.setItemsCanFocus(true);
            if (home) {
                int inset = glass.experimentalGlass() ? glass.dockInset() : 0;
                if (inset > 0) {
                    View clearance = new android.widget.Space(context);
                    clearance.setLayoutParams(new android.widget.AbsListView.LayoutParams(MATCH_PARENT, inset));
                    list.addFooterView(clearance, null, false);
                }
                list.addOnLayoutChangeListener((v, left, top, right, bottom, ol, ot, or, ob) -> {
                    int height = Math.max(dp(82), (bottom - top - inset - dp(8)) / 8);
                    if (height != rowHeight) {
                        rowHeight = height;
                        list.post(this::notifyDataSetChanged);
                    }
                });
            }
            results.addView(ElasticViewport.wrap(list));
            empty.setGravity(Gravity.CENTER);
            results.addView(empty);
            list.setEmptyView(empty);
            list.setAdapter(this);
        }

        private LinearLayout inboxHeader() {
            LinearLayout bar = row();
            TextView brand = text(context.getString(R.string.shell_app_name), 24, INK, true);
            brand.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            brand.setSingleLine();
            brand.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams title = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
            title.setMarginEnd(dp(8));
            bar.addView(brand, title);
            bar.addView(glass.icon("search", context.getString(R.string.shell_search_chats), this::toggleSearch), square(48));
            LinearLayout.LayoutParams edge = square(48);
            edge.setMarginStart(dp(8));
            View plus = glass.icon("circlePlus", context.getString(R.string.inbox_add_menu), null);
            plus.setOnClickListener(this::addMenu);
            bar.addView(plus, edge);
            return bar;
        }

        private void addMenu(View anchor) {
            PopupMenu menu = new PopupMenu(context, anchor, Gravity.END);
            menu.getMenu().add(0, 1, 0, R.string.shell_add_friend).setOnMenuItemClickListener(item -> {
                actions.addFriends();
                return true;
            });
            if (actions.groupChatsAvailable()) {
                menu.getMenu().add(0, 2, 0, R.string.inbox_create_group).setOnMenuItemClickListener(item -> {
                    actions.createGroup();
                    return true;
                });
            }
            showMenu(anchor, menu, Gravity.END);
        }

        private void setupSearch() {
            LinearLayout box = row();
            box.setPadding(dp(14), 0, dp(12), 0);
            box.addView(glass.glyph("search", MUTED), square(20));
            search.setBackgroundColor(0);
            search.setId(android.R.id.input);
            search.setSingleLine(true);
            search.setInputType(InputType.TYPE_CLASS_TEXT);
            search.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            search.setHintTextColor(glass.ink(MUTED));
            glass.text(search, 16, INK);
            search.setHint(home ? context.getString(R.string.shell_search_chat_hint) : context.getString(R.string.shell_search_contact_hint));
            search.setPadding(dp(10), dp(8), 0, dp(8));
            search.setMinHeight(dp(48));
            search.setOnEditorActionListener((view, action, event) -> {
                if (action != EditorInfo.IME_ACTION_SEARCH) return false;
                hideKeyboard();
                return true;
            });
            search.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                public void onTextChanged(CharSequence s, int start, int before, int count) { filter(false); }
                public void afterTextChanged(Editable s) {}
            });
            box.addView(search, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
            searchPanel.addView(box);
        }

        private void toggleSearch() {
            if (searchPanel.getVisibility() == View.VISIBLE) {
                hideKeyboard();
                root.requestFocus();
                search.setText("");
                searchPanel.setVisibility(View.GONE);
            } else {
                searchPanel.setVisibility(View.VISIBLE);
                search.requestFocus();
                search.post(() -> context.getSystemService(InputMethodManager.class)
                        .showSoftInput(search, InputMethodManager.SHOW_IMPLICIT));
            }
        }

        private void hideKeyboard() {
            context.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(search.getWindowToken(), 0);
        }

        private void showFilters() {
            filters.removeAllViews();
            for (Filter choice : Filter.values()) {
                if (choice != Filter.GROUPS || actions.groupChatsAvailable()) chip(choice);
            }
        }

        private void chip(Filter choice) {
            boolean active = selected == choice;
            FrameLayout hit = new FrameLayout(context);
            int selectedTint = glass.dark ? 0xff414754 : 0xff12823a;
            FrameLayout pill = glass.control(active ? selectedTint : GlassUi.CLEAR_GLASS);
            int ink = active ? 0xffffffff : MUTED;
            LinearLayout face = row();
            face.setGravity(Gravity.CENTER);
            face.setPadding(0, dp(6), 0, dp(6));
            if (choice == Filter.GROUPS) face.addView(glass.glyph("people", ink), square(15));
            TextView caption = text(context.getString(choice.label), 14, ink, active);
            caption.setPadding(dp(2), 0, dp(2), 0);
            caption.setSingleLine();
            caption.setEllipsize(TextUtils.TruncateAt.END);
            face.addView(caption);
            pill.addView(face);
            hit.addView(pill, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER));
            hit.setMinimumHeight(dp(48));
            hit.setSelected(active);
            click(hit, context.getString(choice.label), () -> {
                if (choice == Filter.TIMELINE) actions.timeline();
                else select(choice);
            });
            var feedback = hit.getForeground();
            hit.setForeground(null);
            pill.setDuplicateParentStateEnabled(true);
            if (glass.experimentalGlass()) GlassPress.attach(pill);
            else pill.setForeground(feedback);
            LinearLayout.LayoutParams slot = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
            if (choice != Filter.ALL) slot.setMarginStart(dp(8));
            filters.addView(hit, slot);
        }

        private void select(Filter choice) {
            if (selected == choice) return;
            selected = choice;
            inboxFilter = choice;
            showFilters();
            filter(false);
        }

        private void pinMenu(View anchor, String id) {
            boolean next = !actions.pinned(id);
            PopupMenu menu = new PopupMenu(context, anchor);
            menu.getMenu().add(0, 1, 0, next ? R.string.inbox_pin : R.string.inbox_unpin).setOnMenuItemClickListener(item -> {
                actions.setPinned(id, next);
                filter(false);
                return true;
            });
            showMenu(anchor, menu, Gravity.START);
        }

        private void showMenu(View anchor, PopupMenu menu, int gravity) {
            if (glass.fullGlass()) GlassContactMenu.show(anchor, menu.getMenu(), glass, gravity);
            else menu.show();
        }

        void replace(List<ModelContacts.Person> people, Map<String, String> summaries, Map<String, Long> replyTimes,
                     List<GroupChats.Group> groups) {
            this.people = people;
            this.summaries = summaries;
            this.replyTimes = replyTimes;
            this.groups = groups;
            filter(true);
        }

        private List<Entry> matchingEntries(String query) {
            var entries = new ArrayList<Entry>();
            if (selected != Filter.GROUPS) {
                for (ModelContacts.Person person : people) {
                    boolean unread = home && actions.unread(person.id);
                    if (selected == Filter.UNREAD && !unread) continue;
                    String preview = summaries.getOrDefault(person.id, home ? "" : person.id);
                    if (!query.isEmpty() && !matches(person.name, query) && !matches(person.id, query)
                            && !matches(preview, query)) continue;
                    entries.add(new Entry(person.id, person.name, preview, person.portrait,
                            false, unread, home && actions.pinned(person.id), replyTimes.getOrDefault(person.id, 0L), List.of(), ""));
                }
            }
            if (home && selected != Filter.UNREAD) {
                for (var group : groups) {
                    if (!query.isEmpty() && !matches(group.displayTitle(), query) && !matches(group.title(), query) && !matches(group.preview(), query)) continue;
                    String preview = group.preview().isEmpty()
                            ? context.getString(R.string.group_member_count, group.members().size())
                            : group.preview().replace('\n', ' ');
                    entries.add(new Entry(group.id(), group.displayTitle(), preview,
                            0, true, false, false, group.updatedAt(), group.members(), group.avatar()));
                }
            }
            if (home) {
                entries.sort(Comparator.comparing(Entry::pinned).reversed()
                        .thenComparing(Comparator.comparingLong((Entry entry) -> entry.pinned() ? 0 : entry.activityAt()).reversed()));
            }
            return entries;
        }

        private void filter(boolean keepPosition) {
            ContactRow first = keepPosition && list.getChildAt(0) instanceof ContactRow row ? row : null;
            String anchor = first == null ? null : first.entry.id();
            int offset = first == null ? 0 : first.getTop();
            int oldPosition = list.getFirstVisiblePosition();
            boolean atTop = oldPosition == 0 && offset >= list.getPaddingTop();
            int anchorIndex = -1;
            String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            var next = matchingEntries(query);
            for (int i = 0; anchor != null && i < next.size(); i++) {
                if (next.get(i).id().equals(anchor)) {
                    anchorIndex = i;
                    break;
                }
            }
            if (!query.isEmpty()) empty.setText(context.getString(R.string.shell_no_contact_matches));
            else if (selected == Filter.UNREAD) empty.setText(context.getString(R.string.shell_no_unread_chats));
            else if (selected == Filter.GROUPS) empty.setText(context.getString(R.string.inbox_no_groups));
            else empty.setText(home ? context.getString(R.string.shell_no_chats) : context.getString(R.string.shell_no_contacts));
            if (visible.equals(next)) return;
            if (root.isLaidOut() && root.isShown()) HostMotion.beforeDraw(root, this::revealChanges);
            else drawn = next;
            visible = next;
            notifyDataSetChanged();
            if (!visible.isEmpty()) {
                int position = anchorIndex >= 0 ? anchorIndex : Math.min(oldPosition, visible.size() - 1);
                list.setSelectionFromTop(first == null || atTop ? 0 : position, atTop ? 0 : offset);
            }
        }

        private void revealChanges() {
            var previous = drawn;
            drawn = visible;
            if (visible.equals(previous)) return;
            if (visible.isEmpty() && !previous.isEmpty()) HostMotion.content(empty);
            for (int i = 0; i < list.getChildCount(); i++) {
                if (!(list.getChildAt(i) instanceof ContactRow row)) continue;
                var entry = visible.get(list.getFirstVisiblePosition() + i);
                if (!previous.contains(entry)) HostMotion.content(row);
            }
        }

        @Override public int getCount() { return visible.size(); }
        @Override public Entry getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convert, ViewGroup parent) {
            ContactRow item = convert == null ? new ContactRow(this) : (ContactRow) convert;
            item.bind(getItem(position), rowHeight);
            return item;
        }
    }

    private final class ContactRow extends FrameLayout {
        final ImageView photo = avatar();
        final FrameLayout portrait = new FrameLayout(context);
        final View pin = glass.glyph("pin", GREEN);
        final TextView name;
        final TextView detail = text("", 14, MUTED, false);
        final FrameLayout card;
        final LinearLayout line = row();
        final View unreadDot = new View(context);
        final boolean home;
        Entry entry;

        ContactRow(Directory directory) {
            super(context);
            home = directory.home;
            card = home ? glass.inboxRow(19) : glass.panel(19, PEARL);
            name = text("", home ? 19 : 17, INK, true);
            setPadding(0, 0, 0, dp(8));
            addView(card, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
            line.setPadding(dp(12), dp(8), dp(16), dp(8));
            card.addView(line, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
            line.addView(portrait, square(48));
            portrait.addView(photo, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
            if (home) {
                click(photo, null, () -> actions.profile(entry.id()));
            }
            LinearLayout copy = column();
            LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
            space.setMarginStart(dp(13));
            line.addView(copy, space);
            name.setSingleLine();
            name.setEllipsize(TextUtils.TruncateAt.END);
            detail.setMaxLines(home ? 1 : 2);
            detail.setEllipsize(TextUtils.TruncateAt.END);
            copy.addView(name);
            copy.addView(detail, spaced(MATCH_PARENT, WRAP_CONTENT, 2));
            if (home) {
                int color = glass.dark ? 0xff73adff : GREEN;
                if (glass.fullGlass()) {
                    unreadDot.setBackground(glass.surfaceDrawable(unreadDot, color, 4));
                } else {
                    GradientDrawable dot = new GradientDrawable();
                    dot.setShape(GradientDrawable.OVAL);
                    dot.setColor(color);
                    unreadDot.setBackground(dot);
                }
                unreadDot.setContentDescription(context.getString(R.string.shell_filter_unread));
                LinearLayout.LayoutParams mark = square(8);
                mark.setMarginStart(dp(8));
                line.addView(unreadDot, mark);
                FrameLayout.LayoutParams pinPosition = new FrameLayout.LayoutParams(dp(15), dp(15),
                        Gravity.TOP | Gravity.START);
                pinPosition.topMargin = dp(4);
                pinPosition.setMarginStart(dp(5));
                card.addView(pin, pinPosition);
                View.OnLongClickListener hold = v -> {
                    if (entry.group()) return false;
                    directory.pinMenu(v, entry.id());
                    return true;
                };
                card.setOnLongClickListener(hold);
                photo.setOnLongClickListener(hold);
            }
            click(card, null, () -> {
                if (entry.group()) actions.openGroup(entry.id());
                else if (home) actions.chat(entry.id());
                else actions.profile(entry.id());
            });
        }

        void bind(Entry next, int rowHeight) {
            if (!next.equals(entry)) {
                animate().cancel();
                setAlpha(1f);
            }
            entry = next;
            if (entry.group()) GroupAvatar.apply(photo, entry.members(), glass, entry.avatar());
            else photo.setImageResource(entry.portrait());
            if (home) {
                line.setMinimumHeight(rowHeight - dp(8));
                int size = Math.max(dp(56), Math.min(dp(68), rowHeight - dp(26)));
                ViewGroup.LayoutParams portraitSize = portrait.getLayoutParams();
                if (portraitSize.height != size) {
                    portraitSize.width = size;
                    portraitSize.height = size;
                    portrait.setLayoutParams(portraitSize);
                }
                photo.setClickable(!entry.group());
                photo.setLongClickable(!entry.group());
                photo.setFocusable(!entry.group());
                photo.setContentDescription(entry.group() ? null
                        : context.getString(R.string.shell_view_contact, entry.title()));
                card.setLongClickable(!entry.group());
                pin.setVisibility(entry.pinned() ? VISIBLE : GONE);
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    card.setStateDescription(entry.pinned() ? context.getString(R.string.inbox_pinned) : null);
                }
                unreadDot.setVisibility(entry.unread() ? VISIBLE : GONE);
            }
            name.setText(entry.title());
            detail.setText(entry.summary());
        }
    }

    private static boolean matches(String value, String query) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(query);
    }

    private ImageView avatar() {
        if (glass.fullGlass()) {
            ImageView photo = new GlassPortrait(context, glass, 0xbde0efe6);
            photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
            return photo;
        }
        ImageView view = new ImageView(context);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable backing = new GradientDrawable();
        backing.setShape(GradientDrawable.OVAL);
        backing.setColor(0xffe0efe6);
        view.setBackground(backing);
        view.setClipToOutline(true);
        return view;
    }

    private View subheader(String title) {
        return new DetailHeader(context, glass, title, "", actions::back, null);
    }

    private LinearLayout page() {
        LinearLayout root = column();
        root.setPadding(dp(16), dp(8), dp(16), 0);
        root.setFocusableInTouchMode(true);
        return root;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private LinearLayout row() {
        LinearLayout line = new LinearLayout(context);
        line.setGravity(Gravity.CENTER_VERTICAL);
        return line;
    }

    private TextView text(String value, int sp, int ink, boolean medium) {
        TextView text = new TextView(context);
        text.setText(value);
        glass.text(text, sp, ink);
        if (medium) text.setTypeface(MEDIUM);
        return text;
    }

    private void click(View view, String label, Runnable action) {
        if (label != null) view.setContentDescription(label);
        view.setFocusable(true);
        view.setOnClickListener(v -> action.run());
        view.setForeground(new RippleDrawable(ColorStateList.valueOf(0x221b704d), null, new ColorDrawable(-1)));
    }

    private LinearLayout.LayoutParams square(int size) {
        return new LinearLayout.LayoutParams(dp(size), dp(size));
    }

    private LinearLayout.LayoutParams spaced(int width, int height, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, height);
        p.topMargin = dp(top);
        return p;
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
