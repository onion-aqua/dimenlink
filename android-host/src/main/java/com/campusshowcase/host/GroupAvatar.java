package com.campusshowcase.host;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.widget.ImageView;
import java.util.List;

final class GroupAvatar extends Drawable {
    private final Drawable[] portraits;
    private final Paint background = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path mask = new Path();

    static void apply(ImageView view, List<String> members, GlassUi glass) {
        apply(view, members, glass, "");
    }

    static void apply(ImageView view, List<String> members, GlassUi glass, String path) {
        if (!path.isEmpty() && new java.io.File(path).isFile()) {
            ChatImages.load(view, path, 256, true, loaded -> {
                if (!loaded) apply(view, members, glass);
            });
        } else {
            view.setTag(null);
            view.setImageDrawable(new GroupAvatar(view, members, glass));
        }
    }

    private GroupAvatar(ImageView view, List<String> members, GlassUi glass) {
        background.setColor(glass.dark ? 0xff253e36 : 0xffdcece4);
        portraits = new Drawable[Math.min(4, Math.max(1, members.size()))];
        for (int i = 0; i < portraits.length; i++) {
            var person = members.isEmpty() ? null : ModelContacts.find(members.get(i));
            portraits[i] = view.getContext().getDrawable(person == null ? R.drawable.campus_chat_logo : person.portrait);
        }
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        float size = Math.min(bounds.width(), bounds.height());
        float left = bounds.exactCenterX() - size / 2;
        float top = bounds.exactCenterY() - size / 2;
        mask.rewind();
        mask.addCircle(bounds.exactCenterX(), bounds.exactCenterY(), size / 2, Path.Direction.CW);
        int save = canvas.save();
        canvas.clipPath(mask);
        canvas.drawRect(bounds, background);
        float gap = size * .035f;
        float half = (size - gap) / 2;
        for (int i = 0; i < portraits.length; i++) {
            boolean wide = portraits.length == 1 || portraits.length == 3 && i == 2;
            float x = left + (i % 2) * (half + gap);
            float y = top + (i / 2) * (half + gap);
            drawPortrait(canvas, portraits[i], x, y, wide ? size : half, portraits.length <= 2 ? size : half);
        }
        canvas.restoreToCount(save);
    }

    private void drawPortrait(Canvas canvas, Drawable portrait, float x, float y, float width, float height) {
        int save = canvas.save();
        canvas.clipRect(x, y, x + width, y + height);
        int nativeWidth = Math.max(1, portrait.getIntrinsicWidth());
        int nativeHeight = Math.max(1, portrait.getIntrinsicHeight());
        float scale = Math.max(width / nativeWidth, height / nativeHeight);
        float contentWidth = scale * nativeWidth;
        float contentHeight = scale * nativeHeight;
        float left = x + (width - contentWidth) / 2;
        float top = y + (height - contentHeight) / 2;
        portrait.setBounds(Math.round(left), Math.round(top), Math.round(left + contentWidth), Math.round(top + contentHeight));
        portrait.draw(canvas);
        canvas.restoreToCount(save);
    }

    @Override public void getOutline(Outline outline) { outline.setOval(getBounds()); }
    @Override public void setAlpha(int alpha) { for (Drawable portrait : portraits) portrait.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { for (Drawable portrait : portraits) portrait.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
