package org.pepsoft.worldpainter;

import javax.swing.JPanel;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.util.List;
import java.util.Locale;
import java.util.function.ToDoubleFunction;
import java.util.stream.DoubleStream;

/** Terrain and proposed road elevation against distance along the centreline. */
final class RoadProfile extends JPanel {
    RoadProfile() {
        setPreferredSize(new Dimension(560, 240));
    }

    void update(List<RoadGrade.Vertex> vertices, boolean graded, RoadTunnel.Options tunnel, boolean bridge,
                int gradeLimit) {
        this.vertices = vertices;
        this.graded = graded;
        this.tunnel = tunnel;
        this.bridge = bridge;
        this.gradeLimit = gradeLimit;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            double[] range = vertices.stream().flatMapToDouble(vertex -> tunnel != null
                            ? DoubleStream.of(vertex.terrain(), vertex.road(), vertex.road() + tunnel.roofOffset())
                            : graded ? DoubleStream.of(vertex.terrain(), vertex.road()) : DoubleStream.of(vertex.terrain()))
                    .filter(Double::isFinite).toArray();
            if (range.length == 0) {
                g.drawString("No terrain along this route", 20, 32);
                return;
            }
            double min = DoubleStream.of(range).min().orElseThrow(), max = DoubleStream.of(range).max().orElseThrow();
            double distance = vertices.get(vertices.size() - 1).distance();
            int left = 55, top = 40, width = getWidth() - left - 25, height = getHeight() - top - 35;
            g.setColor(getForeground());
            g.drawString("Terrain", left, 20);
            if (graded) {
                g.setColor(ROAD_COLOUR);
                g.drawString(bridge ? "Deck" : "Roadbed", left + 75, 20);
            }
            if (tunnel != null) {
                g.setColor(ROOF_COLOUR);
                g.drawString("Tunnel roof", left + 150, 20);
                g.setColor(LOW_COVER_COLOUR);
                g.drawString("Thin or missing cover", left + 245, 20);
            }
            if (bridge) {
                g.setColor(LOW_COVER_COLOUR);
                g.drawString("Ground reaches deck", left + 160, 20);
            }
            g.setColor(getForeground());
            g.drawString(String.format(Locale.ROOT, "%.1f", max), 6, top + 5);
            g.drawString(String.format(Locale.ROOT, "%.1f", min), 6, top + height);
            g.drawLine(left, top, left, top + height);
            g.drawLine(left, top + height, left + width, top + height);
            g.drawString(String.format(Locale.ROOT, "Distance (blocks) · %.0f total   ·   Red above %d%%", distance, gradeLimit), left, top + height + 24);
            g.setStroke(new BasicStroke(2));
            draw(g, RoadGrade.Vertex::terrain, left, top, width, height, distance, min, max);
            if (graded) {
                g.setColor(ROAD_COLOUR);
                draw(g, RoadGrade.Vertex::road, left, top, width, height, distance, min, max);
            }
            if (tunnel != null) {
                g.setColor(ROOF_COLOUR);
                draw(g, vertex -> vertex.road() + tunnel.roofOffset(), left, top, width, height, distance, min, max);
                g.setColor(LOW_COVER_COLOUR);
                for (RoadGrade.Vertex vertex : vertices) {
                    double roof = vertex.road() + tunnel.roofOffset();
                    if (Double.isFinite(roof) && (!Double.isFinite(vertex.terrain()) || vertex.terrain() < roof + 1)) {
                        int x = left + (int) Math.round(vertex.distance() / Math.max(1, distance) * width);
                        int y = top + (int) Math.round((max == min ? 0.5 : (max - roof) / (max - min)) * height);
                        g.fillOval(x - 2, y - 2, 5, 5);
                    }
                }
            }
            for (int i = 1; i < vertices.size(); i++) {
                RoadGrade.Vertex v = vertices.get(i), previous = vertices.get(i - 1);
                double elevation = graded ? v.road() : v.terrain();
                if (v.gradeFrom(previous, graded) > gradeLimit) {
                    g.setColor(STEEP_COLOUR);
                    int x1 = chartX(previous.distance(), distance, left, width);
                    int y1 = chartY(graded ? previous.road() : previous.terrain(), min, max, top, height);
                    g.drawLine(x1, y1, chartX(v.distance(), distance, left, width),
                            chartY(elevation, min, max, top, height));
                } else if (bridge && v.terrain() >= v.road()) {
                    g.setColor(LOW_COVER_COLOUR);
                    int x = chartX(v.distance(), distance, left, width);
                    int y = chartY(elevation, min, max, top, height);
                    g.fillOval(x - 2, y - 2, 5, 5);
                }
            }
        } finally {
            g.dispose();
        }
    }

    private void draw(Graphics2D g, ToDoubleFunction<RoadGrade.Vertex> value, int left, int top,
                      int width, int height, double distance, double min, double max) {
        Path2D line = new Path2D.Double();
        boolean gap = true;
        for (RoadGrade.Vertex vertex : vertices) {
            double elevation = value.applyAsDouble(vertex);
            if (!Double.isFinite(elevation)) {
                gap = true;
                continue;
            }
            double x = left + vertex.distance() / Math.max(1, distance) * width;
            double y = top + (max == min ? 0.5 : (max - elevation) / (max - min)) * height;
            if (gap) {
                line.moveTo(x, y);
                gap = false;
            } else {
                line.lineTo(x, y);
            }
        }
        g.draw(line);
    }

    private static int chartX(double station, double distance, int left, int width) {
        return left + (int) Math.round(station / Math.max(1, distance) * width);
    }

    private static int chartY(double elevation, double min, double max, int top, int height) {
        return top + (int) Math.round((max == min ? 0.5 : (max - elevation) / (max - min)) * height);
    }

    private List<RoadGrade.Vertex> vertices = List.of();
    private boolean graded, bridge;
    private int gradeLimit;
    private RoadTunnel.Options tunnel;
    static final Color STEEP_COLOUR = new Color(0xe13f2a);
    private static final Color ROOF_COLOUR = new Color(0x825bb1);
    private static final Color LOW_COVER_COLOUR = new Color(0xbe3c29);
    private static final Color ROAD_COLOUR = new Color(0x287baa);
}
