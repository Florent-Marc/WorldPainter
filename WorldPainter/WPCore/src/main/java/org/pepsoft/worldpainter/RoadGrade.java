package org.pepsoft.worldpainter;

import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.util.ArrayList;
import java.util.List;

/** A cross-level roadbed with a smoothed elevation profile along the centreline. */
final class RoadGrade {
    RoadGrade(Dimension dimension, Path2D path) {
        List<Sample> samples = new ArrayList<>();
        double[] coords = new double[6];
        double x = 0, y = 0, distance = 0;
        for (PathIterator it = path.getPathIterator(null, 0.25); !it.isDone(); it.next()) {
            int type = it.currentSegment(coords);
            if (type == PathIterator.SEG_MOVETO) {
                samples.add(sample(dimension, coords[0], coords[1], distance));
            } else {
                double dx = coords[0] - x, dy = coords[1] - y;
                double length = Math.hypot(dx, dy);
                int divisions = (int) Math.ceil(length / 4.0);
                for (int i = 1; i <= divisions; i++) {
                    double fraction = i / (double) divisions;
                    samples.add(sample(dimension, x + dx * fraction, y + dy * fraction, distance + length * fraction));
                }
                distance += length;
            }
            x = coords[0];
            y = coords[1];
        }
        double[] heights = new double[samples.size()];
        for (int i = 0; i < heights.length; i++) {
            heights[i] = smooth(samples, i);
        }
        for (int i = 1; i < heights.length; i++) {
            if (Double.isFinite(heights[i - 1]) && Double.isFinite(heights[i])) {
                segments.add(new Segment(samples.get(i - 1), samples.get(i), heights[i - 1], heights[i]));
            }
        }
    }

    private static Sample sample(Dimension dimension, double x, double y, double distance) {
        return new Sample(x, y, distance, dimension.getHeightAt((int) Math.floor(x), (int) Math.floor(y)));
    }

    private static double smooth(List<Sample> samples, int index) {
        double centre = samples.get(index).distance;
        int first = index;
        while (first > 0 && centre - samples.get(first - 1).distance < RADIUS) {
            first--;
        }
        double sum = 0, weight = 0;
        for (int i = first; i < samples.size(); i++) {
            Sample sample = samples.get(i);
            double contribution = RADIUS - Math.abs(sample.distance - centre);
            if (contribution <= 0) {
                break;
            }
            if (sample.height != -Float.MAX_VALUE) {
                sum += sample.height * contribution;
                weight += contribution;
            }
        }
        return sum / weight;
    }

    List<Segment> segmentsNear(int x, int y, int size, double margin) {
        List<Segment> nearby = new ArrayList<>();
        for (Segment s : segments) {
            if (Math.max(s.a.x, s.b.x) + margin >= x && Math.min(s.a.x, s.b.x) - margin <= x + size
                    && Math.max(s.a.y, s.b.y) + margin >= y && Math.min(s.a.y, s.b.y) - margin <= y + size) {
                nearby.add(s);
            }
        }
        return nearby;
    }

    static float heightAt(List<Segment> segments, double x, double y, float fallback) {
        double best = Double.POSITIVE_INFINITY;
        float result = fallback;
        for (Segment s : segments) {
            double dx = s.b.x - s.a.x, dy = s.b.y - s.a.y;
            double offsetX = x - s.a.x, offsetY = y - s.a.y;
            double t = Math.max(0, Math.min(1, (offsetX * dx + offsetY * dy) / (dx * dx + dy * dy)));
            double px = offsetX - t * dx, py = offsetY - t * dy;
            double distance = px * px + py * py;
            if (distance < best) {
                best = distance;
                result = (float) (s.startHeight + t * (s.endHeight - s.startHeight));
            }
        }
        return result;
    }

    private record Sample(double x, double y, double distance, float height) {}

    record Segment(Sample a, Sample b, double startHeight, double endHeight) {}

    private final List<Segment> segments = new ArrayList<>();
    private static final double RADIUS = 16;
}
