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
    RoadProfile(List<RoadGrade.Vertex> vertices, boolean graded) {
        this.vertices = vertices;
        this.graded = graded;
        setPreferredSize(new Dimension(560, 240));
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            double[] range = vertices.stream().flatMapToDouble(vertex -> graded
                            ? DoubleStream.of(vertex.terrain(), vertex.road()) : DoubleStream.of(vertex.terrain()))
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
                g.drawString("Roadbed", left + 75, 20);
            }
            g.setColor(getForeground());
            g.drawString(String.format(Locale.ROOT, "%.1f", max), 6, top + 5);
            g.drawString(String.format(Locale.ROOT, "%.1f", min), 6, top + height);
            g.drawLine(left, top, left, top + height);
            g.drawLine(left, top + height, left + width, top + height);
            g.drawString(String.format(Locale.ROOT, "Distance (blocks) · %.0f total", distance), left, top + height + 24);
            g.setStroke(new BasicStroke(2));
            draw(g, RoadGrade.Vertex::terrain, left, top, width, height, distance, min, max);
            if (graded) {
                g.setColor(ROAD_COLOUR);
                draw(g, RoadGrade.Vertex::road, left, top, width, height, distance, min, max);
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

    private final List<RoadGrade.Vertex> vertices;
    private final boolean graded;
    private static final Color ROAD_COLOUR = new Color(0x287baa);
}
