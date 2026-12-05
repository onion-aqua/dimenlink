package com.campusshowcase.host;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

final class RelationshipDiagram extends View {
    interface Drop { void accept(WorldRelationshipMap.Edge edge, boolean source, String target); }

    private record Port(Wire wire, boolean source, PointF position) {}
    private record Route(Person from, Person to) {}

    private enum SelectionAxis { HORIZONTAL, VERTICAL }
    private enum ScreenEdge { LEFT, TOP, RIGHT, BOTTOM }

    private static final class PortChoice {
        final List<Port> ports;
        final int initialIndex;
        SelectionAxis axis;
        int steps;

        PortChoice(Port initial) {
            Person owner = initial.source ? initial.wire.from : initial.wire.to;
            ports = new ArrayList<>(owner.ports);
            ports.sort(Comparator.comparingDouble(port -> Math.atan2(
                    port.position.y - owner.center.y, port.position.x - owner.center.x)));
            initialIndex = ports.indexOf(initial);
        }

        int index() { return Math.floorMod(initialIndex + steps, ports.size()); }
        Port current() { return ports.get(index()); }
    }

    private static final class Wire {
        final WorldRelationshipMap.Edge edge;
        final Person from, to;
        final PointF start = new PointF(), end = new PointF();
        final RectF labelBounds = new RectF();
        Wire opposite;
        boolean sharesEarlierWire;
        String caption, shownCaption;
        float labelFraction, labelHalfWidth, labelAngle;
        int launch = -1;
        boolean reverse;

        Wire(WorldRelationshipMap.Edge edge, Person from, Person to) {
            this.edge = edge;
            this.from = from;
            this.to = to;
        }
    }

    private static final class Person {
        final WorldRelationshipMap.Node node;
        Bitmap portrait;
        BitmapShader portraitShader;
        final PointF position = new PointF();
        final PointF center = new PointF();
        final PointF edgeCenter = new PointF();
        final RectF bounds = new RectF();
        final List<Port> ports = new ArrayList<>();
        boolean[] portSlots;
        final int color;
        int depth = -1, arrival, stagger;
        int focusTier;
        float radius, portRadius;
        float edgeProjection;

        Person(WorldRelationshipMap.Node node, Bitmap portrait) {
            this.node = node;
            color = Color.parseColor(node.color());
            setPortrait(portrait);
        }

        void setPortrait(Bitmap portrait) {
            this.portrait = portrait;
            portraitShader = portrait == null ? null : new BitmapShader(portrait, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        }
    }

    private final GlassUi glass;
    private final Consumer<String> select;
    private final BiConsumer<String, String> edit;
    private final BiConsumer<String, WorldRelationshipMap.Position> move;
    private final Drop drop;
    private final IntConsumer backgroundShade;
    private final BiConsumer<String, String> portHint;
    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint portraitPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Matrix portraitTransform = new Matrix();
    private final Matrix lightTransform = new Matrix();
    private final LinearGradient trail;
    private final LinearGradient relationshipFade;
    private final RadialGradient glow;
    private final Path arrow = new Path();
    private final RectF candidate = new RectF();
    private final Map<String, Person> people = new LinkedHashMap<>();
    private final Map<String, Bitmap> portraits = new LinkedHashMap<>();
    private final List<Wire> wires = new ArrayList<>();
    private final List<Person> edgeMarkers = new ArrayList<>();
    private final List<List<Person>> edgeGroups = List.of(new ArrayList<>(), new ArrayList<>(),
            new ArrayList<>(), new ArrayList<>());
    private final List<RectF> occupied = new ArrayList<>();
    private final GestureDetector gestures;
    private final ScaleGestureDetector scale;
    private final int touchSlop;
    private final PointF finger = new PointF(), snapPoint = new PointF();
    private final PointF startPosition = new PointF();
    private String selected = "";
    private String spotlight = "";
    private Wire focused;
    private Port held, dragging;
    private PortChoice portChoice;
    private Person snapped, pressedPerson, settlingPerson;
    private float zoom = 1, minZoom = .25f, panX, panY, downX, downY;
    private float lift, focusLevel;
    private int markerTop, markerBottom;
    private boolean movedWire, movedPerson, pinching, panned, laidOut, introPlayed;
    private int introTime;
    private ValueAnimator intro, panGlide, portraitMotion, focusMotion;

    RelationshipDiagram(Context context, GlassUi glass, Consumer<String> select,
                        BiConsumer<String, String> edit, Drop drop,
                        BiConsumer<String, WorldRelationshipMap.Position> move, IntConsumer backgroundShade,
                        BiConsumer<String, String> portHint, Consumer<WorldRelationshipMap.Position> addNode,
                        Consumer<String> addEdge) {
        super(context);
        this.glass = glass;
        this.select = select;
        this.edit = edit;
        this.drop = drop;
        this.move = move;
        this.backgroundShade = backgroundShade;
        this.portHint = portHint;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        trail = new LinearGradient(0, 0, 1, 0,
                glass.dark ? new int[]{0x0080dfc2, 0x6080dfc2, 0xffe8fff9}
                           : new int[]{0x002d9f91, 0x802d9f91, 0xff318f87},
                new float[]{0, .54f, 1}, Shader.TileMode.CLAMP);
        int relationshipColor = accent() & 0x00ffffff;
        relationshipFade = new LinearGradient(0, 0, 1, 0,
                0x9d000000 | relationshipColor, relationshipColor, Shader.TileMode.CLAMP);
        glow = new RadialGradient(0, 0, 1, glass.dark ? 0xab77ffde : 0x8037ae9a,
                glass.dark ? 0x0077ffde : 0x0037ae9a, Shader.TileMode.CLAMP);
        setContentDescription(context.getString(R.string.relationship_drag_hint));
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) {
                downX = event.getX();
                downY = event.getY();
                held = null;
                pressedPerson = null;
                if (edgeMarkerAt(downX, downY) != null) return true;
                Person inside = nearestPerson(downX, downY, null, -6);
                held = inside == null ? nearestPort(downX, downY) : null;
                pressedPerson = held == null ? nearestPerson(downX, downY, null, 4) : null;
                if (pressedPerson != null) startPosition.set(pressedPerson.position);
                return true;
            }

            @Override public void onLongPress(MotionEvent event) {
                if (pinching || panned || movedPerson) return;
                if (held != null) {
                    Person owner = held.source ? held.wire.from : held.wire.to;
                    if (owner.ports.size() > 1) {
                        portChoice = new PortChoice(held);
                        showPortChoice();
                    } else {
                        beginWireDrag(held, downX, downY);
                    }
                } else if (pressedPerson != null) {
                    String id = pressedPerson.node.id();
                    pressedPerson = null;
                    addEdge.accept(id);
                } else {
                    if (edgeMarkerAt(downX, downY) != null || nearestWire(downX, downY) != null) return;
                    for (Wire wire : wires) if (hitsLabel(wire, downX, downY)) return;
                    float unit = dp(1) * zoom;
                    addNode.accept(new WorldRelationshipMap.Position((downX - centerX() - panX) / unit,
                            (downY - centerY() - panY) / unit));
                }
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            }

            @Override public boolean onSingleTapUp(MotionEvent event) {
                float x = event.getX(), y = event.getY();
                Person marker = edgeMarkerAt(x, y);
                if (marker != null) {
                    select.accept(marker.node.id());
                    centerOn(marker.node.id());
                    performClick();
                    return true;
                }
                Person portrait = nearestPerson(x, y, null, -6);
                if (portrait != null) {
                    select.accept(portrait.node.id());
                    performClick();
                    return true;
                }
                for (Wire wire : wires) {
                    if (!hitsLabel(wire, x, y)) continue;
                    edit.accept(wire.edge.from(), wire.edge.to());
                    return true;
                }
                Person person = nearestPerson(x, y, null, 10);
                Wire wire = held == null ? (person == null ? nearestWire(x, y) : null) : held.wire;
                if (held != null && held.source && wire.opposite != null) wire = wire.opposite;
                if (wire != null && (person == null || held != null)) {
                    if (focused == wire) edit.accept(wire.edge.from(), wire.edge.to());
                    else {
                        focused = wire;
                        layoutLabels();
                        invalidate();
                    }
                } else {
                    select.accept(person == null ? "" : person.node.id());
                }
                performClick();
                return true;
            }

            @Override public boolean onScroll(MotionEvent start, MotionEvent current, float dx, float dy) {
                held = null;
                if (pinching || pressedPerson != null) return true;
                panX -= dx;
                panY -= dy;
                panned = true;
                layoutGraph();
                return true;
            }

            @Override public boolean onFling(MotionEvent start, MotionEvent end, float vx, float vy) {
                if (!panned || pressedPerson != null || pinching || !ValueAnimator.areAnimatorsEnabled()) return false;
                float speed = (float) Math.hypot(vx, vy);
                float travel = Math.min(dp(44), speed * .037f);
                if (travel < dp(3)) return false;
                float x = panX, y = panY;
                panGlide = ValueAnimator.ofFloat(0, 1);
                panGlide.setDuration(175);
                panGlide.setInterpolator(new DecelerateInterpolator(1.9f));
                panGlide.addUpdateListener(animation -> {
                    float fraction = (float) animation.getAnimatedValue();
                    panX = x + vx / speed * travel * fraction;
                    panY = y + vy / speed * travel * fraction;
                    layoutGraph();
                });
                panGlide.start();
                return true;
            }
        });
        scale = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector gesture) {
                float previous = zoom;
                float factor = (float) Math.pow(gesture.getScaleFactor(), .92);
                zoom = Math.max(minZoom, Math.min(4f, previous * factor));
                float x = gesture.getFocusX() - centerX();
                float y = gesture.getFocusY() - centerY();
                panX = x - (x - panX) * zoom / previous;
                panY = y - (y - panY) * zoom / previous;
                layoutGraph();
                return true;
            }
        });
        scale.setQuickScaleEnabled(false);
    }

    void selectPerson(String id) {
        stopIntro();
        selected = id;
        focused = null;
        if (!id.isEmpty() && !spotlight.equals(id)) {
            spotlight = id;
            updateFocusTiers();
        }
        layoutLabels();

        if (focusMotion != null) focusMotion.cancel();
        float target = id.isEmpty() ? 0f : 1f;
        if (focusLevel == target || !ValueAnimator.areAnimatorsEnabled()) {
            applyFocusLevel(target);
            return;
        }
        focusMotion = ValueAnimator.ofFloat(focusLevel, target);
        focusMotion.setDuration(175);
        focusMotion.setInterpolator(new DecelerateInterpolator());
        focusMotion.addUpdateListener(animation -> applyFocusLevel((float) animation.getAnimatedValue()));
        focusMotion.start();
    }

    private void applyFocusLevel(float level) {
        focusLevel = level;
        if (level == 0 && selected.isEmpty() && !spotlight.isEmpty()) {
            spotlight = "";
            updateFocusTiers();
        }
        backgroundShade.accept(Math.round(level * (glass.dark ? 116 : 142)));
        invalidate();
    }

    void bind(List<WorldRelationshipMap.Node> nodes, List<WorldRelationshipMap.Edge> edges,
              Map<String, WorldRelationshipMap.Position> positions, String selected) {
        stopIntro();
        this.selected = selected;
        people.clear();
        wires.clear();
        focused = null;
        for (int i = 0; i < nodes.size(); i++) {
            var node = nodes.get(i);
            var person = new Person(node, portraits.computeIfAbsent(node.id(), this::loadPortrait));
            var position = positions.get(node.id());
            if (position == null) position = defaultPosition(i);
            person.position.set(position.x(), position.y());
            people.put(node.id(), person);
        }
        var routes = new LinkedHashMap<Route, Wire>();
        for (var edge : edges) {
            Person from = people.get(edge.from()), to = people.get(edge.to());
            if (from == null || to == null) continue;
            Wire wire = new Wire(edge, from, to);
            Wire opposite = routes.get(new Route(to, from));
            if (opposite != null) {
                wire.opposite = opposite;
                wire.sharesEarlierWire = true;
                opposite.opposite = wire;
            }
            routes.put(new Route(from, to), wire);
            wires.add(wire);
            from.ports.add(new Port(wire, true, wire.start));
            to.ports.add(new Port(wire, false, wire.end));
        }
        updateFocusTiers();
        if (laidOut) layoutGraph();
    }

    private static final int[][] DEFAULT_POSITIONS = {
            {0, 0}, {-50, -216}, {50, -120}, {60, 8}, {50, 104},
            {-40, 120}, {-129, 104}, {-70, 8}, {-40, -104}, {40, -232},
            {129, -216}, {139, -104}, {125, -8}, {139, 120}, {84, 216},
            {-5, 232}, {-94, 216}, {-135, -8}, {-129, -120}, {-139, -232}
    };

    private static WorldRelationshipMap.Position defaultPosition(int index) {
        if (index < DEFAULT_POSITIONS.length) {
            int[] point = DEFAULT_POSITIONS[index];
            return new WorldRelationshipMap.Position(point[0], point[1]);
        }
        int extra = index - DEFAULT_POSITIONS.length;
        return new WorldRelationshipMap.Position((extra % 4 - 1.5f) * 89, 336 + extra / 4 * 112);
    }

    void fit() {
        frameGraph(1f);
    }

    private void frameGraph(float magnification) {
        stopIntro();
        if (panGlide != null) panGlide.cancel();
        if (people.isEmpty() || getWidth() == 0 || getHeight() == 0) return;
        float left = Float.POSITIVE_INFINITY, top = Float.POSITIVE_INFINITY;
        float right = Float.NEGATIVE_INFINITY, bottom = Float.NEGATIVE_INFINITY;
        for (Person person : people.values()) {
            left = Math.min(left, person.position.x);
            right = Math.max(right, person.position.x);
            top = Math.min(top, person.position.y);
            bottom = Math.max(bottom, person.position.y);
        }
        float width = Math.max(dp(40), getWidth() - dp(80));
        float height = Math.max(dp(40), canvasHeight() - markerTop - markerBottom - dp(56));
        float fit = Math.min(1.45f, Math.min(width / dp(Math.max(1, right - left)),
                height / dp(Math.max(1, bottom - top))));
        minZoom = Math.min(.25f, fit);
        zoom = Math.min(4f, fit * magnification);
        panX = -dp((left + right) / 2) * zoom;
        panY = -dp((top + bottom) / 2) * zoom;
        layoutGraph();
    }

    void centerOn(String id) {
        stopIntro();
        if (panGlide != null) panGlide.cancel();
        Person person = people.get(id);
        if (person == null) return;
        panX = -dp(person.position.x) * zoom;
        panY = -dp(person.position.y) * zoom;
        layoutGraph();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        laidOut = width > 0 && height > 0;
        if (!laidOut) return;
        if (oldWidth == 0 || oldHeight == 0) frameGraph(1.9f);
        else layoutGraph();
    }

    @Override protected void onDetachedFromWindow() {
        stopIntro();
        if (panGlide != null) panGlide.cancel();
        if (portraitMotion != null) portraitMotion.cancel();
        if (focusMotion != null) focusMotion.cancel();
        super.onDetachedFromWindow();
    }

    private Bitmap loadPortrait(String id) {
        if ("user".equals(id)) {
            String avatar = UserProfile.load(getContext()).avatar;
            return avatar.isEmpty() ? null : BitmapFactory.decodeFile(avatar);
        }
        int portrait = switch (id) {
            case "hkne" -> R.drawable.portrait_hkne;
            case "jkno" -> R.drawable.portrait_jkno;
            default -> {
                var contact = ModelContacts.find(id);
                yield contact == null ? 0 : contact.portrait;
            }
        };
        return portrait == 0 ? null : BitmapFactory.decodeResource(getResources(), portrait);
    }

    void setCardPortrait(String id, Bitmap bitmap) {
        portraits.put(id, bitmap);
        Person person = people.get(id);
        if (person != null) person.setPortrait(bitmap);
        invalidate();
    }

    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
    private float centerX() { return getWidth() / 2f; }
    private float canvasHeight() { return getHeight(); }
    private float centerY() { return canvasHeight() / 2f - dp(5); }

    private void layoutGraph() {
        float unit = dp(1) * zoom;
        float avatarScale = Math.max(.72f, Math.min(1.5f, (float) Math.sqrt(zoom)));
        for (Person person : people.values()) {
            person.center.set(centerX() + panX + person.position.x * unit,
                    centerY() + panY + person.position.y * unit);
            person.radius = dp(16 + Math.min(6, person.ports.size() * .42f)) * avatarScale;
            person.portRadius = person.radius + dp(6);
            float x = person.center.x, y = person.center.y, radius = person.portRadius + dp(5);
            person.bounds.set(x - radius, y - radius, x + radius, y + radius + dp(16));
        }
        for (Person person : people.values()) positionPorts(person);
        layoutLabels();
        layoutEdgeMarkers();
        invalidate();
    }

    private void layoutEdgeMarkers() {
        edgeMarkers.clear();
        for (List<Person> group : edgeGroups) group.clear();
        float width = getWidth(), height = canvasHeight();
        if (height <= 0 || width <= 0) return;
        float midX = width / 2f, midY = height / 2f;
        float inset = dp(23);
        for (Person person : people.values()) {
            float x = person.center.x, y = person.center.y;
            if (x >= 0 && x <= width && y >= 0 && y <= height) continue;
            float dx = x - midX, dy = y - midY;
            float horizontal = Math.abs(dx) / Math.max(1, midX - inset);
            float vertical = Math.abs(dy) / Math.max(1, midY - inset);
            ScreenEdge edge;
            if (horizontal >= vertical) {
                edge = dx < 0 ? ScreenEdge.LEFT : ScreenEdge.RIGHT;
                person.edgeProjection = midY + dy / horizontal;
            } else {
                edge = dy < 0 ? ScreenEdge.TOP : ScreenEdge.BOTTOM;
                person.edgeProjection = midX + dx / vertical;
            }
            edgeGroups.get(edge.ordinal()).add(person);
        }
        for (ScreenEdge edge : ScreenEdge.values()) {
            List<Person> group = edgeGroups.get(edge.ordinal());
            if (group.isEmpty()) continue;
            group.sort(Comparator.comparingDouble(person -> person.edgeProjection));
            boolean side = edge == ScreenEdge.LEFT || edge == ScreenEdge.RIGHT;
            float axisStart = side ? markerTop : 0;
            float axisEnd = side ? height - markerBottom : width;
            float perpendicularLength = side ? width : height;
            float margin = Math.min(dp(51), Math.max(0, axisEnd - axisStart) / 2f);
            float limit = Math.max(axisStart + margin, axisEnd - margin);
            float firstSlot = axisStart + margin;
            float spacing = dp(46);
            int capacity = 1 + (int) ((limit - firstSlot) / spacing);
            for (int first = 0; first < group.size(); first += capacity) {
                int end = Math.min(first + capacity, group.size());
                float lane = inset + first / capacity * dp(38);
                float across = switch (edge) {
                    case LEFT -> lane;
                    case RIGHT -> perpendicularLength - lane;
                    case TOP -> markerTop + lane;
                    case BOTTOM -> perpendicularLength - markerBottom - lane;
                };
                float minimum = firstSlot;
                for (int i = first; i < end; i++) {
                    Person person = group.get(i);
                    float maximum = limit - (end - i - 1) * spacing;
                    float along = Math.max(minimum, Math.min(maximum, person.edgeProjection));
                    if (side) person.edgeCenter.set(across, along);
                    else person.edgeCenter.set(along, across);
                    edgeMarkers.add(person);
                    minimum = along + spacing;
                }
            }
        }
    }

    void setMarkerInsets(int top, int bottom) {
        if (markerTop == top && markerBottom == bottom) return;
        markerTop = top;
        markerBottom = bottom;
        layoutEdgeMarkers();
        invalidate();
    }

    private Person edgeMarkerAt(float x, float y) {
        Person closest = null;
        double radius = dp(24);
        for (Person person : edgeMarkers) {
            double distance = Math.hypot(person.edgeCenter.x - x, person.edgeCenter.y - y);
            if (distance < radius) {
                radius = distance;
                closest = person;
            }
        }
        return closest;
    }

    private void positionPorts(Person person) {
        int capacity = Math.max(person.ports.size() + 3, (int) (2 * Math.PI * person.portRadius / dp(8)));
        if (person.portSlots == null || person.portSlots.length != capacity) person.portSlots = new boolean[capacity];
        boolean[] used = person.portSlots;
        java.util.Arrays.fill(used, false);
        for (Port port : person.ports) {
            if (port.wire.sharesEarlierWire) continue;
            Person other = port.source ? port.wire.to : port.wire.from;
            double angle = Math.atan2(other.center.y - person.center.y, other.center.x - person.center.x);
            int closest = 0;
            double error = Double.POSITIVE_INFINITY;
            for (int slot = 0; slot < capacity; slot++) {
                if (used[slot]) continue;
                double difference = Math.abs(Math.IEEEremainder(slot * 2 * Math.PI / capacity - angle, 2 * Math.PI));
                if (difference < error) {
                    closest = slot;
                    error = difference;
                }
            }
            used[closest] = true;
            double direction = closest * 2 * Math.PI / capacity;
            port.position.set(person.center.x + (float) Math.cos(direction) * person.portRadius,
                    person.center.y + (float) Math.sin(direction) * person.portRadius);
            if (port.wire.opposite != null) {
                PointF sharedPort = port.source ? port.wire.opposite.end : port.wire.opposite.start;
                sharedPort.set(port.position);
            }
        }
    }

    private void startIntro() {
        introPlayed = true;
        if (!ValueAnimator.areAnimatorsEnabled() || people.isEmpty()) return;
        Person origin = people.values().iterator().next();
        origin.depth = 0;
        var queue = new ArrayDeque<Person>();
        queue.add(origin);
        int depth = 0, sequence = 0;
        while (!queue.isEmpty()) {
            Person person = queue.remove();
            for (Port port : person.ports) {
                Wire wire = port.wire;
                Person neighbor = port.source ? wire.to : wire.from;
                if (neighbor.depth >= 0) continue;
                neighbor.depth = person.depth + 1;
                neighbor.stagger = sequence++ % 4 * 23;
                depth = Math.max(depth, neighbor.depth);
                wire.launch = 0;
                wire.reverse = !port.source;
                queue.add(neighbor);
            }
        }
        int step = Math.min(250, 550 / Math.max(1, depth));
        int latest = 0;
        for (Person person : people.values()) {
            person.arrival = person.depth >= 0 ? 96 + person.depth * step + person.stagger
                    : 96 + Math.max(step, depth * step - 68) + sequence++ % 4 * 32;
            latest = Math.max(latest, person.arrival);
        }
        for (Wire wire : wires) {
            if (wire.launch == 0) {
                Person source = wire.reverse ? wire.to : wire.from;
                wire.launch = source.arrival + (source == origin ? -44 : 8);
            }
        }
        introTime = 0;
        int duration = latest + 200;
        intro = ValueAnimator.ofInt(0, duration);
        intro.setDuration(duration);
        intro.setInterpolator(new LinearInterpolator());
        intro.addUpdateListener(animation -> {
            introTime = (int) animation.getAnimatedValue();
            invalidate();
        });
        intro.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (intro == animation) intro = null;
                invalidate();
            }
        });
        intro.start();
    }

    private void stopIntro() {
        if (intro != null) intro.cancel();
    }

    private static float progress(float fraction) { return Math.max(0, Math.min(1, fraction)); }

    private float wireOpacity(Wire wire, boolean active) {
        float arrival = Math.max(wire.from.arrival, wire.to.arrival);
        if (wire.launch >= 0) arrival = wire.reverse ? wire.from.arrival : wire.to.arrival;
        float reveal = intro == null ? 1 : progress((introTime - arrival) / 190f);
        if (active) return reveal;
        float shade = touches(wire, spotlight) ? 1 : 1 - .79f * focusLevel;
        return reveal * .78f * shade;
    }

    @Override protected void onDraw(Canvas canvas) {
        if (!laidOut) return;
        if (!introPlayed) startIntro();
        int graph = canvas.save();
        canvas.clipRect(0, 0, getWidth(), canvasHeight());
        Person primary = spotlight.equals(selected) ? people.get(spotlight) : null;
        for (Wire wire : wires) {
            if (isDragged(wire)) continue;
            if (drawsSharedLine(wire)) drawConnection(canvas, wire, primary);
            if (intro != null && wire.launch >= 0 && introTime >= wire.launch) drawTravel(canvas, wire);
        }
        for (Person person : people.values()) drawPerson(canvas, person);
        for (Wire wire : wires) {
            if (isDragged(wire)) continue;
            boolean active = emphasis(wire);
            float opacity = wireOpacity(wire, active);
            if (opacity <= 0) continue;
            if (drawsSharedLine(wire)) {
                boolean portActive = active || (hasOppositeDirection(wire) && emphasis(wire.opposite));
                float portOpacity = wireOpacity(wire, portActive);
                drawPort(canvas, wire.start, portActive, portOpacity);
                drawPort(canvas, wire.end, portActive, portOpacity);
            }
            drawLabel(canvas, wire, active, opacity);
        }
        for (Person person : edgeMarkers) drawEdgeMarker(canvas, person);
        if (portChoice != null) drawPortChoice(canvas);
        if (dragging != null) drawDraggedWire(canvas);
        canvas.restoreToCount(graph);
    }

    private boolean isDragged(Wire wire) {
        return dragging != null && dragging.wire == wire;
    }

    private boolean hasOppositeDirection(Wire wire) {
        return wire.opposite != null && !isDragged(wire.opposite);
    }

    private boolean drawsSharedLine(Wire wire) {
        return !wire.sharesEarlierWire || isDragged(wire.opposite);
    }

    private void drawConnection(Canvas canvas, Wire wire, Person primary) {
        boolean doubleEnded = hasOppositeDirection(wire);
        boolean active = emphasis(wire) || (doubleEnded && emphasis(wire.opposite));
        float opacity = wireOpacity(wire, active);
        if (opacity > 0) {
            boolean primaryLink = primary != null && (wire.from == primary || wire.to == primary);
            int color = primaryLink ? primary.color : wireColor(active);
            float width = primaryLink ? 3f : active ? 1.75f : 1.1f;
            ink(color, opacity);
            drawWire(canvas, wire.start, wire.end, width, doubleEnded, wire);
        }
        if (!active && focusLevel > 0) drawRelationshipFade(canvas, wire, doubleEnded);
    }

    private void layoutLabels() {
        occupied.clear();
        for (Person person : people.values()) occupied.add(person.bounds);
        for (Wire wire : wires) wire.labelBounds.setEmpty();
        Wire priority = portChoice == null ? focused : portChoice.current().wire;
        if (priority != null && dragging == null) placeLabel(priority);
        for (Wire wire : wires)
            if (wire != priority && wire.opposite != null && emphasis(wire)) placeLabel(wire);
        for (Wire wire : wires)
            if (wire != priority && wire.opposite == null && emphasis(wire)) placeLabel(wire);
        for (Wire wire : wires)
            if (!emphasis(wire) && wire.opposite != null) placeLabel(wire);
        for (Wire wire : wires)
            if (!emphasis(wire) && wire.opposite == null) placeLabel(wire);
    }

    private boolean emphasis(Wire wire) {
        if (portChoice != null && portChoice.current().wire == wire) return true;
        if (focused == wire) return true;
        return (focused == null || focusLevel > 0) && touches(wire, selected);
    }

    private boolean touches(Wire wire, String id) {
        return id.equals(wire.edge.from()) || id.equals(wire.edge.to());
    }

    private void updateFocusTiers() {
        for (Person person : people.values()) person.focusTier = 0;
        Person root = people.get(spotlight);
        if (root == null) return;
        root.focusTier = 1;
        for (Port port : root.ports) {
            Person neighbor = port.source ? port.wire.to : port.wire.from;
            if (neighbor.focusTier == 0) neighbor.focusTier = 2;
        }
        for (Wire wire : wires) {
            if (wire.from.focusTier == 2 && wire.to.focusTier == 0) wire.to.focusTier = 3;
            if (wire.to.focusTier == 2 && wire.from.focusTier == 0) wire.from.focusTier = 3;
        }
    }

    private int accent() { return glass.dark ? 0xff80dfc2 : 0xff24816c; }

    private void ink(int color, float opacity) {
        paint.setColor(color);
        paint.setAlpha(Math.round(Color.alpha(color) * opacity));
    }

    private void drawTravel(Canvas canvas, Wire wire) {
        int arrival = wire.reverse ? wire.from.arrival : wire.to.arrival;
        float remaining = 1 - progress((introTime - arrival) / 135f);
        if (remaining <= 0) return;
        PointF from = wire.reverse ? wire.end : wire.start;
        PointF to = wire.reverse ? wire.start : wire.end;
        float dx = to.x - from.x, dy = to.y - from.y;
        float length = (float) Math.hypot(dx, dy);
        if (length < 1) return;
        float head = progress((introTime - wire.launch) / (float) (arrival - wire.launch));
        float tail = Math.max(0, head - dp(75) / length);
        float headX = from.x + head * dx, headY = from.y + head * dy;
        float tailX = from.x + tail * dx, tailY = from.y + tail * dy;
        float fade = remaining * progress(head * 7);
        lightTransform.setScale(Math.max(1, (head - tail) * length), 1);
        lightTransform.postRotate((float) Math.toDegrees(Math.atan2(dy, dx)));
        lightTransform.postTranslate(tailX, tailY);
        trail.setLocalMatrix(lightTransform);
        paint.setShader(trail);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(dp(5));
        paint.setAlpha(Math.round(63 * fade));
        canvas.drawLine(tailX, tailY, headX, headY, paint);
        paint.setStrokeWidth(dp(1.7f));
        paint.setAlpha(Math.round(240 * fade));
        canvas.drawLine(tailX, tailY, headX, headY, paint);
        paint.setStrokeCap(Paint.Cap.BUTT);
        paint.setShader(null);
        drawGlow(canvas, headX, headY, dp(11), fade);
        ink(glass.dark ? 0xffecfff7 : 0xff2a897e, fade);
        canvas.drawCircle(headX, headY, dp(2), paint);
    }

    private void drawGlow(Canvas canvas, float x, float y, float radius, float opacity) {
        lightTransform.setScale(radius, radius);
        lightTransform.postTranslate(x, y);
        glow.setLocalMatrix(lightTransform);
        paint.setShader(glow);
        paint.setAlpha(Math.round(255 * opacity));
        canvas.drawCircle(x, y, radius, paint);
        paint.setShader(null);
    }

    private void drawWire(Canvas canvas, PointF from, PointF to, boolean active, float opacity) {
        ink(wireColor(active), opacity);
        drawWire(canvas, from, to, active ? 1.75f : 1.1f, false, null);
    }

    private int wireColor(boolean active) {
        return active && !selected.isEmpty() ? accent() : glass.dark ? 0xa2a9a9a9 : 0xac696969;
    }

    private void drawRelationshipFade(Canvas canvas, Wire wire, boolean doubleEnded) {
        boolean fromSecond = wire.from.focusTier == 2 && wire.to.focusTier == 3;
        boolean toSecond = wire.to.focusTier == 2 && wire.from.focusTier == 3;
        if (!fromSecond && !toSecond) return;

        PointF second = fromSecond ? wire.start : wire.end;
        PointF third = fromSecond ? wire.end : wire.start;
        float dx = third.x - second.x, dy = third.y - second.y;
        float length = (float) Math.hypot(dx, dy);
        if (length < 1) return;
        lightTransform.setScale(length, 1);
        lightTransform.postRotate((float) Math.toDegrees(Math.atan2(dy, dx)));
        lightTransform.postTranslate(second.x, second.y);
        relationshipFade.setLocalMatrix(lightTransform);
        paint.setShader(relationshipFade);
        paint.setAlpha(Math.round(255 * focusLevel));
        drawWire(canvas, wire.start, wire.end, 1.1f, doubleEnded, wire);
        paint.setShader(null);
    }

    private void drawWire(Canvas canvas, PointF from, PointF to, float widthDp, boolean doubleEnded, Wire labels) {
        float dx = to.x - from.x, dy = to.y - from.y;
        float length = (float) Math.hypot(dx, dy);
        if (length < 1f) return;
        paint.setStrokeWidth(dp(widthDp));
        float cursor = 0f;
        if (labels != null && doubleEnded && !labels.opposite.labelBounds.isEmpty()) {
            Wire reverse = labels.opposite;
            float gap = reverse.labelHalfWidth / length;
            float center = 1f - reverse.labelFraction;
            drawSegment(canvas, from, dx, dy, cursor, center - gap);
            cursor = center + gap;
        }
        if (labels != null && !labels.labelBounds.isEmpty()) {
            float gap = labels.labelHalfWidth / length;
            drawSegment(canvas, from, dx, dy, cursor, labels.labelFraction - gap);
            cursor = labels.labelFraction + gap;
        }
        drawSegment(canvas, from, dx, dy, cursor, 1f);
        if (length < dp(10)) return;
        float scale = Math.min(1f, length / dp(30));
        drawArrow(canvas, to, dx / length, dy / length, widthDp, scale);
        if (doubleEnded) drawArrow(canvas, from, -dx / length, -dy / length, widthDp, scale);
    }

    private void drawSegment(Canvas canvas, PointF from, float dx, float dy, float start, float end) {
        canvas.drawLine(from.x + dx * start, from.y + dy * start,
                from.x + dx * end, from.y + dy * end, paint);
    }

    private void drawArrow(Canvas canvas, PointF end, float dx, float dy, float widthDp, float scale) {
        float x = end.x - dx * dp(7) * scale, y = end.y - dy * dp(7) * scale;
        float base = dp(Math.max(5.5f, widthDp * 2.4f)) * scale;
        float wing = dp(Math.max(3f, widthDp * 1.35f)) * scale;
        arrow.reset();
        arrow.moveTo(x, y);
        arrow.lineTo(x - dx * base - dy * wing, y - dy * base + dx * wing);
        arrow.lineTo(x - dx * base + dy * wing, y - dy * base - dx * wing);
        arrow.close();
        canvas.drawPath(arrow, paint);
    }

    private void drawPort(Canvas canvas, PointF at, boolean active, float opacity) {
        ink(selected.isEmpty() ? (glass.dark ? 0xffb9b9b9 : 0xff777777)
                : active ? accent() : glass.dark ? 0xff8baea1 : 0xff568176, opacity);
        canvas.drawCircle(at.x, at.y, dp(active ? 3.7f : 2.7f), paint);
        ink(glass.dark ? 0xff242424 : 0xfff6f6f6, opacity);
        canvas.drawCircle(at.x, at.y, dp(active ? 2 : 1.35f), paint);
    }

    private void drawPerson(Canvas canvas, Person person) {
        float x = person.center.x, y = person.center.y;
        float reveal = intro == null ? 1 : progress((introTime - person.arrival) / 195f);
        if (intro != null) {
            float pulse = progress(1 - Math.abs(introTime - person.arrival) / 123f);
            if (pulse > 0) {
                drawGlow(canvas, x, y, person.radius + dp(12) * pulse, pulse * .8f);
                ink(accent(), pulse * .73f);
                canvas.drawCircle(x, y, dp(2.2f), paint);
            }
            if (reveal == 0) return;
        }
        float opacity = 1 - (1 - reveal) * (1 - reveal);
        boolean primary = selected.equals(person.node.id());
        Wire candidateWire = portChoice == null ? null : portChoice.current().wire;
        boolean interactive = snapped == person || (settlingPerson == person && lift > 0)
                || (focused != null && (focused.from == person || focused.to == person))
                || (candidateWire != null && (candidateWire.from == person || candidateWire.to == person));
        boolean related = focusLevel > 0 && person.focusTier > 0 && person.focusTier <= 2;
        float shade = related || interactive ? 1 : 1 - .72f * focusLevel;
        float radius = person.radius * (.86f + .14f * opacity);
        if (settlingPerson == person) radius *= 1 + lift * .075f;
        if (related) {
            drawGlow(canvas, x, y, radius + dp(primary ? 21 : 12), focusLevel * (primary ? 1 : .66f));
            ink(accent(), focusLevel * (primary ? .86f : .58f));
            canvas.drawCircle(x, y, radius + dp(primary ? 3.3f : 2.5f), paint);
        }
        opacity *= shade;
        ink(primary || interactive ? accent() : person.color, opacity);
        canvas.drawCircle(x, y, radius + dp(primary || interactive ? 2.1f : 1.35f), paint);
        ink(glass.dark ? 0xff151f1c : 0xfff9fffc, opacity);
        canvas.drawCircle(x, y, radius + dp(.45f), paint);
        drawPortrait(canvas, person, x, y, radius, opacity);
        paint.setTextSize(dp(12));
        paint.setTextAlign(Paint.Align.CENTER);
        ink(glass.dark ? 0xffe8f5ef : 0xff173f34, reveal * shade);
        String name = person.node.name();
        if (name.length() > 9) name = name.substring(0, 9) + "…";
        canvas.drawText(name, x, y + person.portRadius + dp(14), paint);
    }

    private void drawPortrait(Canvas canvas, Person person, float x, float y, float radius, float opacity) {
        if (person.portraitShader != null) {
            float scale = radius * 2 / Math.min(person.portrait.getWidth(), person.portrait.getHeight());
            portraitTransform.setScale(scale, scale);
            portraitTransform.postTranslate(x - person.portrait.getWidth() * scale / 2,
                    y - person.portrait.getHeight() * scale / 2);
            person.portraitShader.setLocalMatrix(portraitTransform);
            portraitPaint.setShader(person.portraitShader);
            portraitPaint.setAlpha(Math.round(255 * opacity));
            canvas.drawCircle(x, y, radius, portraitPaint);
            portraitPaint.setShader(null);
        } else {
            String name = person.node.name();
            paint.setTextSize(radius);
            paint.setTextAlign(Paint.Align.CENTER);
            ink(glass.dark ? 0xffe8f5ef : 0xff173f34, opacity);
            if (!name.isEmpty()) canvas.drawText(name, 0, name.offsetByCodePoints(0, 1), x,
                    y - (paint.ascent() + paint.descent()) / 2, paint);
        }
    }

    private void drawEdgeMarker(Canvas canvas, Person person) {
        float x = person.edgeCenter.x, y = person.edgeCenter.y;
        float opacity = intro == null ? 1f : progress((introTime - person.arrival) / 195f);
        if (opacity <= 0) return;
        float radius = dp(12);
        ink(glass.dark ? 0xe81a232c : 0xebf6faf9, opacity);
        canvas.drawCircle(x, y, dp(16), paint);
        ink(person.color, opacity);
        canvas.drawCircle(x, y, radius + dp(1.25f), paint);
        ink(glass.dark ? 0xff151f1c : 0xfff9fffc, opacity);
        canvas.drawCircle(x, y, radius, paint);
        drawPortrait(canvas, person, x, y, radius, opacity);

        float dx = person.center.x - x, dy = person.center.y - y;
        float distance = (float) Math.hypot(dx, dy);
        dx /= distance;
        dy /= distance;
        float tipX = x + dx * dp(21), tipY = y + dy * dp(21);
        float baseX = x + dx * dp(14), baseY = y + dy * dp(14);
        float wing = dp(3.5f);
        arrow.reset();
        arrow.moveTo(tipX, tipY);
        arrow.lineTo(baseX - dy * wing, baseY + dx * wing);
        arrow.lineTo(baseX + dy * wing, baseY - dx * wing);
        arrow.close();
        ink(glass.dark ? 0xffe0f1ed : 0xff234a42, opacity);
        canvas.drawPath(arrow, paint);
    }

    private void placeLabel(Wire wire) {
        if (dragging != null && dragging.wire == wire) return;
        boolean active = emphasis(wire);
        paint.setTextSize(dp(active ? 11 : 10));
        if (wire.caption == null) {
            String label = wire.edge.label();
            int bracket = label.indexOf('（');
            if (bracket >= 0 && label.endsWith("）")) label = label.substring(bracket + 1, label.length() - 1);
            wire.caption = label;
        }
        float dx = wire.end.x - wire.start.x, dy = wire.end.y - wire.start.y;
        float length = (float) Math.hypot(dx, dy);
        if (length < 1) return;
        float targetEnd = length - dp(18);
        float targetStart = wire.opposite == null ? dp(5) : length / 2f + dp(2);
        float availableText = targetEnd - targetStart - dp(10);
        if (availableText < dp(20)) return;
        float alongX = Math.abs(dx) / length, alongY = Math.abs(dy) / length;
        for (int width : LABEL_WIDTHS) {
            String caption = TextUtils.ellipsize(wire.caption, paint,
                    Math.min(dp(width), availableText), TextUtils.TruncateAt.END).toString();
            if (caption.isEmpty()) continue;
            float halfWidth = paint.measureText(caption) / 2 + dp(5);
            float halfHeight = dp(9);
            float extentX = alongX * halfWidth + alongY * halfHeight;
            float extentY = alongY * halfWidth + alongX * halfHeight;
            float earliest = Math.max(length * .54f, targetStart + halfWidth);
            float latest = targetEnd - halfWidth;
            if (latest < earliest) continue;
            for (float fraction : LABEL_POSITIONS) {
                float position = (earliest + (latest - earliest) * fraction) / length;
                float x = wire.start.x + dx * position, y = wire.start.y + dy * position;
                candidate.set(x - extentX, y - extentY, x + extentX, y + extentY);
                if (labelFits()) {
                    wire.shownCaption = caption;
                    wire.labelFraction = position;
                    wire.labelHalfWidth = halfWidth;
                    float angle = (float) Math.toDegrees(Math.atan2(dy, dx));
                    if (angle > 90f) angle -= 180f;
                    if (angle <= -90f) angle += 180f;
                    wire.labelAngle = angle;
                    wire.labelBounds.set(candidate);
                    occupied.add(wire.labelBounds);
                    return;
                }
            }
        }
    }

    private boolean hitsLabel(Wire wire, float x, float y) {
        if (!wire.labelBounds.contains(x, y)) return false;
        float dx = x - wire.labelBounds.centerX(), dy = y - wire.labelBounds.centerY();
        double radians = Math.toRadians(wire.labelAngle);
        double cos = Math.cos(radians), sin = Math.sin(radians);
        return Math.abs(dx * cos + dy * sin) <= wire.labelHalfWidth
                && Math.abs(-dx * sin + dy * cos) <= dp(9);
    }

    private boolean labelFits() {
        if (candidate.left < 0 || candidate.right > getWidth()
                || candidate.top < 0 || candidate.bottom > canvasHeight()) return false;
        for (RectF other : occupied) {
            if (RectF.intersects(other, candidate)) return false;
        }
        return true;
    }

    private void drawLabel(Canvas canvas, Wire wire, boolean active, float opacity) {
        if (wire.labelBounds.isEmpty()) return;
        RectF bounds = wire.labelBounds;
        float halfWidth = wire.labelHalfWidth, halfHeight = dp(9);
        int save = canvas.save();
        canvas.translate(bounds.centerX(), bounds.centerY());
        canvas.rotate(wire.labelAngle);
        boolean highlighted = active && !selected.isEmpty();
        ink(highlighted ? (glass.dark ? 0x9e8ae4ca : 0x8d79bca6)
                : glass.dark ? 0x889e9e9e : 0x887d7d7d, opacity);
        canvas.drawRoundRect(-halfWidth, -halfHeight, halfWidth, halfHeight, halfHeight, halfHeight, paint);
        ink(highlighted ? (glass.dark ? 0xf1295146 : 0xf4e0f3ea)
                : glass.dark ? 0xf2303030 : 0xf5eeeeee, opacity);
        float inset = dp(.55f);
        canvas.drawRoundRect(-halfWidth + inset, -halfHeight + inset, halfWidth - inset, halfHeight - inset,
                halfHeight - inset, halfHeight - inset, paint);
        ink(highlighted ? (glass.dark ? 0xffe6f5ee : 0xff214f40)
                : glass.dark ? 0xffededed : 0xff383838, opacity);
        paint.setTextSize(dp(active ? 11 : 10));
        paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(wire.shownCaption, 0, -(paint.ascent() + paint.descent()) / 2, paint);
        canvas.restoreToCount(save);
    }

    private static final int[] LABEL_WIDTHS = {107, 76, 50, 28};
    private static final float[] LABEL_POSITIONS = {1f, .75f, .5f, .25f, 0f};

    private void drawPortChoice(Canvas canvas) {
        for (Port port : portChoice.ports) {
            if (!port.wire.sharesEarlierWire) drawPort(canvas, port.position, true, .75f);
        }
        var at = portChoice.current().position;
        drawGlow(canvas, at.x, at.y, dp(18), 1);
        ink(accent(), 1);
        canvas.drawCircle(at.x, at.y, dp(7), paint);
        drawPort(canvas, at, true, 1);
    }

    private void drawDraggedWire(Canvas canvas) {
        PointF free = snapped == null ? finger : snapPoint;
        PointF fixed = dragging.source ? dragging.wire.end : dragging.wire.start;
        drawWire(canvas, dragging.source ? free : fixed, dragging.source ? fixed : free, true, 1);
        drawPort(canvas, fixed, true, 1);
        if (snapped != null) {
            paint.setColor(accent());
            canvas.drawCircle(free.x, free.y, dp(7), paint);
        }
        drawPort(canvas, free, true, 1);
    }

    private Port nearestPort(float x, float y) {
        Port best = null;
        double nearest = dp(24);
        for (Person person : people.values()) {
            if (Math.hypot(x - person.center.x, y - person.center.y) < person.radius - dp(2)) continue;
            for (Port port : person.ports) {
                double distance = Math.hypot(x - port.position.x, y - port.position.y);
                if (distance < nearest) { nearest = distance; best = port; }
            }
        }
        return best;
    }

    private Wire nearestWire(float x, float y) {
        Wire best = null;
        double nearest = dp(12);
        for (Wire wire : wires) {
            if (wire.sharesEarlierWire) continue;
            float vx = wire.end.x - wire.start.x, vy = wire.end.y - wire.start.y;
            float lengthSquared = vx * vx + vy * vy;
            if (lengthSquared == 0) continue;
            float position = ((x - wire.start.x) * vx + (y - wire.start.y) * vy) / lengthSquared;
            if (position < 0 || position > 1) continue;
            double distance = Math.hypot(x - wire.start.x - position * vx, y - wire.start.y - position * vy);
            if (distance < nearest) {
                nearest = distance;
                best = position < .5f && wire.opposite != null ? wire.opposite : wire;
            }
        }
        return best;
    }

    private Person nearestPerson(float x, float y, String excluded, float margin) {
        Person best = null;
        double nearest = Double.POSITIVE_INFINITY;
        for (Person person : people.values()) {
            if (person.node.id().equals(excluded)) continue;
            double distance = Math.hypot(x - person.center.x, y - person.center.y);
            if (distance < nearest && distance <= person.portRadius + dp(margin)) {
                nearest = distance;
                best = person;
            }
        }
        return best;
    }

    private void showPortChoice() {
        var choice = portChoice;
        var wire = choice.current().wire;
        int instructions = R.string.relationship_port_choose;
        if (choice.axis == SelectionAxis.HORIZONTAL) instructions = R.string.relationship_port_choose_horizontal;
        if (choice.axis == SelectionAxis.VERTICAL) instructions = R.string.relationship_port_choose_vertical;
        String names = wire.from.node.name() + " → " + wire.to.node.name();
        String title = getContext().getString(R.string.relationship_port_candidate, names, choice.index() + 1, choice.ports.size());
        portHint.accept(title, getContext().getString(instructions));
        layoutLabels();
        invalidate();
    }

    private void updatePortChoice(float x, float y) {
        var choice = portChoice;
        float dx = x - downX, dy = y - downY;
        boolean firstMove = choice.axis == null;
        if (firstMove) {
            if (Math.max(Math.abs(dx), Math.abs(dy)) < dp(9)) return;
            choice.axis = Math.abs(dx) > Math.abs(dy) ? SelectionAxis.HORIZONTAL : SelectionAxis.VERTICAL;
        }
        float along = choice.axis == SelectionAxis.HORIZONTAL ? dx : dy;
        float across = choice.axis == SelectionAxis.HORIZONTAL ? dy : dx;
        if (!firstMove && Math.abs(across) >= dp(44)) {
            Port port = choice.current();
            closePortChoice();
            beginWireDrag(port, x, y);
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            return;
        }

        float stride = dp(18);
        float remaining = along - choice.steps * stride;
        int steps = choice.steps;
        if (Math.abs(remaining) >= dp(11)) {
            int advance = 1 + (int) ((Math.abs(remaining) - dp(11)) / stride);
            choice.steps += remaining > 0 ? advance : -advance;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        if (firstMove || choice.steps != steps) showPortChoice();
    }

    private void closePortChoice() {
        portChoice = null;
        portHint.accept("", "");
        layoutLabels();
        invalidate();
    }

    private void beginWireDrag(Port port, float x, float y) {
        dragging = port;
        focused = port.wire;
        movedWire = false;
        downX = x;
        downY = y;
        layoutLabels();
        updateDrag(x, y);
    }

    private void updateDrag(float x, float y) {
        finger.set(x, y);
        if (Math.hypot(x - downX, y - downY) > dp(7)) movedWire = true;
        var edge = dragging.wire.edge;
        Person previous = snapped;
        if (snapped == null || Math.hypot(x - snapped.center.x, y - snapped.center.y) > snapped.portRadius + dp(25)) {
            snapped = nearestPerson(x, y, dragging.source ? edge.to() : edge.from(), 18);
        }
        if (snapped != null) {
            if (snapped != previous && movedWire) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            PointF fixed = dragging.source ? dragging.wire.end : dragging.wire.start;
            double angle = Math.atan2(fixed.y - snapped.center.y, fixed.x - snapped.center.x);
            snapPoint.set(snapped.center.x + (float) Math.cos(angle) * snapped.portRadius,
                    snapped.center.y + (float) Math.sin(angle) * snapped.portRadius);
        }
        invalidate();
    }

    private void shiftPerson(float x, float y) {
        float unit = dp(1) * zoom;
        pressedPerson.position.set(startPosition.x + (x - downX) / unit,
                startPosition.y + (y - downY) / unit);
        layoutGraph();
    }

    private void liftPerson(Person person, boolean pickedUp) {
        if (portraitMotion != null) portraitMotion.cancel();
        if (settlingPerson != person) lift = 0;
        settlingPerson = person;
        float goal = pickedUp ? 1 : 0;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            lift = goal;
            invalidate();
            return;
        }
        portraitMotion = ValueAnimator.ofFloat(lift, goal);
        portraitMotion.setDuration(pickedUp ? 90 : 180);
        portraitMotion.setInterpolator(new DecelerateInterpolator(1.6f));
        portraitMotion.addUpdateListener(animation -> {
            lift = (float) animation.getAnimatedValue();
            invalidate();
        });
        portraitMotion.start();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            stopIntro();
            if (panGlide != null) panGlide.cancel();
            pinching = false;
            panned = false;
            movedPerson = false;
        }
        if (portChoice != null) {
            if (action == MotionEvent.ACTION_MOVE) {
                updatePortChoice(event.getX(), event.getY());
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
                closePortChoice();
                held = null;
                if (action != MotionEvent.ACTION_POINTER_DOWN) {
                    scale.onTouchEvent(event);
                    gestures.onTouchEvent(event);
                    return true;
                }
            }
        }
        if (dragging != null) {
            if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) updateDrag(event.getX(), event.getY());
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
                Port port = dragging;
                String target = snapped == null ? null : snapped.node.id();
                dragging = null;
                snapped = null;
                held = null;
                layoutLabels();
                String original = port.source ? port.wire.edge.from() : port.wire.edge.to();
                if (action == MotionEvent.ACTION_UP && (movedWire || (target != null && !target.equals(original)))) {
                    var edge = port.wire.edge;
                    // Dropping on the fixed endpoint cancels the move.
                    if (target != null || nearestPerson(event.getX(), event.getY(), null, 18) == null)
                        drop.accept(edge, port.source, target);
                }
                invalidate();
            }
            if (action != MotionEvent.ACTION_POINTER_DOWN) {
                scale.onTouchEvent(event);
                gestures.onTouchEvent(event);
                return true;
            }
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_CANCEL) {
            held = null;
            if (movedPerson && pressedPerson != null) {
                pressedPerson.position.set(startPosition);
                liftPerson(pressedPerson, false);
                layoutGraph();
            }
            pressedPerson = null;
            pinching = action == MotionEvent.ACTION_POINTER_DOWN;
        }
        scale.onTouchEvent(event);
        gestures.onTouchEvent(event);
        if (action == MotionEvent.ACTION_MOVE && pressedPerson != null &&
                (movedPerson || Math.hypot(event.getX() - downX, event.getY() - downY) > touchSlop)) {
            if (!movedPerson) liftPerson(pressedPerson, true);
            movedPerson = true;
            shiftPerson(event.getX(), event.getY());
        }
        if (action == MotionEvent.ACTION_UP && pressedPerson != null) {
            if (movedPerson) {
                shiftPerson(event.getX(), event.getY());
                Person person = pressedPerson;
                pressedPerson = null;
                liftPerson(person, false);
                move.accept(person.node.id(), new WorldRelationshipMap.Position(person.position.x, person.position.y));
                invalidate();
            }
            pressedPerson = null;
        }
        return true;
    }

    @Override public boolean performClick() { return super.performClick(); }
}
