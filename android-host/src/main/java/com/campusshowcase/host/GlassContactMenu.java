package com.campusshowcase.host;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.BaseAdapter;
import android.widget.CheckedTextView;
import android.widget.FrameLayout;
import android.widget.ListPopupWindow;
import android.widget.ListView;
import android.widget.TextView;

final class GlassContactMenu extends BaseAdapter {
    private final Menu menu;
    private final GlassUi glass;

    private GlassContactMenu(Menu menu, GlassUi glass) {
        this.menu = menu;
        this.glass = glass;
    }

    static void show(View anchor, Menu menu, GlassUi glass) {
        show(anchor, menu, glass, Gravity.START);
    }

    static void show(View anchor, Menu menu, GlassUi glass, int gravity) {
        show(anchor, menu, glass, gravity, null, false);
    }

    static void show(View anchor, Menu menu, GlassUi glass, int gravity, GlassScene liveMap) {
        show(anchor, menu, glass, gravity, liveMap, true);
    }

    private static void show(View anchor, Menu menu, GlassUi glass, int gravity, GlassScene liveMap, boolean world) {
        Context context = anchor.getContext();
        GlassContactMenu rows = new GlassContactMenu(menu, glass);
        ListPopupWindow popup = new ListPopupWindow(context);
        popup.setAnchorView(anchor);
        popup.setDropDownGravity(gravity);
        popup.setModal(true);
        popup.setAdapter(rows);
        Rect visible = new Rect();
        anchor.getWindowVisibleDisplayFrame(visible);
        float density = context.getResources().getDisplayMetrics().density;
        int width = Math.round(168 * density);
        FrameLayout host = anchor.getRootView().findViewById(android.R.id.content);
        for (int i = 0; i < rows.getCount(); i++) {
            View row = rows.getView(i, null, host);
            row.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
            width = Math.max(width, row.getMeasuredWidth());
        }
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setContentWidth(Math.min(width, visible.width()));
        popup.setAnimationStyle(0);
        popup.setOnItemClickListener((parent, v, position, id) -> {
            popup.dismiss();
            menu.performIdentifierAction(rows.getItem(position).getItemId(), 0);
        });
        popup.show();
        ListView list = popup.getListView();
        list.setBackgroundColor(Color.TRANSPARENT);
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 16 * density);
            }
        });
        list.setClipToOutline(true);

        int tint = glass.dark ? 0xe0253432 : 0xe6f6fff9;
        View surface = world ? GlassScene.worldPanel(context, glass, liveMap, tint, 16) : new View(context);
        surface.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (!world) surface.setBackground(glass.surfaceDrawable(surface, 0xe6f6fff9, 16));
        host.addView(surface, new FrameLayout.LayoutParams(0, 0, Gravity.LEFT | Gravity.TOP));
        int[] hostXY = new int[2], listXY = new int[2];
        ViewTreeObserver.OnPreDrawListener placement = () -> {
            host.getLocationOnScreen(hostXY);
            list.getLocationOnScreen(listXY);
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surface.getLayoutParams();
            if (lp.width != list.getWidth() || lp.height != list.getHeight()) {
                lp.width = list.getWidth();
                lp.height = list.getHeight();
                surface.setLayoutParams(lp);
            }
            surface.setX(listXY[0] - hostXY[0]);
            surface.setY(listXY[1] - hostXY[1]);
            return true;
        };
        list.getViewTreeObserver().addOnPreDrawListener(placement);
        popup.setOnDismissListener(() -> {
            if (list.getViewTreeObserver().isAlive())
                list.getViewTreeObserver().removeOnPreDrawListener(placement);
            host.removeView(surface);
        });
    }

    @Override public int getCount() { return menu.size(); }
    @Override public MenuItem getItem(int index) { return menu.getItem(index); }
    @Override public long getItemId(int index) { return getItem(index).getItemId(); }
    @Override public boolean areAllItemsEnabled() { return false; }
    @Override public boolean isEnabled(int index) { return getItem(index).isEnabled(); }
    @Override public int getViewTypeCount() { return 2; }
    @Override public int getItemViewType(int index) {
        MenuItem item = getItem(index);
        if (item.getActionView() != null) return IGNORE_ITEM_VIEW_TYPE;
        return item.isCheckable() ? 1 : 0;
    }

    @Override public View getView(int position, View recycled, ViewGroup parent) {
        MenuItem item = getItem(position);
        if (item.getActionView() != null) return item.getActionView();
        int layout = item.isCheckable() ? android.R.layout.simple_list_item_single_choice : android.R.layout.simple_list_item_1;
        TextView title = recycled == null
                ? (TextView) LayoutInflater.from(parent.getContext()).inflate(layout, parent, false)
                : (TextView) recycled;
        title.setText(item.getTitle());
        title.setEnabled(item.isEnabled());
        title.setAlpha(item.isEnabled() ? 1f : .55f);
        glass.text(title, 16, 0xff152f26);
        if (title instanceof CheckedTextView check) {
            check.setCheckMarkTintList(ColorStateList.valueOf(glass.ink(0xff125c3c)));
            check.setChecked(item.isChecked());
        }
        return title;
    }
}
