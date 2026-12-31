package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.Road.Node;
import org.pepsoft.worldpainter.operations.AbstractOperation;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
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
        panel.add(setting("Width", width));
        panel.add(setting("Surface", surface));
        panel.add(setting("Edge", edge));
        panel.add(curved);
        panel.add(markings);
        panel.add(smooth);
        markings.setToolTipText("Add a dashed centre line");
        smooth.setToolTipText("Smooth the roadbed along the route when exporting");
        JPanel actions = new JPanel(new GridLayout(1, 2, 2, 0));
        JButton start = new JButton("New");
        start.setToolTipText("Finish this road and start another");
        start.addActionListener(e -> select(-1));
        actions.add(start);
        remove.addActionListener(e -> {
            if (selected >= 0) {
                replace(null);
            }
        });
        actions.add(remove);
        panel.add(actions);
        panel.add(new JLabel("<html>Click to add points.<br>Drag to move.<br>Right-click to remove.<br>Shift-click to add nearby.</html>"));
        curved.setToolTipText("Smooth bends through three or more points");
        width.addChangeListener(e -> updateStyle());
        surface.addActionListener(e -> updateStyle());
        edge.addActionListener(e -> updateStyle());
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
        select(selected);
    }

    private List<Road> roads() {
        return getDimension() == null ? List.of() : getDimension().getAttribute(ROADS);
    }

    private void select(int index) {
        interrupt();
        List<Road> roads = roads();
        selected = index >= 0 && index < roads.size() ? index : -1;
        remove.setEnabled(selected >= 0);
        if (selected >= 0) {
            Road road = roads.get(selected);
            updating = true;
            try {
                width.setValue(road.width());
                surface.setSelectedItem(road.surface());
                curved.setSelected(road.curved());
                edge.setSelectedItem(road.edge() != null ? road.edge() : NO_EDGE);
                markings.setSelected(road.markings());
                smooth.setSelected(road.smooth());
            } finally {
                updating = false;
            }
        }
    }

    private Road styled(List<Node> points) {
        return new Road(points, (Integer) width.getValue(), (Terrain) surface.getSelectedItem(), curved.isSelected(), edge.getSelectedItem() instanceof Terrain terrain ? terrain : null,
                markings.isSelected(), smooth.isSelected());
    }

    private void updateStyle() {
        if (!updating && selected >= 0 && selected < roads().size()) {
            replace(styled(roads().get(selected).nodes()));
        }
    }

    private void replace(Road road) {
        Dimension dimension = getDimension();
        if (dimension == null) {
            return;
        }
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
        if (!edited.equals(roads())) {
            dimension.armSavePoint();
            dimension.setAttribute(ROADS, List.copyOf(edited), true);
            dimension.armSavePoint();
        }
        select(index);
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
                    select(roadIndex);
                    if (left) {
                        dragging = nodeIndex;
                    } else {
                        List<Node> points = new ArrayList<>(roads.get(selected).nodes());
                        points.remove(nodeIndex);
                        replace(points.isEmpty() ? null : styled(points));
                    }
                    return;
                }
            }
            if (left) {
                List<Node> points = selected < 0 ? new ArrayList<>() : new ArrayList<>(roads.get(selected).nodes());
                Node node = position(e);
                if (points.isEmpty() || !points.get(points.size() - 1).equals(node)) {
                    points.add(node);
                    replace(styled(points));
                }
            }
        }

        @Override public void mouseDragged(MouseEvent e) {
            if (dragging >= 0) {
                List<Node> points = new ArrayList<>(roads().get(selected).nodes());
                points.set(dragging, position(e));
                preview = styled(points);
                getView().repaint();
            }
        }

        @Override public void mouseReleased(MouseEvent e) {
            if (dragging >= 0 && SwingUtilities.isLeftMouseButton(e)) {
                if (preview != null) {
                    replace(preview);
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
            for (int i = 0; i < roads.size(); i++) {
                Road road = i == selected && preview != null ? preview : roads.get(i);
                Road.Footprint footprint = road.footprint();
                if (footprint.outer() != footprint.inner()) {
                    g.setColor(terrainColour(road.edge()));
                    g.fill(footprint.outer());
                }
                g.setColor(terrainColour(road.surface()));
                g.fill(footprint.inner());
                if (footprint.centre() != null) {
                    Graphics2D markingGraphics = (Graphics2D) g.create();
                    try {
                        markingGraphics.clip(footprint.inner());
                        markingGraphics.setColor(terrainColour(Road.MARKING_TERRAIN));
                        markingGraphics.fill(footprint.centre());
                    } finally {
                        markingGraphics.dispose();
                    }
                }
            }
            if (isActive()) {
                g.setStroke(new BasicStroke(1.5f / scale));
                double radius = 5 / scale;
                for (int i = 0; i < roads.size(); i++) {
                    Road road = i == selected && preview != null ? preview : roads.get(i);
                    if (i == selected && !road.markings()) {
                        g.setColor(new Color(0xffbf47));
                        g.draw(road.path());
                    }
                    for (Node node : road.nodes()) {
                        Shape handle = new Ellipse2D.Double(node.x() + 0.5 - radius, node.y() + 0.5 - radius, 2 * radius, 2 * radius);
                        g.setColor(i == selected ? new Color(0xffbf47) : Color.WHITE);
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

    private final JPanel panel = new JPanel();
    private final JSpinner width = new JSpinner(new SpinnerNumberModel(5, 1, 64, 1));
    private final JComboBox<Terrain> surface = new JComboBox<>(new Terrain[] {
            Terrain.COBBLESTONE, Terrain.GRAVEL, Terrain.GRASS_PATH, Terrain.SANDSTONE, Terrain.ANDESITE, Terrain.GREY_STAINED_CLAY
    });
    private final JComboBox<Object> edge = new JComboBox<>(new Object[] {
            NO_EDGE, Terrain.ANDESITE, Terrain.DIORITE, Terrain.GRAVEL, Terrain.COBBLESTONE, Terrain.SANDSTONE
    });
    private final JCheckBox markings = new JCheckBox("Dashed centre line");
    private final JCheckBox smooth = new JCheckBox("Smooth roadbed");
    private final JCheckBox curved = new JCheckBox("Curved");
    private final JButton remove = new JButton("Delete");
    private int selected = -1, dragging = -1;
    private Road preview;
    private boolean updating;
}
