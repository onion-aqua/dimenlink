package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.KeyEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.List;

final class MemoryFlowCanvas extends FrameLayout {
    static final class Node {
        final View view;
        final int color;
        final List<Node> children = new ArrayList<>();
        float column;
        int depth;

        Node(View view, int color) {
            this.view = view;
            this.color = color;
        }
    }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Diagram diagram;
    private final ScaleGestureDetector zoomGesture;
    private final int touchSlop, width, height, horizontalGap, verticalGap, padding;
    private final int gridColor;
    private Node origin;
    private int diagramWidth, diagramHeight;
    private float scale = 1, offsetX, offsetY, downX, downY, lastX, lastY;
    private boolean dragging;

    MemoryFlowCanvas(Context context, boolean dark) {
        super(context);
        width = dp(140);
        height = dp(76);
        horizontalGap = dp(18);
        verticalGap = dp(44);
        padding = dp(20);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        gridColor = dark ? 0x40b2dedb : 0x40507972;
        setWillNotDraw(false);
        diagram = new Diagram(context);
        diagram.setPivotX(0);
        diagram.setPivotY(0);
        addView(diagram, new LayoutParams(1, 1));
        zoomGesture = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                zoom(scale * detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
    }

    void show(Node root) {
        origin = root;
        diagram.removeAllViews();
        diagram.nodes.clear();
        diagram.nodes.add(root);
        root.depth = 0;
        int deepest = 0;
        for (int i = 0; i < diagram.nodes.size(); i++) {
            Node parent = diagram.nodes.get(i);
            deepest = Math.max(deepest, parent.depth);
            for (Node child : parent.children) {
                child.depth = parent.depth + 1;
                diagram.nodes.add(child);
            }
        }
        // Walk leaves left to right, then center each parent over its span.
        var pending = new java.util.ArrayDeque<Node>();
        pending.push(root);
        int leaves = 0;
        while (!pending.isEmpty()) {
            Node node = pending.pop();
            if (node.children.isEmpty()) node.column = leaves++;
            for (int i = node.children.size() - 1; i >= 0; i--) pending.push(node.children.get(i));
        }
        for (int i = diagram.nodes.size() - 1; i >= 0; i--) {
            Node node = diagram.nodes.get(i);
            if (!node.children.isEmpty()) node.column =
                    (node.children.get(0).column + node.children.get(node.children.size() - 1).column) * .5f;
            if (node.view.getParent() == null) {
                var slot = new LayoutParams(width, height);
                slot.leftMargin = Math.round(center(node) - width * .5f);
                slot.topMargin = top(node);
                diagram.addView(node.view, 0, slot);
            }
        }
        diagramWidth = padding * 2 + leaves * width + Math.max(0, leaves - 1) * horizontalGap;
        diagramHeight = padding * 2 + height + deepest * (height + verticalGap);
        diagram.setLayoutParams(new LayoutParams(diagramWidth, diagramHeight));
        diagram.invalidate();
        reset();
    }

    private float center(Node node) { return padding + width * .5f + node.column * (width + horizontalGap); }
    private int top(Node node) { return padding + node.depth * (height + verticalGap); }

    void reset() {
        if (origin == null || getWidth() == 0) return;
        scale = Math.max(.75f, Math.min(1f, (float) getWidth() / diagramWidth));
        offsetX = getWidth() * .5f - center(origin) * scale;
        offsetY = 0;
        transform();
    }

    private void zoom(float target, float x, float y) {
        float next = Math.max(.55f, Math.min(1.65f, target));
        float ratio = next / scale;
        offsetX = x - (x - offsetX) * ratio;
        offsetY = y - (y - offsetY) * ratio;
        scale = next;
        transform();
    }

    private void transform() {
        offsetX = clamp(offsetX, getWidth(), diagramWidth * scale, true);
        offsetY = clamp(offsetY, getHeight(), diagramHeight * scale, false);
        diagram.setScaleX(scale);
        diagram.setScaleY(scale);
        diagram.setTranslationX(offsetX);
        diagram.setTranslationY(offsetY);
        invalidate();
    }

    private float clamp(float offset, int viewport, float content, boolean center) {
        if (content <= viewport) return center ? (viewport - content) * .5f : 0;
        return Math.max(viewport - content, Math.min(0, offset));
    }

    @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
        super.onSizeChanged(w, h, oldWidth, oldHeight);
        if (w != oldWidth) reset();
        else if (origin != null) transform();
    }

    @Override protected void onDraw(Canvas canvas) {
        paint.setColor(gridColor);
        int step = dp(20);
        float firstX = (offsetX % step + step) % step, firstY = (offsetY % step + step) % step;
        for (float y = firstY; y < getHeight(); y += step)
            for (float x = firstX; x < getWidth(); x += step) canvas.drawCircle(x, y, dp(1), paint);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        zoomGesture.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_POINTER_UP) {
            int remaining = event.getActionIndex() == 0 ? 1 : 0;
            lastX = event.getX(remaining);
            lastY = event.getY(remaining);
        }
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = event.getX();
                downY = lastY = event.getY();
                dragging = false;
                return false;
            case MotionEvent.ACTION_POINTER_DOWN:
                dragging = true;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.hypot(event.getX() - downX, event.getY() - downY) > touchSlop) {
                    dragging = true;
                    pan(event);
                    return true;
                }
                return false;
            default:
                return false;
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = event.getX();
                downY = lastY = event.getY();
                dragging = false;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                dragging = true;
                break;
            case MotionEvent.ACTION_MOVE:
                if (event.getPointerCount() == 1 && (dragging ||
                        Math.hypot(event.getX() - downX, event.getY() - downY) > touchSlop)) {
                    dragging = true;
                    pan(event);
                }
                break;
            case MotionEvent.ACTION_UP:
                if (!dragging) performClick();
                dragging = false;
                break;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                break;
            default:
                break;
        }
        return true;
    }

    private void pan(MotionEvent event) {
        if (event.getPointerCount() != 1) return;
        offsetX += event.getX() - lastX;
        offsetY += event.getY() - lastY;
        lastX = event.getX();
        lastY = event.getY();
        transform();
    }

    @Override public boolean performClick() { return super.performClick(); }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_SCROLL) return super.onGenericMotionEvent(event);
        float vertical = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
        boolean shift = (event.getMetaState() & KeyEvent.META_SHIFT_ON) != 0;
        if ((event.getMetaState() & KeyEvent.META_CTRL_ON) != 0)
            zoom(scale * (vertical > 0 ? 1.13f : .885f), event.getX(), event.getY());
        else {
            offsetX += dp(40) * (event.getAxisValue(MotionEvent.AXIS_HSCROLL) + (shift ? vertical : 0f));
            if (!shift) offsetY += dp(40) * vertical;
            transform();
        }
        return true;
    }

    private final class Diagram extends FrameLayout {
        final List<Node> nodes = new ArrayList<>();
        private final Paint lines = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path edge = new Path();

        Diagram(Context context) {
            super(context);
            setWillNotDraw(false);
        }

        @Override protected void onDraw(Canvas canvas) {
            lines.setStyle(Paint.Style.STROKE);
            lines.setStrokeWidth(dp(2));
            lines.setStrokeCap(Paint.Cap.ROUND);
            for (Node parent : nodes) {
                if (parent.children.isEmpty()) continue;
                float startX = center(parent);
                float startY = top(parent) + height;
                float middle = startY + verticalGap * .5f;
                lines.setColor(parent.color);
                canvas.drawLine(startX, startY, startX, middle, lines);
                for (Node child : parent.children) {
                    float endX = center(child);
                    float endY = top(child);
                    float radius = Math.min(dp(9), Math.abs(startX - endX));
                    float dx = Math.signum(endX - startX) * radius;
                    edge.reset();
                    edge.moveTo(startX, middle);
                    edge.lineTo(endX - dx, middle);
                    edge.quadTo(endX, middle, endX, middle + radius);
                    edge.lineTo(endX, endY);
                    lines.setColor(child.color);
                    canvas.drawPath(edge, lines);
                }
            }
        }
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
