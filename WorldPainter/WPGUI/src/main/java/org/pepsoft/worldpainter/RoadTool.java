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
        JPanel sizes = new JPanel(new BorderLayout(4, 0));
        sizes.add(new JLabel("Width"), BorderLayout.WEST);
        sizes.add(width, BorderLayout.CENTER);
        sizes.add(new JLabel("blocks"), BorderLayout.EAST);
        panel.add(sizes);
        panel.add(surface);
        panel.add(curved);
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
        curved.addActionListener(e -> updateStyle());
        view.addPropertyChangeListener("dimension", e -> select(-1));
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
            } finally {
                updating = false;
            }
        }
    }

    private Road styled(List<Node> points) {
        return new Road(points, (Integer) width.getValue(), (Terrain) surface.getSelectedItem(), curved.isSelected());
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
                g.setColor(switch (road.surface()) {
                    case GRAVEL -> new Color(0x9a908d);
                    case GRASS_PATH -> new Color(0xb3945c);
                    default -> new Color(0x686b70);
                });
                g.setStroke(road.stroke());
                g.draw(road.path());
            }
            if (isActive()) {
                g.setStroke(new BasicStroke(1.5f / scale));
                double radius = 5 / scale;
                for (int i = 0; i < roads.size(); i++) {
                    Road road = i == selected && preview != null ? preview : roads.get(i);
                    if (i == selected) {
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

    private final JPanel panel = new JPanel();
    private final JSpinner width = new JSpinner(new SpinnerNumberModel(5, 1, 64, 1));
    private final JComboBox<Terrain> surface = new JComboBox<>(new Terrain[] {Terrain.COBBLESTONE, Terrain.GRAVEL, Terrain.GRASS_PATH});
    private final JCheckBox curved = new JCheckBox("Curved");
    private final JButton remove = new JButton("Delete");
    private int selected = -1, dragging = -1;
    private Road preview;
    private boolean updating;
}
