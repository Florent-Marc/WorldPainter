package org.pepsoft.worldpainter;

import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/** A marking or paved area attached by distance fraction to a road segment. */
public record RoadDetail(Kind kind, double fraction, int side, int size) implements Serializable {
    public RoadDetail {
        int maxSize = kind == Kind.CROSSWALK || kind == Kind.STOP || kind == Kind.YIELD ? 64 : 16;
        if (kind == null || !Double.isFinite(fraction) || fraction < 0 || fraction > 1
                || Math.abs(side) != 1 || size < 1 || size > maxSize) {
            throw new IllegalArgumentException("Invalid road detail");
        }
    }

    public enum Kind {
        CROSSWALK("Pedestrian crossing"), STOP("Stop line"), ARROW("Direction arrow"),
        PARKING("Parking bays"), ENTRANCE("Driveway"),
        YIELD("Yield line"), TURN_LEFT("Left-turn arrow"), TURN_RIGHT("Right-turn arrow");

        Kind(String label) {
            this.label = label;
        }

        @Override public String toString() { return label; }

        private final String label;
    }

    public RoadDetail at(double fraction) {
        return new RoadDetail(kind, fraction, side, size);
    }

    public Geometry geometry(Alignment alignment, Road.Style style) {
        return geometry(alignment, style, -1);
    }

    Geometry geometry(Alignment alignment, Road.Style style, int lane) {
        Frame frame = alignment.frame(fraction);
        double outer = style.width() / 2.0, inner = style.pavedWidth() / 2.0;
        double laneWidth = lane >= 0 ? inner / RoadDesign.incomingLanes(style) : inner;
        double laneCentre = lane >= 0 ? (lane + 0.5) * laneWidth : inner / 2;
        int direction = kind == Kind.ARROW || kind == Kind.TURN_LEFT || kind == Kind.TURN_RIGHT ? side : 1;
        AffineTransform transform = new AffineTransform(direction * frame.dx, direction * frame.dy,
                -side * frame.dy, side * frame.dx, frame.x, frame.y);
        Area markings = new Area();
        Shape paving = null;
        switch (kind) {
            case CROSSWALK -> {
                double half = Math.min(inner, size / 2.0);
                for (double y = -half; y < half; y += 2) {
                    markings.add(new Area(new Rectangle2D.Double(-1.5, y, 3, Math.min(1, half - y))));
                }
            }
            case STOP -> markings.add(new Area(new Rectangle2D.Double(-0.5, 0, 1, Math.min(inner, size))));
            case YIELD -> {
                for (double y = 0; y + 0.5 < Math.min(inner, size); y += 2) {
                    Path2D tooth = new Path2D.Double();
                    tooth.moveTo(-side, y + 0.6);
                    tooth.lineTo(side * 0.5, y);
                    tooth.lineTo(side * 0.5, Math.min(inner, y + 1.2));
                    tooth.closePath();
                    markings.add(new Area(tooth));
                }
            }
            case TURN_LEFT, TURN_RIGHT -> {
                double lateral = laneCentre;
                double sign = kind == Kind.TURN_RIGHT ? 1 : -1;
                double reach = Math.min(1.8, laneWidth / 2);
                Path2D shaft = new Path2D.Double();
                shaft.moveTo(-2, lateral);
                shaft.lineTo(0.5, lateral);
                shaft.lineTo(0.5, lateral + sign * reach);
                markings.add(new Area(new java.awt.BasicStroke(0.8f).createStrokedShape(shaft)));
                Path2D tip = new Path2D.Double();
                tip.moveTo(0.5, lateral + sign * reach);
                tip.lineTo(-0.75, lateral + sign * (reach - 1));
                tip.lineTo(1.75, lateral + sign * (reach - 1));
                tip.closePath();
                markings.add(new Area(tip));
            }
            case ARROW -> {
                double half = Math.min(1.5, laneWidth / 2);
                Path2D shape = new Path2D.Double();
                shape.moveTo(2.5, 0);
                shape.lineTo(0, half);
                shape.lineTo(0, half / 2);
                shape.lineTo(-2.5, half / 2);
                shape.lineTo(-2.5, -half / 2);
                shape.lineTo(0, -half / 2);
                shape.lineTo(0, -half);
                shape.closePath();
                markings.add(new Area(AffineTransform.getTranslateInstance(0, laneCentre).createTransformedShape(shape)));
            }
            case PARKING -> {
                double start = -(size * 3 + 1) / 2.0;
                paving = new Rectangle2D.Double(start, inner, size * 3 + 1, outer - inner + 5);
                for (int i = 0; i <= size; i++) {
                    markings.add(new Area(new Rectangle2D.Double(start + i * 3, outer, 1, 5)));
                }
                markings.add(new Area(new Rectangle2D.Double(start, outer + 4, size * 3 + 1, 1)));
            }
            case ENTRANCE -> paving = new Rectangle2D.Double(-size / 2.0, inner, size, outer - inner + 6);
        }
        Shape pavedShape = paving == null ? null : transform.createTransformedShape(paving);
        return new Geometry(new Point2D.Double(frame.x, frame.y), pavedShape,
                transform.createTransformedShape(markings), style.surface(), style.markingTerrain());
    }

    public record Geometry(Point2D.Double anchor, Shape pavement, Shape markings, Terrain surface, Terrain markingTerrain) {
        Geometry clipMarkings(Area carriageway) {
            if (pavement != null) {
                return this;
            }
            Area clipped = new Area(markings);
            clipped.intersect(carriageway);
            return new Geometry(anchor, null, clipped, surface, markingTerrain);
        }
    }

    public record Frame(double x, double y, double dx, double dy) {}
    public record Projection(double fraction, double distanceSquared, int side) {}

    /** Arc-length positions along the same flattened curve used by the road preview. */
    public static final class Alignment {
        public Alignment(Path2D path) {
            double[] point = new double[6];
            double x = 0, y = 0, length = 0;
            for (PathIterator it = path.getPathIterator(null, 0.1); !it.isDone(); it.next()) {
                int type = it.currentSegment(point);
                if (type == PathIterator.SEG_MOVETO) {
                    origin = new Point2D.Double(point[0], point[1]);
                } else if (type == PathIterator.SEG_LINETO) {
                    double distance = Math.hypot(point[0] - x, point[1] - y);
                    if (distance > 0) {
                        spans.add(new Span(x, y, (point[0] - x) / distance, (point[1] - y) / distance, length, distance));
                        length += distance;
                    }
                }
                x = point[0];
                y = point[1];
            }
            this.length = length;
        }

        public double length() {
            return length;
        }

        public Frame frame(double fraction) {
            if (spans.isEmpty()) {
                return new Frame(origin.x, origin.y, 1, 0);
            }
            double distance = length * fraction;
            for (Span span : spans) {
                if (distance <= span.start + span.length) {
                    return span.frame(distance - span.start);
                }
            }
            Span last = spans.get(spans.size() - 1);
            return last.frame(last.length);
        }

        public Projection project(double x, double y) {
            Projection best = new Projection(0, origin.distanceSq(x, y), 1);
            for (Span span : spans) {
                double along = Math.max(0, Math.min(span.length, (x - span.x) * span.dx + (y - span.y) * span.dy));
                Frame frame = span.frame(along);
                double distance = Point2D.distanceSq(x, y, frame.x, frame.y);
                if (distance <= best.distanceSquared) {
                    int side = (y - frame.y) * frame.dx - (x - frame.x) * frame.dy < 0 ? -1 : 1;
                    best = new Projection((span.start + along) / length, distance, side);
                }
            }
            return best;
        }

        private record Span(double x, double y, double dx, double dy, double start, double length) {
            Frame frame(double along) { return new Frame(x + dx * along, y + dy * along, dx, dy); }
        }

        private final List<Span> spans = new ArrayList<>();
        private Point2D.Double origin = new Point2D.Double();
        private final double length;
    }
}
