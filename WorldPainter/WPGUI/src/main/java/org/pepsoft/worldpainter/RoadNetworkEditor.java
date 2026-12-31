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
        panel.add(status);
        previewButton.addActionListener(e -> calculate());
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
        clearPreview();
        updateStatus();
    }

    private void clearPreview() {
        links = List.of();
        linkPaths = List.of();
        roads = List.of();
        enabled.clear();
        previewDimension = null;
    }

    void click(Road.Node at, boolean left) {
        if (worker != null) {
            if (!left) {
                worker.cancel(true);
                worker = null;
                updateStatus();
            }
            return;
        }
        double tolerance = Math.max(2, Math.min(20, Math.scalb(7.0, -view.getZoom())));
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
        if (closest >= 0) {
            if (!left) {
                points.remove(closest);
                clearPreview();
                updateStatus();
            }
            return;
        }
        if (left && !links.isEmpty()) {
            int link = linkNear(at, tolerance);
            if (link >= 0) {
                enabled.flip(link);
                refreshPreview();
                return;
            }
        }
        if (left && points.size() < MAX_POINTS) {
            points.add(at);
            clearPreview();
            updateStatus();
        }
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

    private void calculate() {
        if (points.size() < 2 || worker != null || view.getDimension() == null) {
            return;
        }
        clearPreview();
        Dimension dimension = view.getDimension();
        long revision = dimension.getChangeNo();
        Dimension snapshot = dimension.getSnapshot();
        dimension.armSavePoint();
        List<Road.Node> anchors = List.copyOf(points);
        Configuration settings = configuration.get();
        worker = new SwingWorker<>() {
            @Override protected List<RoadNetworkPlanner.Link> doInBackground() {
                return RoadNetworkPlanner.plan(snapshot, anchors, settings.routing(), this::isCancelled, count -> publish(count));
            }

            @Override protected void process(List<Integer> chunks) {
                if (worker == this) {
                    status.setText("Routes checked: " + chunks.get(chunks.size() - 1));
                }
            }

            @Override protected void done() {
                if (worker != this) {
                    return;
                }
                worker = null;
                if (view.getDimension() != dimension || dimension.getChangeNo() != revision) {
                    updateStatus();
                    return;
                }
                try {
                    links = get();
                    linkPaths = links.stream().map(link ->
                            new RoadDetail.Alignment(previewRoad(link, settings).path())).toList();
                    previewDimension = dimension;
                    previewRevision = revision;
                    previewConfiguration = settings;
                    enabled.set(0, links.size());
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
            boxes.add(box);
            choices.add(box);
        }
        JScrollPane scroll = new JScrollPane(choices);
        scroll.setPreferredSize(new java.awt.Dimension(240, Math.min(260, choices.getPreferredSize().height + 8)));
        if (JOptionPane.showConfirmDialog(panel, scroll, "Network links", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            for (int i = 0; i < boxes.size(); i++) {
                enabled.set(i, boxes.get(i).isSelected());
            }
            refreshPreview();
        }
    }

    private static Road previewRoad(RoadNetworkPlanner.Link link, Configuration settings) {
        return RoadNetworkPlanner.road(link, settings.style(), settings.slopes(), settings.motorway());
    }

    private List<RoadNetworkPlanner.Link> chosenLinks() {
        return enabled.stream().mapToObj(links::get).toList();
    }

    private void refreshPreview() {
        if (previewConfiguration != null) {
            roads = RoadNetworkPlanner.assemble(chosenLinks(), previewConfiguration.style(), previewConfiguration.slopes(),
                    previewConfiguration.motorway());
        }
        updateStatus();
    }

    private void accept() {
        if (roads.isEmpty()) {
            return;
        }
        if (view.getDimension() != previewDimension || previewDimension.getChangeNo() != previewRevision) {
            clearPreview();
            updateStatus();
            status.setText("Terrain changed. Preview again.");
        } else {
            apply.accept(roads);
        }
    }

    private void updateStatus() {
        previewButton.setEnabled(worker == null && points.size() >= 2);
        linksButton.setEnabled(worker == null && !links.isEmpty());
        applyButton.setEnabled(worker == null && !roads.isEmpty());
        if (worker != null) {
            status.setText("Searching…");
        } else if (previewDimension != null) {
            int groups = RoadNetworkPlanner.groups(points.size(), chosenLinks());
            status.setText(links.isEmpty() ? "No reachable links" : enabled.cardinality() + " links · " + groups + " groups");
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
        if (!panel.isVisible() || points.isEmpty()) {
            return;
        }
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setStroke(new BasicStroke(1.5f / scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                    10, new float[] {3 / scale, 4 / scale}, 0));
            g.setColor(new Color(0xebbc75));
            for (int i = 0; i < linkPaths.size(); i++) {
                if (!enabled.get(i)) {
                    g.draw(previewRoad(links.get(i), previewConfiguration).path());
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
                Road.Node point = points.get(i);
                double x = point.x() + 0.5, y = point.y() + 0.5;
                g.setColor(new Color(0x49f0bc));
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
        return panel.isVisible() && !points.isEmpty();
    }

    private final WorldPainter view;
    private final Supplier<Configuration> configuration;
    private final Consumer<List<Road>> apply;
    private final JPanel panel = new JPanel();
    private final JButton previewButton = new JButton("Preview");
    private final JButton linksButton = new JButton("Links…");
    private final JButton applyButton = new JButton("Apply");
    private final JLabel status = new JLabel();
    private final List<Road.Node> points = new ArrayList<>();
    private final BitSet enabled = new BitSet();
    private List<RoadNetworkPlanner.Link> links = List.of();
    private List<RoadDetail.Alignment> linkPaths = List.of();
    private List<Road> roads = List.of();
    private SwingWorker<List<RoadNetworkPlanner.Link>, Integer> worker;
    private Configuration previewConfiguration;
    private Dimension previewDimension;
    private long previewRevision;
    private static final int MAX_POINTS = 16;
}
