package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.Road.Node;
import org.pepsoft.worldpainter.operations.AbstractOperation;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Area;
import java.util.UUID;
import java.util.ArrayList;
import java.util.List;

import static org.pepsoft.worldpainter.Road.ROADS;

/** The preview stays local to the editor until the mouse is released. */
final class RoadTool extends AbstractOperation {
    RoadTool(WorldPainter view) {
        super("Roads", "Click to add points, drag to move, right-click to remove", "roads");
        setView(view);
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        JComboBox<String> presets = new JComboBox<>(new String[] {
                "Apply preset…", "Village street", "Two-lane road", "Country road"
        });
        presets.addActionListener(e -> {
            int preset = presets.getSelectedIndex();
            if (preset > 0) {
                applyPreset(preset);
                presets.setSelectedIndex(0);
            }
        });
        panel.add(presets);
        JPanel actions = new JPanel(new GridLayout(1, 2, 2, 0));
        JButton start = new JButton("New");
        start.setToolTipText("Finish this road and start another");
        start.addActionListener(e -> {
            mode.setSelectedItem(EDIT_ROAD);
            select(-1);
        });
        actions.add(start);
        remove.addActionListener(e -> {
            if (selected >= 0) {
                replace(null);
            }
        });
        actions.add(remove);
        panel.add(actions);
        panel.add(setting("Place", mode));
        panel.add(setting("Size", detailSize));
        detailSize.setToolTipText("Marking width, number of parking spaces, entrance width or roundabout radius");
        mode.addActionListener(e -> resetPlacementSize());
        resetPlacementSize();
        panel.add(segmentOnly);
        segmentOnly.setToolTipText("Edit the segment leaving the selected point");
        segmentOnly.addActionListener(e -> select(selected, point));
        JButton reset = new JButton("Reset segment style");
        reset.addActionListener(e -> {
            if (hasSegment()) {
                Road road = roads().get(selected);
                Node node = road.nodes().get(point);
                replacePoint(new Node(node.x(), node.y(), node.elevation(), node.junction(), null, node.details()));
            }
        });
        panel.add(reset);
        panel.add(setting("Width", width));
        panel.add(setting("Surface", surface));
        panel.add(setting("Edge", edge));
        panel.add(setting("Edge width", edgeWidth));
        panel.add(curved);
        panel.add(markings);
        panel.add(smooth);
        panel.add(slopes);
        slopes.setToolTipText("Blend the roadbed into the adjacent terrain during export");
        slopes.addActionListener(e -> updateStyle());
        JPanel gradeActions = new JPanel(new GridLayout(1, 2, 2, 0));
        gradeActions.add(elevation);
        elevation.addActionListener(e -> editElevation());
        gradeActions.add(profile);
        profile.addActionListener(e -> showProfile());
        panel.add(gradeActions);
        markings.setToolTipText("Add a dashed centre line");
        smooth.setToolTipText("Smooth the roadbed along the route when exporting");
        panel.add(new JLabel("<html>Click to add points.<br>Drag to move.<br>Right-click to remove.<br>Shift-click to add nearby.<br>Ctrl-click another road to connect.</html>"));
        curved.setToolTipText("Smooth bends through three or more points");
        width.addChangeListener(e -> updateStyle());
        surface.addActionListener(e -> updateStyle());
        edge.addActionListener(e -> updateStyle());
        edgeWidth.addChangeListener(e -> updateStyle());
        curved.addActionListener(e -> updateStyle());
        markings.addActionListener(e -> updateStyle());
        smooth.addActionListener(e -> updateStyle());
        view.addPropertyChangeListener("dimension", e -> select(-1));
    }

    private static JPanel setting(String label, JComponent control) {
        JPanel row = new JPanel(new BorderLayout(4, 0));
        JLabel name = new JLabel(label);
        name.setLabelFor(control);
        row.add(name, BorderLayout.WEST);
        row.add(control, BorderLayout.CENTER);
        return row;
    }

    private void applyPreset(int preset) {
        updating = true;
        try {
            switch (preset) {
                case 1 -> {
                    width.setValue(9);
                    surface.setSelectedItem(Terrain.SANDSTONE);
                    edge.setSelectedItem(Terrain.ANDESITE);
                    markings.setSelected(false);
                }
                case 2 -> {
                    width.setValue(11);
                    surface.setSelectedItem(Terrain.GREY_STAINED_CLAY);
                    edge.setSelectedItem(Terrain.DIORITE);
                    markings.setSelected(true);
                }
                case 3 -> {
                    width.setValue(7);
                    surface.setSelectedItem(Terrain.GREY_STAINED_CLAY);
                    edge.setSelectedItem(Terrain.GRAVEL);
                    markings.setSelected(false);
                }
                default -> throw new IllegalArgumentException("Unknown road preset");
            }
            edgeWidth.setValue(1);
            smooth.setSelected(true);
        } finally {
            updating = false;
        }
        updateStyle();
    }

    @Override public JPanel getOptionsPanel() { return panel; }

    @Override protected void activate() {
        getView().addMouseListener(mouse);
        getView().addMouseMotionListener(mouse);
        select(-1);
    }

    @Override protected void deactivate() {
        getView().removeMouseListener(mouse);
        getView().removeMouseMotionListener(mouse);
        select(-1);
    }

    @Override public void interrupt() {
        dragging = -1;
        preview = null;
        getView().repaint();
    }

    void historyChanged() {
        select(selected, point);
    }

    private List<Road> roads() {
        return getDimension() == null ? List.of() : getDimension().getAttribute(ROADS);
    }

    private void select(int index) {
        select(index, -1);
    }

    private boolean hasSegment() {
        return selected >= 0 && point >= 0 && point < roads().get(selected).segmentCount();
    }

    private void select(int index, int nodeIndex) {
        interrupt();
        List<Road> roads = roads();
        selected = index >= 0 && index < roads.size() ? index : -1;
        point = selected >= 0 && nodeIndex < roads.get(selected).nodes().size() ? nodeIndex : -1;
        elevation.setEnabled(point >= 0);
        profile.setEnabled(selected >= 0);
        remove.setEnabled(selected >= 0);
        segmentOnly.setEnabled(hasSegment());
        if (!hasSegment()) {
            segmentOnly.setSelected(false);
        }
        if (selected >= 0) {
            Road road = roads.get(selected);
            Road.Style style = segmentOnly.isSelected() && hasSegment() ? road.styleAt(point) : road.defaultStyle();
            updating = true;
            try {
                width.setValue(style.width());
                surface.setSelectedItem(style.surface());
                curved.setSelected(road.curved());
                edge.setSelectedItem(style.edge() != null ? style.edge() : NO_EDGE);
                markings.setSelected(style.markings());
                edgeWidth.setValue(style.edgeWidth());
                smooth.setSelected(road.smooth());
                slopes.setSelected(road.slopes());
            } finally {
                updating = false;
            }
        }
    }

    private Road.Style chosenStyle() {
        return new Road.Style((Integer) width.getValue(), (Terrain) surface.getSelectedItem(),
                edge.getSelectedItem() instanceof Terrain terrain ? terrain : null, markings.isSelected(), (Integer) edgeWidth.getValue());
    }

    private Road styled(List<Node> points, Road.Style style) {
        return new Road(points, style.width(), style.surface(), curved.isSelected(), style.edge(),
                style.markings(), smooth.isSelected(), slopes.isSelected(), style.edgeWidth(),
                selected >= 0 && roads().get(selected).loop());
    }

    private void updateStyle() {
        if (updating || selected < 0 || selected >= roads().size()) {
            return;
        }
        Road road = roads().get(selected);
        Road.Style style = chosenStyle();
        List<Node> points = new ArrayList<>(road.nodes());
        if (segmentOnly.isSelected() && hasSegment()) {
            Node node = points.get(point);
            points.set(point, new Node(node.x(), node.y(), node.elevation(), node.junction(), style, node.details()));
            style = road.defaultStyle();
        }
        replace(styled(points, style));
    }

    private void replacePoint(Node node) {
        Road road = roads().get(selected);
        List<Node> points = new ArrayList<>(road.nodes());
        points.set(point, node);
        replace(road.withNodes(points));
    }

    private void replace(Road road) {
        List<Road> edited = new ArrayList<>(roads());
        int index = selected;
        if (road == null) {
            edited.remove(index);
            index = -1;
        } else if (index < 0) {
            index = edited.size();
            edited.add(road);
        } else {
            edited.set(index, road);
        }
        commit(edited, index, point);
    }

    private void commit(List<Road> edited, int index, int nodeIndex) {
        Dimension dimension = getDimension();
        if (dimension == null) {
            return;
        }
        if (!edited.equals(roads())) {
            dimension.armSavePoint();
            dimension.setAttribute(ROADS, List.copyOf(edited), true);
            dimension.armSavePoint();
        }
        select(index, nodeIndex);
    }

    private void editElevation() {
        if (point < 0) {
            return;
        }
        Dimension dimension = getDimension();
        Road road = roads().get(selected);
        Node node = road.nodes().get(point);
        int min = dimension.getMinHeight(), max = dimension.getMaxHeight() - 1;
        int height = node.elevation() != null ? node.elevation() : Math.round(dimension.getHeightAt(node.x(), node.y()));
        JSpinner value = new JSpinner(new SpinnerNumberModel(Math.max(min, Math.min(max, height)), min, max, 1));
        Object[] options = {"Pin", "Automatic", "Cancel"};
        int answer = JOptionPane.showOptionDialog(panel, value, "Point elevation (Y)", JOptionPane.DEFAULT_OPTION,
                JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
        if (answer == 0 || answer == 1) {
            Integer target = answer == 0 ? (Integer) value.getValue() : null;
            Node pinned = new Node(node.x(), node.y(), target, node.junction(), node.style(), node.details());
            changeLinked(road, pinned, point);
        }
    }

    private void changeLinked(Road road, Node replacement, int nodeIndex) {
        commit(linkedRoads(road, replacement, nodeIndex), selected, nodeIndex);
    }

    private List<Road> linkedRoads(Road road, Node replacement, int nodeIndex) {
        List<Road> edited = new ArrayList<>(roads());
        edited.set(selected, road);
        UUID link = replacement.junction();
        for (int i = 0; i < edited.size(); i++) {
            Road other = edited.get(i);
            List<Node> points = new ArrayList<>(other.nodes());
            for (int j = 0; j < points.size(); j++) {
                Node old = points.get(j);
                if (i == selected && j == nodeIndex) {
                    points.set(j, replacement);
                } else if (link != null && link.equals(old.junction())) {
                    points.set(j, new Node(replacement.x(), replacement.y(), replacement.elevation(), link, old.style(), old.details()));
                }
            }
            if (!points.equals(other.nodes())) {
                edited.set(i, other.withNodes(points));
            }
        }
        return edited;
    }

    private void showProfile() {
        if (selected < 0 || roads().get(selected).nodes().size() < 2) {
            return;
        }
        Road road = roads().get(selected);
        List<RoadGrade.Vertex> vertices = new RoadGrade(getDimension(), road).vertices();
        JOptionPane.showMessageDialog(panel, new RoadProfile(vertices, road.graded()), "Road elevation profile",
                JOptionPane.PLAIN_MESSAGE);
    }

    private record Snap(int road, int segment, RoadDetail.Projection projection, RoadDetail.Frame frame) {}

    private void connect(MouseEvent event) {
        Node clicked = position(event);
        List<Road> edited = new ArrayList<>(roads());
        Snap snap = snap(clicked, selected, false);
        if (snap == null || (selected >= 0 && edited.get(selected).loop())) {
            Toolkit.getDefaultToolkit().beep();
            return;
        }
        Road other = edited.get(snap.road);
        List<Node> target = new ArrayList<>(other.nodes());
        int index = snap.segment;
        int x = (int) Math.floor(snap.frame.x()), y = (int) Math.floor(snap.frame.y());
        Node a = target.get(index), b = other.nodeAt(index + 1);
        Node node;
        if (a.x() == x && a.y() == y) {
            node = a;
        } else if (b.x() == x && b.y() == y) {
            node = b;
            index = (index + 1) % target.size();
        } else {
            double split = snap.projection.fraction();
            List<RoadDetail> before = new ArrayList<>(), after = new ArrayList<>();
            for (RoadDetail detail : a.details()) {
                if (detail.fraction() < split) {
                    before.add(detail.at(detail.fraction() / split));
                } else {
                    after.add(detail.at((detail.fraction() - split) / (1 - split)));
                }
            }
            target.set(index, a.withDetails(before));
            node = new Node(x, y, null, null, a.style(), after);
            target.add(++index, node);
        }
        UUID link = node.junction() != null ? node.junction() : UUID.randomUUID();
        target.set(index, new Node(x, y, node.elevation(), link, node.style(), node.details()));
        edited.set(snap.road, other.withNodes(target));
        Road current = selected >= 0 ? edited.get(selected) : null;
        List<Node> points = current == null ? new ArrayList<>() : new ArrayList<>(current.nodes());
        Node last = points.isEmpty() ? null : points.get(points.size() - 1);
        if (last != null && last.x() == x && last.y() == y) {
            points.set(points.size() - 1, new Node(x, y, node.elevation(), link, last.style(), last.details()));
        } else {
            points.add(new Node(x, y, node.elevation(), link, null));
        }
        int roadIndex = selected >= 0 ? selected : edited.size();
        if (current == null) {
            edited.add(styled(points, chosenStyle()));
        } else {
            edited.set(roadIndex, current.withNodes(points));
        }
        commit(edited, roadIndex, points.size() - 1);
    }

    private Snap snap(Node clicked, int excluded, boolean nearEdge) {
        double radius = Math.max(2, Math.min(20, Math.scalb(9.0, -getView().getZoom())));
        double best = Double.POSITIVE_INFINITY;
        Snap result = null;
        List<Road> roads = roads();
        for (int i = roads.size() - 1; i >= 0; i--) {
            if (i == excluded) {
                continue;
            }
            Road road = roads.get(i);
            for (int j = 0; j < road.segmentCount(); j++) {
                RoadDetail.Alignment alignment = new RoadDetail.Alignment(road.path(j, j + 1));
                RoadDetail.Projection projection = alignment.project(clicked.x() + 0.5, clicked.y() + 0.5);
                double tolerance = radius + (nearEdge ? road.styleAt(j).width() / 2.0 : 0);
                if (projection.distanceSquared() <= tolerance * tolerance && projection.distanceSquared() < best) {
                    best = projection.distanceSquared();
                    result = new Snap(i, j, projection, alignment.frame(projection.fraction()));
                }
            }
        }
        return result;
    }

    private void resetPlacementSize() {
        Object choice = mode.getSelectedItem();
        int initial = choice == ROUNDABOUT ? 12 : choice == RoadDetail.Kind.PARKING ? 4 : 6;
        int maximum = choice == ROUNDABOUT ? 96 : 16;
        detailSize.setModel(new SpinnerNumberModel(initial, choice == ROUNDABOUT ? 4 : 1, maximum, 1));
        detailSize.setEnabled(choice != EDIT_ROAD && choice != RoadDetail.Kind.ARROW);
    }

    private void placeRoundabout(Node centre) {
        Road.Style style = chosenStyle();
        int radius = Math.max((Integer) detailSize.getValue(), (style.width() + 1) / 2 + 3);
        List<Road> edited = new ArrayList<>(roads());
        edited.add(Road.roundabout(centre.x(), centre.y(), radius, style, smooth.isSelected(), slopes.isSelected()));
        mode.setSelectedItem(EDIT_ROAD);
        commit(edited, edited.size() - 1, 0);
    }

    private void placeDetail(Node clicked, RoadDetail.Kind kind) {
        Snap snap = snap(clicked, -1, true);
        if (snap == null) {
            Toolkit.getDefaultToolkit().beep();
            return;
        }
        List<Road> edited = new ArrayList<>(roads());
        Road road = edited.get(snap.road);
        List<Node> points = new ArrayList<>(road.nodes());
        Node node = points.get(snap.segment);
        List<RoadDetail> details = new ArrayList<>(node.details());
        details.add(new RoadDetail(kind, snap.projection.fraction(), snap.projection.side(), (Integer) detailSize.getValue()));
        points.set(snap.segment, node.withDetails(details));
        edited.set(snap.road, road.withNodes(points));
        commit(edited, snap.road, snap.segment);
    }

    private void removeDetail(Node clicked) {
        List<Road> edited = new ArrayList<>(roads());
        double x = clicked.x() + 0.5, y = clicked.y() + 0.5;
        for (int i = edited.size() - 1; i >= 0; i--) {
            Road road = edited.get(i);
            List<Node> points = new ArrayList<>(road.nodes());
            for (int j = road.segmentCount() - 1; j >= 0; j--) {
                Node node = points.get(j);
                if (node.details().isEmpty()) {
                    continue;
                }
                RoadDetail.Alignment alignment = new RoadDetail.Alignment(road.path(j, j + 1));
                List<RoadDetail> details = new ArrayList<>(node.details());
                for (int k = details.size() - 1; k >= 0; k--) {
                    RoadDetail.Geometry geometry = details.get(k).geometry(alignment, road.styleAt(j));
                    if ((geometry.pavement() != null && geometry.pavement().contains(x, y))
                            || geometry.markings().intersects(x - 0.75, y - 0.75, 1.5, 1.5)) {
                        details.remove(k);
                        points.set(j, node.withDetails(details));
                        edited.set(i, road.withNodes(points));
                        commit(edited, i, j);
                        return;
                    }
                }
            }
        }
    }

    private Node position(MouseEvent event) {
        Point p = getView().viewToWorld(event.getPoint());
        return new Node(p.x, p.y);
    }

    private final MouseAdapter mouse = new MouseAdapter() {
        @Override public void mousePressed(MouseEvent e) {
            boolean left = SwingUtilities.isLeftMouseButton(e);
            if (getDimension() == null || (!left && !SwingUtilities.isRightMouseButton(e))) {
                return;
            }
            if (left && (e.isControlDown() || e.isAltDown())) {
                connect(e);
                return;
            }
            if (mode.getSelectedItem() != EDIT_ROAD) {
                Node clicked = position(e);
                if (!left) {
                    removeDetail(clicked);
                } else if (mode.getSelectedItem() == ROUNDABOUT) {
                    placeRoundabout(clicked);
                } else if (mode.getSelectedItem() instanceof RoadDetail.Kind kind) {
                    placeDetail(clicked, kind);
                }
                return;
            }
            List<Road> roads = roads();
            if (!e.isShiftDown()) {
                double best = 49;
                int roadIndex = -1, nodeIndex = -1;
                double half = Math.scalb(0.5, getView().getZoom());
                for (int i = roads.size() - 1; i >= 0; i--) {
                    List<Node> points = roads.get(i).nodes();
                    for (int j = 0; j < points.size(); j++) {
                        Node node = points.get(j);
                        Point p = getView().worldToView(node.x(), node.y());
                        double distance = e.getPoint().distanceSq(p.x + half, p.y + half);
                        if (distance < best) {
                            best = distance;
                            roadIndex = i;
                            nodeIndex = j;
                        }
                    }
                }
                if (roadIndex >= 0) {
                    select(roadIndex, nodeIndex);
                    if (left) {
                        dragging = nodeIndex;
                    } else {
                        List<Node> points = new ArrayList<>(roads.get(selected).nodes());
                        if (!roads.get(roadIndex).loop() || points.size() > 3) {
                            points.remove(nodeIndex);
                            replace(points.isEmpty() ? null : roads.get(roadIndex).withNodes(points));
                        }
                    }
                    return;
                }
            }
            if (left && (selected < 0 || !roads.get(selected).loop())) {
                List<Node> points = selected < 0 ? new ArrayList<>() : new ArrayList<>(roads.get(selected).nodes());
                Node node = position(e);
                if (points.isEmpty() || !points.get(points.size() - 1).equals(node)) {
                    points.add(node);
                    point = points.size() - 1;
                    replace(selected < 0 ? styled(points, chosenStyle()) : roads.get(selected).withNodes(points));
                }
            }
        }

        @Override public void mouseDragged(MouseEvent e) {
            if (dragging >= 0) {
                List<Node> points = new ArrayList<>(roads().get(selected).nodes());
                Node at = position(e);
                points.set(dragging, points.get(dragging).at(at.x(), at.y()));
                preview = roads().get(selected).withNodes(points);
                getView().repaint();
            }
        }

        @Override public void mouseReleased(MouseEvent e) {
            if (dragging >= 0 && SwingUtilities.isLeftMouseButton(e)) {
                if (preview != null) {
                    changeLinked(preview, preview.nodes().get(dragging), dragging);
                } else {
                    interrupt();
                }
            }
        }
    };

    void paint(Graphics2D graphics, float scale) {
        List<Road> roads = roads();
        if (roads.isEmpty()) {
            return;
        }
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            List<Road> drawn = preview != null
                    ? linkedRoads(preview, preview.nodes().get(dragging), dragging) : roads;
            List<List<Road.Section>> sections = drawn.stream().map(Road::sections).toList();
            List<Area> crossings = Road.crossings(sections);
            for (int i = 0; i < sections.size(); i++) {
                for (Road.Section section : sections.get(i)) {
                    Area surface = new Area(section.inner());
                    Area crossing = new Area(section.outer());
                    crossing.intersect(crossings.get(i));
                    surface.add(crossing);
                    if (section.outer() != section.inner()) {
                        g.setColor(terrainColour(section.style().edge()));
                        g.fill(section.outer());
                    }
                    g.setColor(terrainColour(section.style().surface()));
                    g.fill(surface);
                    if (section.centre() != null) {
                        Area stripes = new Area(section.centre());
                        stripes.intersect(new Area(section.inner()));
                        stripes.subtract(crossing);
                        g.setColor(terrainColour(Road.MARKING_TERRAIN));
                        g.fill(stripes);
                    }
                }
            }
            for (Road road : drawn) {
                for (RoadDetail.Geometry detail : road.detailGeometry()) {
                    if (detail.pavement() != null) {
                        g.setColor(terrainColour(detail.surface()));
                        g.fill(detail.pavement());
                    }
                    g.setColor(terrainColour(Road.MARKING_TERRAIN));
                    g.fill(detail.markings());
                }
            }
            if (isActive()) {
                g.setStroke(new BasicStroke(1.5f / scale));
                double radius = 5 / scale;
                for (int i = 0; i < roads.size(); i++) {
                    Road road = drawn.get(i);
                    for (int j = 0; j < road.nodes().size(); j++) {
                        Node node = road.nodes().get(j);
                        Shape handle = new Ellipse2D.Double(node.x() + 0.5 - radius, node.y() + 0.5 - radius, 2 * radius, 2 * radius);
                        g.setColor(i == selected && j == point ? new Color(0xffbf47)
                                : node.junction() != null ? Color.CYAN : node.elevation() != null ? new Color(0xb9a1f0) : Color.WHITE);
                        g.fill(handle);
                        g.setColor(Color.BLACK);
                        g.draw(handle);
                    }
                }
            }
        } finally {
            g.dispose();
        }
    }

    private static Color terrainColour(Terrain terrain) {
        return switch (terrain) {
            case GRAVEL -> new Color(0x9a908d);
            case GRASS_PATH -> new Color(0xb3945c);
            case SANDSTONE -> new Color(0xdac99b);
            case ANDESITE -> new Color(0x8c8e8d);
            case DIORITE -> new Color(0xe4e3df);
            case GREY_STAINED_CLAY -> new Color(0x403a37);
            default -> new Color(0x686b70);
        };
    }

    private static final String NO_EDGE = "None";

    private static final String EDIT_ROAD = "Edit road";
    private static final String ROUNDABOUT = "Roundabout";

    private final JComboBox<Object> mode = new JComboBox<>(new Object[] {
            EDIT_ROAD, RoadDetail.Kind.CROSSWALK, RoadDetail.Kind.STOP, RoadDetail.Kind.ARROW,
            RoadDetail.Kind.PARKING, RoadDetail.Kind.ENTRANCE, ROUNDABOUT
    });
    private final JSpinner detailSize = new JSpinner();

    private final JPanel panel = new JPanel();
    private final JSpinner width = new JSpinner(new SpinnerNumberModel(5, 1, 64, 1));
    private final JComboBox<Terrain> surface = new JComboBox<>(new Terrain[] {
            Terrain.COBBLESTONE, Terrain.GRAVEL, Terrain.GRASS_PATH, Terrain.SANDSTONE, Terrain.ANDESITE, Terrain.GREY_STAINED_CLAY
    });
    private final JSpinner edgeWidth = new JSpinner(new SpinnerNumberModel(1, 1, 8, 1));
    private final JComboBox<Object> edge = new JComboBox<>(new Object[] {
            NO_EDGE, Terrain.ANDESITE, Terrain.DIORITE, Terrain.GRAVEL, Terrain.COBBLESTONE, Terrain.SANDSTONE
    });
    private final JCheckBox markings = new JCheckBox("Dashed centre line");
    private final JCheckBox smooth = new JCheckBox("Smooth roadbed");
    private final JCheckBox curved = new JCheckBox("Curved");
    private final JButton remove = new JButton("Delete");
    private final JCheckBox segmentOnly = new JCheckBox("Selected segment only");
    private final JCheckBox slopes = new JCheckBox("Blend roadside slopes");
    private final JButton elevation = new JButton("Point Y…");
    private final JButton profile = new JButton("Profile…");
    private int selected = -1, dragging = -1, point = -1;
    private Road preview;
    private boolean updating;
}
