package org.pepsoft.worldpainter;

import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.util.ArrayList;
import java.util.List;

/** A cross-level roadbed with a smoothed elevation profile along the centreline. */
public final class RoadGrade {
    public RoadGrade(Dimension dimension, Road road) {
        List<Sample> samples = new ArrayList<>();
        int[] anchors = new int[road.segmentCount() + 1];
        Road.Node start = road.nodes().get(0);
        samples.add(sample(dimension, start.x() + 0.5, start.y() + 0.5, 0));
        for (int i = 1; i < anchors.length; i++) {
            appendSamples(dimension, road.path(i - 1, i), samples);
            anchors[i] = samples.size() - 1;
        }
        double[] heights = new double[samples.size()];
        for (int i = 0; i < heights.length; i++) {
            heights[i] = smooth(samples, i);
        }
        int previous = -1;
        for (int i = 0; i < anchors.length; i++) {
            Road.Node node = road.nodeAt(i);
            int index = anchors[i];
            boolean portal = road.tunnel() != null && (i == 0 || i == anchors.length - 1);
            double target = node.elevation() != null ? node.elevation()
                    : (portal || node.junction() != null) && samples.get(index).height != -Float.MAX_VALUE
                    ? samples.get(index).height : Double.NaN;
            if (!Double.isFinite(target)) {
                continue;
            }
            int min = dimension.getMinHeight(), max = dimension.getMaxHeight() - 1;
            if (road.tunnel() != null) {
                min++;
                max -= road.tunnel().roofOffset();
            }
            target = Math.max(min, Math.min(max, target));
            if (previous < 0 && index > 0) {
                interpolate(samples, heights, 0, index, heights[0], target);
            } else if (previous >= 0 && index > previous) {
                interpolate(samples, heights, previous, index, heights[previous], target);
            }
            heights[index] = target;
            previous = index;
        }
        if (previous >= 0 && previous < heights.length - 1) {
            interpolate(samples, heights, previous, heights.length - 1, heights[previous], heights[heights.length - 1]);
        }
        if (road.loop() && anchors.length > 1) {
            double startHeight = heights[0], endHeight = heights[heights.length - 1];
            if (Double.isFinite(startHeight) && Double.isFinite(endHeight)) {
                heights[0] = heights[heights.length - 1] = (startHeight + endHeight) / 2;
            }
        }
        for (int i = 0; i < heights.length; i++) {
            Sample sample = samples.get(i);
            vertices.add(new Vertex(sample.x, sample.y, sample.distance, sample.height == -Float.MAX_VALUE ? Double.NaN : sample.height, heights[i]));
        }
        for (int i = 1; i < heights.length; i++) {
            if (Double.isFinite(heights[i - 1]) && Double.isFinite(heights[i])) {
                segments.add(new Segment(samples.get(i - 1), samples.get(i), heights[i - 1], heights[i]));
            }
        }
    }

    private static void appendSamples(Dimension dimension, Path2D path, List<Sample> samples) {
        double[] coords = new double[6];
        Sample last = samples.get(samples.size() - 1);
        double x = last.x, y = last.y, distance = last.distance;
        for (PathIterator it = path.getPathIterator(null, 0.25); !it.isDone(); it.next()) {
            if (it.currentSegment(coords) == PathIterator.SEG_LINETO) {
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
    }

    private static void interpolate(List<Sample> samples, double[] heights, int first, int last, double from, double to) {
        if (!Double.isFinite(from) || !Double.isFinite(to)) {
            return;
        }
        double start = samples.get(first).distance;
        double length = samples.get(last).distance - start;
        for (int i = first; i <= last; i++) {
            heights[i] = from + (to - from) * (samples.get(i).distance - start) / length;
        }
    }

    public List<Vertex> vertices() {
        return List.copyOf(vertices);
    }

    public record Vertex(double x, double y, double distance, double terrain, double road) {
        public double gradeFrom(Vertex previous, boolean graded) {
            double length = distance - previous.distance;
            double rise = graded ? road - previous.road : terrain - previous.terrain;
            return length > 0 ? 100 * Math.abs(rise) / length : Double.NaN;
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

    Projection project(double x, double y) {
        return project(segments, x, y);
    }

    static Projection project(List<Segment> segments, double x, double y) {
        double best = Double.POSITIVE_INFINITY;
        double height = 0, station = 0;
        for (Segment s : segments) {
            double dx = s.b.x - s.a.x, dy = s.b.y - s.a.y;
            double offsetX = x - s.a.x, offsetY = y - s.a.y;
            double t = Math.max(0, Math.min(1, (offsetX * dx + offsetY * dy) / (dx * dx + dy * dy)));
            double px = offsetX - t * dx, py = offsetY - t * dy;
            double distance = px * px + py * py;
            if (distance < best) {
                best = distance;
                height = s.startHeight + t * (s.endHeight - s.startHeight);
                station = s.a.distance + t * (s.b.distance - s.a.distance);
            }
        }
        return Double.isFinite(best) ? new Projection(Math.sqrt(best), height, station) : null;
    }

    record Projection(double distance, double height, double station) {}

    private record Sample(double x, double y, double distance, float height) {}

    record Segment(Sample a, Sample b, double startHeight, double endHeight) {}

    private final List<Vertex> vertices = new ArrayList<>();
    private final List<Segment> segments = new ArrayList<>();
    private static final double RADIUS = 16;
}
