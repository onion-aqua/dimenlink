package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.view.View;

/** Rounded pen strokes on a 24-unit grid. The campus emblem keeps its original colors. */
final class GlassGlyph extends View {
    private final Path stroke = new Path();
    private final Path fill = new Path();
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Drawable logo;
    private final int naturalSize;

    GlassGlyph(Context context, String key, int color) {
        super(context);
        naturalSize = Math.round(24 * getResources().getDisplayMetrics().density);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        pen.setColor(color);
        pen.setStyle(Paint.Style.STROKE);
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.setStrokeJoin(Paint.Join.ROUND);
        pen.setStrokeWidth(1.65f);
        ink.setColor(color);
        logo = "logo".equals(key) ? context.getDrawable(R.drawable.campus_chat_logo) : null;
        if (logo == null) trace(key);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(resolveSize(naturalSize, widthSpec), resolveSize(naturalSize, heightSpec));
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        if (logo == null) return;
        int iw = logo.getIntrinsicWidth(), ih = logo.getIntrinsicHeight();
        float scale = Math.min((float) w / iw, (float) h / ih);
        int width = Math.round(iw * scale), height = Math.round(ih * scale);
        int left = (w - width) / 2, top = (h - height) / 2;
        logo.setBounds(left, top, left + width, top + height);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (logo != null) {
            logo.draw(canvas);
            return;
        }
        float edge = Math.min(getWidth(), getHeight());
        int save = canvas.save();
        canvas.translate((getWidth() - edge) / 2, (getHeight() - edge) / 2);
        canvas.scale(edge / 24, edge / 24);
        canvas.drawPath(stroke, pen);
        canvas.drawPath(fill, ink);
        canvas.restoreToCount(save);
    }

    private void line(float x, float y, float endX, float endY) {
        stroke.moveTo(x, y);
        stroke.lineTo(endX, endY);
    }

    private void dot(float x, float y, float radius) {
        fill.addCircle(x, y, radius, Path.Direction.CW);
    }

    private void person(float center) {
        stroke.addOval(center - 3.4f, 2.9f, center + 3.6f, 10.5f, Path.Direction.CW);
        stroke.moveTo(center - 7.2f, 20);
        stroke.cubicTo(center - 7, 11.5f, center + 6.7f, 10.7f, center + 7.2f, 19.4f);
        stroke.quadTo(center + 7.2f, 20.6f, center + 5.6f, 20.7f);
        stroke.lineTo(center - 5.4f, 20.9f);
        stroke.quadTo(center - 7.2f, 21, center - 7.2f, 20);
    }

    private void trace(String key) {
        switch (key) {
            case "palette":
                stroke.moveTo(12, 2.5f);
                stroke.cubicTo(0, 2, -1, 20, 11.5f, 21.4f);
                stroke.cubicTo(17, 22, 16.8f, 18.8f, 15.5f, 16.4f);
                stroke.cubicTo(14, 13, 22, 16, 22, 10);
                stroke.cubicTo(22, 5.6f, 17.4f, 2.4f, 12, 2.5f);
                stroke.close();
                dot(6.8f, 10, 1.35f);
                dot(11, 6.9f, 1.35f);
                dot(16.3f, 7.8f, 1.35f);
                break;
            case "user":
                fill.addCircle(12, 7, 4, Path.Direction.CW);
                fill.moveTo(3, 21);
                fill.cubicTo(3, 10, 21, 10, 21, 21);
                fill.close();
                break;
            case "camera":
                stroke.addRoundRect(2, 6, 22, 21, 3, 3, Path.Direction.CW);
                stroke.moveTo(7, 6);
                stroke.lineTo(9, 3);
                stroke.lineTo(15, 3);
                stroke.lineTo(17, 6);
                stroke.addCircle(12, 13, 4, Path.Direction.CW);
                break;
            case "photo":
                stroke.addRoundRect(3, 3.5f, 21, 20.5f, 2.5f, 2.5f, Path.Direction.CW);
                stroke.addCircle(8, 8.5f, 1.5f, Path.Direction.CW);
                stroke.moveTo(4, 17.5f);
                stroke.lineTo(9, 12.5f);
                stroke.lineTo(12, 15.5f);
                stroke.lineTo(16.5f, 10.5f);
                stroke.lineTo(21, 15);
                break;
            case "document":
                stroke.moveTo(6, 2.5f);
                stroke.lineTo(14, 2.5f);
                stroke.lineTo(19.5f, 8);
                stroke.lineTo(19.5f, 21);
                stroke.lineTo(5, 21);
                stroke.lineTo(5, 3.5f);
                stroke.quadTo(5, 2.5f, 6, 2.5f);
                stroke.close();
                stroke.moveTo(14, 3);
                stroke.lineTo(14, 8);
                stroke.lineTo(19, 8);
                line(8.5f, 13, 16, 13);
                line(8.5f, 16.5f, 13.5f, 16.5f);
                break;
            case "export":
                line(12, 3, 12, 15);
                stroke.moveTo(8, 11);
                stroke.lineTo(12, 15);
                stroke.lineTo(16, 11);
                stroke.moveTo(4, 15);
                stroke.lineTo(4, 18);
                stroke.quadTo(4, 21, 7, 21);
                stroke.lineTo(17, 21);
                stroke.quadTo(20, 21, 20, 18);
                stroke.lineTo(20, 15);
                break;
            case "sparkles":
                stroke.moveTo(9.5f, 4.5f);
                stroke.quadTo(10.5f, 11.5f, 17, 13);
                stroke.quadTo(10.5f, 14.5f, 9.5f, 21);
                stroke.quadTo(8, 14.5f, 2, 13);
                stroke.quadTo(8, 11.5f, 9.5f, 4.5f);
                stroke.close();
                line(18.5f, 2.5f, 18.5f, 8.5f);
                line(15.5f, 5.5f, 21.5f, 5.5f);
                break;
            case "copy":
                stroke.addRoundRect(7.5f, 6.5f, 20.5f, 21, 2.5f, 2.5f, Path.Direction.CW);
                stroke.moveTo(4, 16.5f);
                stroke.quadTo(3.5f, 16.5f, 3.5f, 15);
                stroke.lineTo(3.5f, 5);
                stroke.quadTo(3.5f, 2.5f, 6, 2.5f);
                stroke.lineTo(15, 2.5f);
                break;
            case "forward":
            case "reply":
                float tip = key.equals("forward") ? 20.5f : 3.5f;
                float tail = 24 - tip;
                float wing = (tip + 12) / 2;
                stroke.moveTo(tail, 19);
                stroke.quadTo(tail, 10, 12, 10);
                stroke.lineTo(tip, 10);
                stroke.moveTo(wing, 5.5f);
                stroke.lineTo(tip, 10);
                stroke.lineTo(wing, 14.5f);
                break;
            case "bookmark":
                stroke.moveTo(5.5f, 20.5f);
                stroke.lineTo(5.5f, 5);
                stroke.quadTo(5.5f, 3, 7.5f, 3);
                stroke.lineTo(16.5f, 3);
                stroke.quadTo(18.5f, 3, 18.5f, 5);
                stroke.lineTo(18.5f, 20.5f);
                stroke.lineTo(12, 16.5f);
                stroke.close();
                break;
            case "selectMessages":
                stroke.addRoundRect(3, 3, 21, 21, 4, 4, Path.Direction.CW);
                stroke.moveTo(7, 12);
                stroke.lineTo(10.5f, 15.5f);
                stroke.lineTo(17.5f, 8.5f);
                break;
            case "translate":
                line(2, 6, 14, 6);
                line(8, 3, 8, 6);
                stroke.moveTo(12, 6);
                stroke.quadTo(11, 13, 3, 17);
                stroke.moveTo(5, 9);
                stroke.quadTo(7, 13, 11.5f, 15);
                stroke.moveTo(12, 21);
                stroke.lineTo(16.8f, 9.5f);
                stroke.lineTo(21.5f, 21);
                line(14, 17.2f, 19.5f, 17.2f);
                break;
            case "translationBadge":
                line(10.8f, 2.3f, 12.6f, 4.7f);
                line(2.2f, 7.5f, 21.8f, 7.5f);
                stroke.moveTo(16.6f, 7.5f);
                stroke.quadTo(14.9f, 9.6f, 12, 12);
                stroke.quadTo(8.7f, 18.1f, 2.3f, 21.4f);
                stroke.moveTo(6.2f, 9.8f);
                stroke.quadTo(8.3f, 14.1f, 11.3f, 15.8f);
                stroke.moveTo(12.9f, 22.2f);
                stroke.lineTo(17.6f, 12.7f);
                stroke.lineTo(22.3f, 22.2f);
                line(14.7f, 18.7f, 20.5f, 18.7f);
                break;
            case "replayVoice":
                stroke.moveTo(3.5f, 9);
                stroke.lineTo(7.5f, 9);
                stroke.lineTo(12.5f, 4.5f);
                stroke.lineTo(12.5f, 19.5f);
                stroke.lineTo(7.5f, 15);
                stroke.lineTo(3.5f, 15);
                stroke.close();
                stroke.moveTo(16, 8.5f);
                stroke.quadTo(19, 12, 16, 15.5f);
                stroke.moveTo(18.5f, 5);
                stroke.quadTo(24, 12, 18.5f, 19);
                break;
            case "recall":
                stroke.moveTo(8.5f, 5);
                stroke.lineTo(3.5f, 10);
                stroke.lineTo(8.5f, 15);
                stroke.moveTo(3.5f, 10);
                stroke.lineTo(15, 10);
                stroke.cubicTo(22, 10, 22, 20, 15, 20);
                stroke.lineTo(11, 20);
                break;
            case "rewind":
                stroke.arcTo(4, 4, 20.5f, 20.5f, 210, 299, true);
                stroke.moveTo(3, 3.5f);
                stroke.lineTo(3, 9);
                stroke.lineTo(8.5f, 9);
                stroke.moveTo(12, 8);
                stroke.lineTo(12, 12.5f);
                stroke.lineTo(15.5f, 14.5f);
                break;
            case "key":
                stroke.addCircle(16, 8, 4.5f, Path.Direction.CW);
                line(12.5f, 11.5f, 3, 21);
                line(5, 19, 7, 21);
                line(8, 16, 10, 18);
                break;
            case "bell":
                fill.moveTo(3, 17);
                fill.cubicTo(8, 13, 3, 4, 11, 3);
                fill.cubicTo(21, 2, 16, 12, 21, 17);
                fill.quadTo(21, 19, 18, 19);
                fill.lineTo(5, 19);
                fill.close();
                dot(12, 20, 2);
                break;
            case "chart":
                fill.moveTo(10, 3);
                fill.lineTo(10, 14);
                fill.lineTo(21, 14);
                fill.arcTo(2, 3, 21, 22, 8, 253, false);
                fill.close();
                stroke.moveTo(14, 2);
                stroke.quadTo(21, 3, 22, 10);
                stroke.lineTo(14, 10);
                stroke.close();
                break;
            case "folder":
                fill.moveTo(2, 7);
                fill.quadTo(2, 5, 4, 5);
                fill.lineTo(10, 5);
                fill.lineTo(13, 8);
                fill.lineTo(20, 8);
                fill.quadTo(22, 8, 22, 10);
                fill.lineTo(22, 18);
                fill.quadTo(22, 20, 20, 20);
                fill.lineTo(4, 20);
                fill.quadTo(2, 20, 2, 18);
                fill.close();
                break;
            case "device":
                stroke.addRoundRect(4, 4, 20, 16, 1.5f, 1.5f, Path.Direction.CW);
                line(2, 20, 22, 20);
                break;
            case "battery":
                stroke.addRoundRect(2, 5, 20, 19, 2, 2, Path.Direction.CW);
                line(22.5f, 10, 22.5f, 14);
                fill.moveTo(12, 7);
                fill.lineTo(7, 13);
                fill.lineTo(11, 13);
                fill.lineTo(10, 17);
                fill.lineTo(15, 11);
                fill.lineTo(11, 11);
                fill.close();
                break;
            case "downloadAsset":
                line(12, 3, 12, 15);
                stroke.moveTo(7, 10);
                stroke.lineTo(12, 15);
                stroke.lineTo(17, 10);
                stroke.moveTo(4, 16);
                stroke.lineTo(4, 20);
                stroke.lineTo(20, 20);
                stroke.lineTo(20, 16);
                break;
            case "hanger":
                stroke.moveTo(10, 6);
                stroke.cubicTo(10, 2.6f, 15, 2.6f, 15, 6);
                stroke.cubicTo(15, 7.7f, 12, 8, 12, 10);
                stroke.lineTo(12, 11);
                stroke.lineTo(21.1f, 16.3f);
                stroke.quadTo(23.3f, 18.1f, 21, 19.3f);
                stroke.lineTo(3, 19.3f);
                stroke.quadTo(.7f, 18.1f, 2.9f, 16.3f);
                stroke.lineTo(12, 11);
                break;
            case "zoomOut":
                stroke.addOval(2.8f, 2.5f, 16.9f, 17.1f, Path.Direction.CW);
                line(15.3f, 15.6f, 21, 21.4f);
                line(6.7f, 9.8f, 13, 9.8f);
                break;
            case "resetLook":
                stroke.arcTo(4, 4, 20.5f, 20.5f, 210, 299, true);
                stroke.moveTo(3, 3.5f);
                stroke.lineTo(3, 9);
                stroke.lineTo(8.5f, 9);
                break;
            case "saveLook":
                stroke.moveTo(4, 3.5f);
                stroke.lineTo(17, 3.5f);
                stroke.lineTo(20.5f, 7);
                stroke.lineTo(20.5f, 20.5f);
                stroke.lineTo(4, 20.5f);
                stroke.close();
                stroke.addRect(8, 3.5f, 15.5f, 9, Path.Direction.CW);
                stroke.addRect(8, 13.5f, 16.5f, 20.5f, Path.Direction.CW);
                break;
            case "search":
                stroke.addOval(2.8f, 2.5f, 16.9f, 17.1f, Path.Direction.CW);
                line(15.3f, 15.6f, 21, 21.4f);
                break;
            case "addFriend":
                person(8.9f);
                line(15.7f, 10, 22, 10);
                line(18.9f, 6.8f, 18.9f, 13.2f);
                break;
            case "back":
                line(4, 12, 20, 12);
                stroke.moveTo(11, 5);
                stroke.lineTo(4, 12);
                stroke.lineTo(11, 19);
                break;
            case "screenRotate":
                stroke.addRoundRect(3, 3, 13, 18, 2, 2, Path.Direction.CW);
                stroke.moveTo(16, 7);
                stroke.quadTo(21, 8, 21, 14);
                stroke.moveTo(17.5f, 11.5f);
                stroke.lineTo(21, 15);
                stroke.lineTo(23, 11.5f);
                line(13, 21, 20, 21);
                break;
            case "close":
                line(6, 6, 18, 18);
                line(18, 6, 6, 18);
                break;
            case "call":
                stroke.moveTo(7.1f, 2.9f);
                stroke.cubicTo(5, 2, 2.4f, 4.9f, 3, 7.6f);
                stroke.cubicTo(4.4f, 14.1f, 11.5f, 21, 17.3f, 21.1f);
                stroke.cubicTo(19.6f, 21.1f, 22.4f, 18.3f, 21, 16.8f);
                stroke.lineTo(17, 14.1f);
                stroke.quadTo(16, 13.7f, 14.6f, 16);
                stroke.quadTo(10.6f, 14.4f, 8, 9.8f);
                stroke.quadTo(10.7f, 8.3f, 10, 7.1f);
                stroke.close();
                break;
            case "hangup":
                stroke.moveTo(2.9f, 13.1f);
                stroke.cubicTo(6.1f, 8.2f, 17.9f, 8.2f, 21.1f, 13.1f);
                stroke.quadTo(22.4f, 15.2f, 20.6f, 16.2f);
                stroke.lineTo(17.3f, 16.2f);
                stroke.quadTo(16.2f, 16.2f, 16.1f, 15.1f);
                stroke.lineTo(15.8f, 13.6f);
                stroke.quadTo(12, 12.4f, 8.2f, 13.6f);
                stroke.lineTo(7.9f, 15.1f);
                stroke.quadTo(7.8f, 16.2f, 6.7f, 16.2f);
                stroke.lineTo(3.4f, 16.2f);
                stroke.quadTo(1.6f, 15.2f, 2.9f, 13.1f);
                stroke.close();
                break;
            case "speaker":
            case "speakerQuiet":
                stroke.moveTo(3, 9);
                stroke.lineTo(6.8f, 9);
                stroke.lineTo(12.2f, 4.7f);
                stroke.lineTo(12.2f, 19.3f);
                stroke.lineTo(6.8f, 15);
                stroke.lineTo(3, 15);
                stroke.close();
                if ("speaker".equals(key)) {
                    stroke.moveTo(15.5f, 8.4f);
                    stroke.quadTo(19, 12, 15.5f, 15.6f);
                    stroke.moveTo(18.3f, 5.5f);
                    stroke.quadTo(24.1f, 12, 18.3f, 18.5f);
                }
                break;
            case "video":
                stroke.addRoundRect(2.1f, 5.5f, 15.4f, 18.6f, 3.3f, 3.3f, Path.Direction.CW);
                stroke.moveTo(15.4f, 10);
                stroke.lineTo(21.4f, 6.8f);
                stroke.quadTo(22, 6.6f, 22, 7.5f);
                stroke.lineTo(21.9f, 16.8f);
                stroke.quadTo(21.9f, 17.5f, 21.2f, 17);
                stroke.lineTo(15.4f, 14);
                break;
            case "more":
                dot(12, 4.7f, 1.7f);
                dot(12, 12, 1.7f);
                dot(12, 19.3f, 1.7f);
                break;
            case "play":
                stroke.moveTo(6, 3.5f);
                stroke.lineTo(20, 12);
                stroke.lineTo(6, 20.5f);
                stroke.close();
                break;
            case "stop":
                stroke.addRoundRect(4, 4, 20, 20, 3, 3, Path.Direction.CW);
                break;
            case "circlePlus":
                stroke.addCircle(12, 12, 9.5f, Path.Direction.CW);
                line(7.5f, 12, 16.5f, 12);
                line(12, 7.5f, 12, 16.5f);
                break;
            case "plus":
                line(4.2f, 12.2f, 19.8f, 12);
                line(12, 4.2f, 12.1f, 19.8f);
                break;
            case "smile":
                stroke.addOval(2.8f, 2.9f, 21.2f, 21.1f, Path.Direction.CW);
                dot(8.7f, 9.8f, 1);
                dot(15.3f, 9.7f, 1);
                stroke.moveTo(7.8f, 14.1f);
                stroke.cubicTo(10.1f, 17.6f, 14.4f, 17.1f, 16.6f, 13.9f);
                break;
            case "keyboard":
                stroke.addRoundRect(2.8f, 5.7f, 21.2f, 18.3f, 2.3f, 2.3f, Path.Direction.CW);
                for (int i = 0; i < 5; i++) {
                    dot(6 + i * 3, 9.4f, .66f);
                    dot(6 + i * 3, 12.2f, .66f);
                }
                line(8, 15.2f, 16, 15.2f);
                break;
            case "mic":
                stroke.addRoundRect(8.1f, 2.1f, 15.9f, 14.6f, 4, 4, Path.Direction.CW);
                stroke.moveTo(4.8f, 10.9f);
                stroke.cubicTo(4.8f, 21.2f, 19.2f, 21.1f, 19.2f, 10.7f);
                line(12, 18.7f, 12, 21.6f);
                line(9.1f, 21.7f, 14.9f, 21.6f);
                break;
            case "micMuted":
                stroke.moveTo(8.4f, 4.5f);
                stroke.cubicTo(9.9f, .6f, 15.9f, 1.5f, 15.9f, 6.6f);
                stroke.lineTo(15.9f, 10.4f);
                stroke.moveTo(8.1f, 10.6f);
                stroke.quadTo(8.1f, 14.7f, 12.2f, 14.6f);
                stroke.moveTo(4.8f, 10.9f);
                stroke.cubicTo(4.8f, 17.8f, 11.5f, 20.5f, 16.2f, 17.2f);
                stroke.moveTo(18.7f, 14.1f);
                stroke.quadTo(19.2f, 12.4f, 19.2f, 10.7f);
                line(12, 18.7f, 12, 21.6f);
                line(9.1f, 21.7f, 14.9f, 21.6f);
                line(3, 3, 21, 21);
                break;
            case "send":
                fill.moveTo(2.2f, 10.7f);
                fill.lineTo(20.7f, 3.1f);
                fill.quadTo(22.2f, 2.5f, 21.6f, 4.2f);
                fill.lineTo(15.2f, 20.9f);
                fill.quadTo(14.7f, 22, 14, 20.9f);
                fill.lineTo(10.2f, 14.5f);
                fill.lineTo(17.3f, 7.4f);
                fill.lineTo(8.5f, 13.3f);
                fill.lineTo(2.3f, 11.8f);
                fill.quadTo(1.1f, 11.4f, 2.2f, 10.7f);
                fill.close();
                break;
            case "chat":
                stroke.moveTo(4.9f, 16.8f);
                stroke.cubicTo(-2.6f, 7.2f, 8.9f, -.2f, 17.2f, 4.1f);
                stroke.cubicTo(26.4f, 9.2f, 20.6f, 21.2f, 9.5f, 18.9f);
                stroke.lineTo(4.1f, 21);
                stroke.close();
                dot(7.7f, 11.2f, 1);
                dot(12, 11.1f, 1);
                dot(16.3f, 11, 1);
                break;
            case "memoryTree":
                line(12, 6.4f, 12, 12);
                line(5, 12, 19, 12);
                line(5, 12, 5, 17.5f);
                line(19, 12, 19, 17.5f);
                stroke.addCircle(12, 4.2f, 2.2f, Path.Direction.CW);
                stroke.addCircle(5, 19.7f, 2.2f, Path.Direction.CW);
                stroke.addCircle(19, 19.7f, 2.2f, Path.Direction.CW);
                break;
            case "world":
                stroke.addOval(2.6f, 2.7f, 21.4f, 21.2f, Path.Direction.CW);
                stroke.addOval(7.7f, 2.9f, 16.2f, 21, Path.Direction.CW);
                stroke.moveTo(3.3f, 8.3f);
                stroke.quadTo(12, 11.5f, 20.6f, 8.2f);
                stroke.moveTo(3.4f, 15.8f);
                stroke.quadTo(12, 12.7f, 20.7f, 15.7f);
                break;
            case "settings":
                gear();
                break;
            case "archive":
                stroke.addRoundRect(2.7f, 3.9f, 21.3f, 8.4f, 1.4f, 1.4f, Path.Direction.CW);
                stroke.moveTo(4.1f, 8.5f);
                stroke.lineTo(4.4f, 18.3f);
                stroke.quadTo(4.5f, 20, 6.3f, 20);
                stroke.lineTo(17.9f, 19.9f);
                stroke.quadTo(19.6f, 19.9f, 19.7f, 18);
                stroke.lineTo(20, 8.5f);
                line(9.2f, 12, 14.9f, 12);
                break;
            case "pin":
                stroke.moveTo(13.5f, 3.5f);
                stroke.lineTo(20.5f, 10.5f);
                stroke.lineTo(16.5f, 11.3f);
                stroke.lineTo(14.3f, 13.5f);
                stroke.lineTo(14, 17.6f);
                stroke.lineTo(6.4f, 10);
                stroke.lineTo(10.5f, 9.7f);
                stroke.lineTo(12.7f, 7.5f);
                stroke.close();
                line(10.2f, 13.8f, 4, 20);
                break;
            case "chevron":
                stroke.moveTo(9, 5.5f);
                stroke.lineTo(15.1f, 11.5f);
                stroke.quadTo(15.6f, 12, 15, 12.7f);
                stroke.lineTo(9, 18.6f);
                break;
            case "people":
                person(8.5f);
                stroke.moveTo(15.1f, 3.5f);
                stroke.cubicTo(20.9f, 2.8f, 21, 10.7f, 16, 11);
                stroke.moveTo(17.5f, 13.2f);
                stroke.quadTo(22, 14.2f, 22.3f, 19.4f);
                stroke.lineTo(18.3f, 19.5f);
                break;
            case "check":
                stroke.moveTo(3.8f, 12.5f);
                stroke.lineTo(9.2f, 17.5f);
                stroke.lineTo(20.4f, 6.4f);
                break;
            case "edit":
                stroke.moveTo(4.2f, 19.8f);
                stroke.lineTo(5.4f, 14.6f);
                stroke.lineTo(16.2f, 3.8f);
                stroke.quadTo(17.6f, 2.4f, 19f, 3.8f);
                stroke.lineTo(20.2f, 5f);
                stroke.quadTo(21.6f, 6.4f, 20.2f, 7.8f);
                stroke.lineTo(9.4f, 18.6f);
                stroke.close();
                line(14.5f, 5.5f, 18.5f, 9.5f);
                break;
            default:
                throw new IllegalArgumentException("Unknown glass glyph: " + key);
        }
    }

    private void gear() {
        for (int tooth = 0; tooth < 8; tooth++) {
            for (int point = 0; point < 4; point++) {
                double angle = Math.toRadians(tooth * 45 + point * 10 - 15);
                float radius = point == 1 || point == 2 ? 9.9f : 7.8f;
                float x = 12 + radius * (float) Math.cos(angle);
                float y = 12 + radius * (float) Math.sin(angle);
                if (tooth == 0 && point == 0) stroke.moveTo(x, y);
                else stroke.lineTo(x, y);
            }
        }
        stroke.close();
        stroke.addCircle(12, 12, 3.3f, Path.Direction.CW);
    }
}
