package com.campusshowcase.host;

import android.graphics.Matrix;
import android.view.View;
import android.view.ViewParent;

/** Maps a point in the backdrop into the recipient, including animated ancestor transforms. */
final class BackdropTransform {
    final Matrix sourceToLocal = new Matrix();
    private final Matrix sourceToWindow = new Matrix(), localToWindow = new Matrix();
    private final Matrix inverse = new Matrix(), next = new Matrix();
    private final int[] origin = new int[2];

    boolean update(View source, View recipient) {
        sourceToWindow.reset();
        localToWindow.reset();
        boolean acrossWindows = source.getRootView() != recipient.getRootView();
        toWindow(source, sourceToWindow, acrossWindows);
        toWindow(recipient, localToWindow, acrossWindows);
        if (!localToWindow.invert(inverse)) return false;
        next.setConcat(inverse, sourceToWindow);
        if (next.equals(sourceToLocal)) return false;
        sourceToLocal.set(next);
        return true;
    }

    private void toWindow(View view, Matrix result, boolean acrossWindows) {
        ViewParent parent = view.getParent();
        if (parent instanceof View group) {
            toWindow(group, result, acrossWindows);
            result.preTranslate(view.getLeft() - group.getScrollX(), view.getTop() - group.getScrollY());
            if (!view.getMatrix().isIdentity()) result.preConcat(view.getMatrix());
            GlassPress.mapToBackdrop(view, result);
        } else if (acrossWindows) {
            view.getLocationOnScreen(origin);
            result.setTranslate(origin[0], origin[1]);
        }
    }
}
