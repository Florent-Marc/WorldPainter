package org.pepsoft.worldpainter;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.Ellipse2D;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import java.util.function.Supplier;

/** Collects waypoints and previews a network before making a single undoable edit. */
final class RoadNetworkEditor {
    record Configuration(Road.Style style, boolean slopes, RoadMotorway.Options motorway, RoadPlanner.Options routing) {}

    RoadNetworkEditor(WorldPainter view, Supplier<Configuration> configuration, Consumer<List<Road>> apply) {
        this.view = view;
        this.configuration = configuration;
        this.apply = apply;
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        JPanel actions = new JPanel(new GridLayout(2, 2, 2, 1));
        actions.add(previewButton);
        actions.add(linksButton);
        actions.add(applyButton);
        JButton clear = new JButton("Clear");
        clear.addActionListener(e -> reset());
        actions.add(clear);
        panel.add(actions);
        panel.add(editMode);
        panel.add(reuse);
        panel.add(status);
        editMode.setToolTipText("Via points follow the link from its lower waypoint number to its higher number");
        editMode.addActionListener(e -> {
            firstEndpoint = activeLink = movingPoint = -1;
            dragStart = dragAt = null;
            updateStatus();
        });
        reuse.setToolTipText("Prefer and reuse compatible surface roads already in the world");
        reuse.addActionListener(e -> {
            if (worker == null && !links.isEmpty()) {
                calculate(index -> true);
            }
        });
        previewButton.addActionListener(e -> calculate(index -> true));
        linksButton.addActionListener(e -> chooseLinks());
        applyButton.addActionListener(e -> accept());
        panel.setVisible(false);
        updateStatus();
    }

    JPanel panel() {
        return panel;
    }

    void reset() {
        if (worker != null) {
            worker.cancel(true);
            worker = null;
        }
        points.clear();
        zones.clear();
        firstEndpoint = activeLink = movingPoint = -1;
        dragStart = dragAt = null;
        clearPreview();
        editMode.setSelectedItem(Edit.POINTS);
        updateStatus();
    }

    private void clearPreview() {
        links = List.of();
        linkPaths = List.of();
        paths = List.of();
        roads = List.of();
        output = List.of();
        enabled.clear();
        activeLink = firstEndpoint = -1;
        previewConfiguration = null;
        previewDimension = null;
    }

    void press(Road.Node at, boolean left) {
        if (worker != null) {
            if (!left) {
                worker.cancel(true);
                worker = null;
                refreshPreview();
            }
            return;
        }
        double tolerance = Math.max(2, Math.min(20, Math.scalb(7.0, -view.getZoom())));
        int closest = pointNear(at, tolerance);
        switch ((Edit) editMode.getSelectedItem()) {
            case AVOID -> {
                if (left) {
                    dragStart = dragAt = at;
                    view.repaint();
                } else {
                    for (int i = zones.size() - 1; i >= 0; i--) {
                        if (zones.get(i).contains(at.x(), at.y())) {
                            zones.remove(i);
                            if (links.isEmpty()) {
                                updateStatus();
                            } else {
                                calculate(index -> true);
                            }
                            break;
                        }
                    }
                }
            }
            case ADD_LINK -> {
                if (!left) {
                    firstEndpoint = -1;
                    updateStatus();
                } else if (closest >= 0) {
                    if (firstEndpoint < 0 || firstEndpoint == closest) {
                        firstEndpoint = closest;
                        updateStatus();
                    } else {
                        addLink(firstEndpoint, closest);
                        firstEndpoint = -1;
                        updateStatus();
                    }
                }
            }
            case VIA -> {
                if (!left && activeLink >= 0) {
                    replaceVia(activeLink, List.of());
                    activeLink = -1;
                    updateStatus();
                } else if (left && activeLink < 0) {
                    activeLink = linkNear(at, tolerance);
                    updateStatus();
                } else if (left) {
                    List<Road.Node> via = new ArrayList<>(links.get(activeLink).via());
                    if (via.size() < 8 && !via.contains(at)) {
                        via.add(at);
                        replaceVia(activeLink, via);
                    }
                }
            }
            case POINTS -> {
                if (closest >= 0) {
                    if (left) {
                        movingPoint = closest;
                        dragStart = dragAt = at;
                    } else {
                        points.remove(closest);
                        clearPreview();
                        updateStatus();
                    }
                } else if (left) {
                    int link = linkNear(at, tolerance);
                    if (link >= 0 && links.get(link).available()) {
                        enabled.flip(link);
                        refreshPreview();
                    } else if (link < 0 && points.size() < MAX_POINTS) {
                        points.add(at);
                        clearPreview();
                        updateStatus();
                    }
                }
            }
        }
    }

    void drag(Road.Node at) {
        if (dragStart != null) {
            dragAt = at;
            view.repaint();
        }
    }

    void release(Road.Node at) {
        if (dragStart == null) {
            return;
        }
        Road.Node start = dragStart;
        dragStart = dragAt = null;
        if (movingPoint >= 0) {
            int moved = movingPoint;
            movingPoint = -1;
            if (!at.equals(start) && !points.contains(at)) {
                points.set(moved, at);
                if (!links.isEmpty()) {
                    calculate(i -> links.get(i).from() == moved || links.get(i).to() == moved);
                }
            }
        } else if ((editMode.getSelectedItem() == Edit.AVOID) && !at.equals(start)) {
            zones.add(zone(start, at));
            if (!links.isEmpty()) {
                calculate(index -> true);
            }
        }
        updateStatus();
    }

    private static RoadPlanner.Zone zone(Road.Node a, Road.Node b) {
        return new RoadPlanner.Zone(Math.min(a.x(), b.x()), Math.min(a.y(), b.y()),
                Math.max(a.x(), b.x()), Math.max(a.y(), b.y()));
    }

    private int pointNear(Road.Node at, double tolerance) {
        double best = tolerance * tolerance;
        int closest = -1;
        for (int i = 0; i < points.size(); i++) {
            Road.Node point = points.get(i);
            double distance = java.awt.geom.Point2D.distanceSq(point.x(), point.y(), at.x(), at.y());
            if (distance < best) {
                closest = i;
                best = distance;
            }
        }
        return closest;
    }

    private void addLink(int a, int b) {
        int from = Math.min(a, b), to = Math.max(a, b);
        for (int i = 0; i < links.size(); i++) {
            var link = links.get(i);
            if (link.from() == from && link.to() == to) {
                enabled.set(i);
                if (link.available()) {
                    refreshPreview();
                } else {
                    int index = i;
                    calculate(j -> j == index);
                }
                return;
            }
        }
        List<RoadNetworkPlanner.Link> edited = new ArrayList<>(links);
        int index = edited.size();
        edited.add(new RoadNetworkPlanner.Link(from, to, RoadNetworkPlanner.UNREACHABLE));
        links = List.copyOf(edited);
        enabled.set(index);
        calculate(i -> i == index);
    }

    private void replaceVia(int index, List<Road.Node> via) {
        List<RoadNetworkPlanner.Link> edited = new ArrayList<>(links);
        var link = links.get(index);
        edited.set(index, new RoadNetworkPlanner.Link(link.from(), link.to(), link.route(), via));
        links = List.copyOf(edited);
        calculate(i -> i == index);
    }

    private int linkNear(Road.Node point, double tolerance) {
        double best = tolerance * tolerance;
        int result = -1;
        for (int i = 0; i < linkPaths.size(); i++) {
            double distance = linkPaths.get(i).project(point.x() + 0.5, point.y() + 0.5).distanceSquared();
            if (distance < best) {
                best = distance;
                result = i;
            }
        }
        return result;
    }

    private void calculate(IntPredicate recalculate) {
        if (points.size() < 2 || worker != null || view.getDimension() == null) {
            return;
        }
        Dimension dimension = view.getDimension();
        long revision = dimension.getChangeNo();
        Dimension snapshot = dimension.getSnapshot();
        dimension.armSavePoint();
        List<Road.Node> anchors = List.copyOf(points);
        Configuration settings = configuration.get();
        List<Road> original = dimension.getAttribute(Road.ROADS);
        boolean preferExisting = reuse.isSelected();
        RoadPlanner.Guidance guidance = new RoadPlanner.Guidance(zones, preferExisting
                ? RoadNetworkPlanner.reusableRoads(original, settings.style(), settings.motorway()) : List.of());
        BitSet dirty = new BitSet();
        List<RoadNetworkPlanner.Link> pending = new ArrayList<>(links);
        for (int i = 0; i < pending.size(); i++) {
            if (recalculate.test(i)) {
                dirty.set(i);
                var link = pending.get(i);
                pending.set(i, new RoadNetworkPlanner.Link(link.from(), link.to(), RoadNetworkPlanner.UNREACHABLE, link.via()));
            }
        }
        boolean initial = pending.isEmpty();
        links = List.copyOf(pending);
        previewDimension = dimension;
        previewRevision = revision;
        previewConfiguration = settings;
        existing = original;
        reuseInPreview = preferExisting;
        rebuildPaths();
        refreshPreview();
        worker = new SwingWorker<>() {
            @Override protected List<RoadNetworkPlanner.Link> doInBackground() {
                if (initial) {
                    return RoadNetworkPlanner.plan(snapshot, anchors, settings.routing(), guidance, this::isCancelled, count -> publish(count));
                }
                List<RoadNetworkPlanner.Link> updated = new ArrayList<>(pending);
                int done = 0;
                for (int i = dirty.nextSetBit(0); i >= 0; i = dirty.nextSetBit(i + 1)) {
                    updated.set(i, RoadNetworkPlanner.recalculate(snapshot, anchors, pending.get(i),
                            settings.routing(), guidance, this::isCancelled));
                    publish(++done);
                }
                return List.copyOf(updated);
            }

            @Override protected void process(List<Integer> chunks) {
                if (worker == this) {
                    status.setText(chunks.get(chunks.size() - 1) + " routes checked");
                }
            }

            @Override protected void done() {
                if (worker != this) {
                    return;
                }
                worker = null;
                if (view.getDimension() != dimension || dimension.getChangeNo() != revision) {
                    clearPreview();
                    updateStatus();
                    status.setText("Terrain changed. Preview again.");
                    return;
                }
                try {
                    links = get();
                    if (initial) {
                        enabled.set(0, links.size());
                    }
                    rebuildPaths();
                    refreshPreview();
                } catch (CancellationException ignored) {
                    updateStatus();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    updateStatus();
                } catch (ExecutionException e) {
                    org.slf4j.LoggerFactory.getLogger(RoadNetworkEditor.class).error("Road network search failed", e.getCause());
                    updateStatus();
                    status.setText("Network search failed");
                }
            }
        };
        updateStatus();
        worker.execute();
    }

    private java.awt.geom.Path2D linkPath(RoadNetworkPlanner.Link link) {
        if (link.available()) {
            return RoadNetworkPlanner.road(link, previewConfiguration.style(), false, previewConfiguration.motorway()).path();
        }
        var path = new java.awt.geom.Path2D.Double();
        Road.Node from = points.get(link.from()), to = points.get(link.to());
        path.moveTo(from.x() + 0.5, from.y() + 0.5);
        for (Road.Node via : link.via()) {
            path.lineTo(via.x() + 0.5, via.y() + 0.5);
        }
        path.lineTo(to.x() + 0.5, to.y() + 0.5);
        return path;
    }

    private void rebuildPaths() {
        paths = links.stream().map(this::linkPath).toList();
        linkPaths = paths.stream().map(RoadDetail.Alignment::new).toList();
    }

    private void chooseLinks() {
        if (links.isEmpty()) {
            return;
        }
        JPanel choices = new JPanel();
        choices.setLayout(new BoxLayout(choices, BoxLayout.Y_AXIS));
        List<JCheckBox> boxes = new ArrayList<>();
        for (int i = 0; i < links.size(); i++) {
            RoadNetworkPlanner.Link link = links.get(i);
            JCheckBox box = new JCheckBox("Point " + (link.from() + 1) + " to " + (link.to() + 1), enabled.get(i));
            box.setEnabled(link.available());
            if (!link.available()) {
                box.setText(box.getText() + " (unreachable)");
            }
            boxes.add(box);
            choices.add(box);
        }
        JScrollPane scroll = new JScrollPane(choices);
        scroll.setPreferredSize(new java.awt.Dimension(240, Math.min(260, choices.getPreferredSize().height + 8)));
        if (JOptionPane.showConfirmDialog(panel, scroll, "Network links", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            for (int i = 0; i < boxes.size(); i++) {
                if (boxes.get(i).isEnabled()) {
                    enabled.set(i, boxes.get(i).isSelected());
                }
            }
            refreshPreview();
        }
    }

    private List<RoadNetworkPlanner.Link> chosenLinks() {
        return enabled.stream().mapToObj(links::get).filter(RoadNetworkPlanner.Link::available).toList();
    }

    private void refreshPreview() {
        if (previewConfiguration != null) {
            output = RoadNetworkPlanner.assemble(chosenLinks(), previewConfiguration.style(), previewConfiguration.slopes(),
                    previewConfiguration.motorway(), existing, reuseInPreview);
            roads = output.subList(existing.size(), output.size());
        }
        updateStatus();
    }

    private void accept() {
        if (chosenLinks().isEmpty()) {
            return;
        }
        if (view.getDimension() != previewDimension || previewDimension.getChangeNo() != previewRevision) {
            clearPreview();
            updateStatus();
            status.setText("Terrain changed. Preview again.");
        } else {
            apply.accept(output);
        }
    }

    private void updateStatus() {
        previewButton.setEnabled(worker == null && points.size() >= 2);
        linksButton.setEnabled(worker == null && !links.isEmpty());
        applyButton.setEnabled(worker == null && !chosenLinks().isEmpty());
        editMode.setEnabled(worker == null);
        reuse.setEnabled(worker == null);
        if (worker != null) {
            status.setText("Searching…");
        } else if (editMode.getSelectedItem() == Edit.ADD_LINK) {
            status.setText(firstEndpoint < 0 ? "Click the first waypoint" : "Click the second waypoint");
        } else if (editMode.getSelectedItem() == Edit.VIA) {
            status.setText(activeLink < 0 ? "Click a link" : "Click via points in order");
        } else if (editMode.getSelectedItem() == Edit.AVOID) {
            status.setText("Drag an area · right-click to remove");
        } else if (previewDimension != null) {
            List<RoadNetworkPlanner.Link> selected = chosenLinks();
            int groups = RoadNetworkPlanner.groups(points.size(), selected);
            long blocked = links.stream().filter(link -> !link.available()).count();
            status.setText(links.isEmpty() ? "No reachable links" : selected.size() + " links · " + groups + " groups"
                    + (blocked > 0 ? " · " + blocked + " blocked" : ""));
        } else if (points.isEmpty()) {
            status.setText("Click to place points");
        } else if (points.size() == MAX_POINTS) {
            status.setText(MAX_POINTS + " points · limit");
        } else {
            status.setText(points.size() + " points");
        }
        view.repaint();
    }

    void paint(Graphics2D graphics, float scale) {
        if (!hasPreview()) {
            return;
        }
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setStroke(new BasicStroke(1 / scale));
            for (RoadPlanner.Zone zone : zones) {
                paintZone(g, zone);
            }
            if (dragStart != null && movingPoint < 0 && editMode.getSelectedItem() == Edit.AVOID) {
                paintZone(g, zone(dragStart, dragAt));
            }
            g.setStroke(new BasicStroke(1.5f / scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                    10, new float[] {3 / scale, 4 / scale}, 0));
            for (int i = 0; i < paths.size(); i++) {
                boolean available = links.get(i).available();
                if (i == activeLink || !enabled.get(i) || !available) {
                    g.setColor(available ? new Color(0xebbc75) : new Color(0xf17c78));
                    g.draw(paths.get(i));
                }
            }
            if (activeLink >= 0 && activeLink < links.size()) {
                g.setColor(new Color(0xffc073));
                double viaRadius = 4 / scale;
                for (Road.Node via : links.get(activeLink).via()) {
                    g.fill(new Ellipse2D.Double(via.x() + 0.5 - viaRadius, via.y() + 0.5 - viaRadius,
                            2 * viaRadius, 2 * viaRadius));
                }
            }
            g.setStroke(new BasicStroke(1.5f / scale));
            for (Road road : roads) {
                g.setColor(new Color(0x756de4bf, true));
                road.sections().forEach(section -> g.fill(section.outer()));
                g.setColor(new Color(0x2fe9b6));
                g.draw(road.path());
            }
            g.setFont(g.getFont().deriveFont(Font.BOLD, 11 / scale));
            double radius = 7 / scale;
            for (int i = 0; i < points.size(); i++) {
                Road.Node point = movingPoint == i && dragAt != null ? dragAt : points.get(i);
                double x = point.x() + 0.5, y = point.y() + 0.5;
                g.setColor(firstEndpoint == i ? new Color(0xffc073) : new Color(0x49f0bc));
                g.fill(new Ellipse2D.Double(x - radius, y - radius, 2 * radius, 2 * radius));
                g.setColor(Color.BLACK);
                String label = Integer.toString(i + 1);
                g.drawString(label, (float) (x - g.getFontMetrics().stringWidth(label) / 2.0), (float) (y + 3.5 / scale));
            }
        } finally {
            g.dispose();
        }
    }

    boolean hasPreview() {
        return panel.isVisible() && (!points.isEmpty() || !zones.isEmpty() || dragStart != null);
    }

    private static void paintZone(Graphics2D g, RoadPlanner.Zone zone) {
        var shape = new java.awt.geom.Rectangle2D.Double(zone.minX(), zone.minY(),
                (double) zone.maxX() - zone.minX() + 1, (double) zone.maxY() - zone.minY() + 1);
        g.setColor(new Color(0x60ed6070, true));
        g.fill(shape);
        g.setColor(new Color(0xff8490));
        g.draw(shape);
    }

    private enum Edit {
        POINTS("Points and links"), ADD_LINK("Add link"), VIA("Via points"), AVOID("Avoid area");

        Edit(String label) { this.label = label; }
        @Override public String toString() { return label; }
        private final String label;
    }

    private final WorldPainter view;
    private final Supplier<Configuration> configuration;
    private final Consumer<List<Road>> apply;
    private final JPanel panel = new JPanel();
    private final JButton previewButton = new JButton("Preview");
    private final JButton linksButton = new JButton("Links…");
    private final JButton applyButton = new JButton("Apply");
    private final JLabel status = new JLabel();
    private final JComboBox<Edit> editMode = new JComboBox<>(Edit.values());
    private final JCheckBox reuse = new JCheckBox("Reuse existing roads");
    private final List<RoadPlanner.Zone> zones = new ArrayList<>();
    private int movingPoint = -1, firstEndpoint = -1, activeLink = -1;
    private Road.Node dragStart, dragAt;
    private final List<Road.Node> points = new ArrayList<>();
    private final BitSet enabled = new BitSet();
    private List<RoadNetworkPlanner.Link> links = List.of();
    private List<RoadDetail.Alignment> linkPaths = List.of();
    private List<java.awt.geom.Path2D> paths = List.of();
    private List<Road> existing = List.of(), output = List.of();
    private boolean reuseInPreview;
    private List<Road> roads = List.of();
    private SwingWorker<List<RoadNetworkPlanner.Link>, Integer> worker;
    private Configuration previewConfiguration;
    private Dimension previewDimension;
    private long previewRevision;
    private static final int MAX_POINTS = 16;
}
