package org.pepsoft.worldpainter;

import java.awt.Shape;
import java.awt.BasicStroke;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** An outside entry or exit ramp tied to a motorway control point. */
public final class RoadRamp {
    private RoadRamp() {}

    public record Options(int side, boolean entry, int taperLength) implements java.io.Serializable {
        public Options {
            if (Math.abs(side) != 1 || taperLength < 8 || taperLength > 64) {
                throw new IllegalArgumentException("Invalid ramp geometry");
            }
        }
    }

    public record Layout(List<Road> roads, List<List<Road.Section>> sections, List<Area> crossings,
                         Map<Integer, Road.Section> tapers) {}

    public static Layout layout(List<Road> roads) {
        List<Road> resolved = new ArrayList<>(roads);
        List<List<Road.Section>> sections = new ArrayList<>(roads.size());
        Map<Integer, Road.Section> tapers = new HashMap<>();
        boolean hasRamps = roads.stream().anyMatch(road -> road.structures().ramp() != null);
        Map<UUID, MotorwayPoint> motorwayPoints = new HashMap<>();
        if (hasRamps) {
            for (Road road : roads) {
                if (road.motorway() != null && road.segmentCount() > 0) {
                    for (int i = 0; i < road.nodes().size(); i++) {
                        UUID junction = road.nodes().get(i).junction();
                        if (junction != null) {
                            motorwayPoints.putIfAbsent(junction, new MotorwayPoint(road, i));
                        }
                    }
                }
            }
        }

        for (int i = 0; i < roads.size(); i++) {
            Road road = roads.get(i);
            if (!RoadStructures.isSurface(road)) {
                sections.add(List.of());
            } else if (road.structures().ramp() != null && road.segmentCount() > 0) {
                Road.Node anchor = road.nodeAt(road.segmentCount());
                MotorwayPoint target = motorwayPoints.get(anchor.junction());
                Geometry geometry = target != null ? geometry(road, target) : null;
                if (geometry == null) {
                    // A deleted or shortened motorway must not leave a ramp running into its median.
                    Road approach = road.withNodes(road.nodes().subList(0, road.nodes().size() - 1));
                    resolved.set(i, approach);
                    sections.add(approach.sections());
                } else {
                    resolved.set(i, geometry.road);
                    List<Road.Section> parts = new ArrayList<>();
                    for (Road.Section section : geometry.road.sections()) {
                        Area outer = outside(section.outer(), geometry.protectedRoad);
                        Area inner = section.inner() == section.outer() ? outer : outside(section.inner(), geometry.protectedRoad);
                        parts.add(new Road.Section(section.path(), section.style(), outer, inner,
                                section.centre() == null ? null : outside(section.centre(), geometry.protectedRoad),
                                null, null, section.totalWidth()));
                    }
                    parts.add(geometry.taper);
                    sections.add(parts);
                    tapers.put(i, geometry.taper);
                }
            } else {
                sections.add(road.sections());
            }
        }
        return new Layout(resolved, sections, Road.crossings(sections), tapers);
    }

    private static Geometry geometry(Road ramp, MotorwayPoint point) {
        Road motorway = point.road;
        var axis = new RoadDetail.Alignment(motorway.path());
        double length = axis.length();
        Road.Node join = motorway.nodes().get(point.index);
        double station = axis.project(join.x() + 0.5, join.y() + 0.5).fraction() * length;
        Options options = ramp.structures().ramp();
        int direction = options.entry ? options.side : -options.side;
        double run = Math.min(options.taperLength, direction > 0 ? length - station : station);
        if (run < 5) {
            return null;
        }
        Road.Style motorwayStyle = motorway.styleAt(Math.min(point.index, motorway.segmentCount() - 1));
        Road.Style style = ramp.styleAt(ramp.segmentCount() - 1);
        double outer = motorway.motorway().medianWidth() / 2.0 + motorwayStyle.width();
        double overlap = Math.min(motorwayStyle.width() - 0.5, (motorwayStyle.width() - motorwayStyle.pavedWidth()) / 2.0 + 1.5);
        double laneWidth = Math.min(style.width(), 8);
        var start = axis.frame(station / length);
        Road.Node mouth = offset(start, options.side * (outer + laneWidth / 2 - overlap / 2), 0);
        Road.Node tangent = offset(start, options.side * (outer + laneWidth / 2 - overlap / 2),
                -direction * Math.min(7, run / 3));

        List<Road.Node> points = new ArrayList<>(ramp.nodes().subList(0, ramp.segmentCount()));
        Road.Node tail = points.get(points.size() - 1);
        if (Math.hypot((double) tail.x() - tangent.x(), (double) tail.y() - tangent.y()) >= 3) {
            points.add(tangent);
        }
        if (!points.get(points.size() - 1).equals(mouth)) {
            points.add(mouth);
        }
        Road approach = ramp.withGeometry(points, true);
        Path2D.Double centre = new Path2D.Double(), footprint = new Path2D.Double();
        int steps = (int) Math.ceil(run / 2);
        for (int i = 0; i <= steps; i++) {
            double progress = i / (double) steps;
            var frame = axis.frame((station + direction * progress * run) / length);
            double distance = options.side * (outer - overlap);
            add(footprint, frame, distance, i == 0);
            add(centre, frame, distance + options.side * (laneWidth + overlap) * (1 - progress) / 2, i == 0);
        }
        for (int i = steps; i >= 0; i--) {
            double progress = i / (double) steps;
            var frame = axis.frame((station + direction * progress * run) / length);
            double width = (laneWidth + overlap) * (1 - progress);
            add(footprint, frame, options.side * (outer - overlap + width), false);
        }
        footprint.closePath();
        Shape paved = new Area(footprint);
        Shape protectedRoad = new BasicStroke((float) (2 * (outer - overlap)), BasicStroke.CAP_BUTT,
                BasicStroke.JOIN_ROUND).createStrokedShape(motorway.path());
        return new Geometry(approach, new Road.Section(centre, style, paved, paved, null, null, null, style.width()), protectedRoad);
    }

    private static Area outside(Shape shape, Shape excluded) {
        Area result = new Area(shape);
        result.subtract(new Area(excluded));
        return result;
    }

    private static void add(Path2D path, RoadDetail.Frame frame, double offset, boolean first) {
        double x = frame.x() - offset * frame.dy(), y = frame.y() + offset * frame.dx();
        if (first) {
            path.moveTo(x, y);
        } else {
            path.lineTo(x, y);
        }
    }

    private static Road.Node offset(RoadDetail.Frame frame, double side, double forward) {
        return new Road.Node((int) Math.floor(frame.x() - side * frame.dy() + forward * frame.dx()),
                (int) Math.floor(frame.y() + side * frame.dx() + forward * frame.dy()));
    }

    private record MotorwayPoint(Road road, int index) {}
    private record Geometry(Road road, Road.Section taper, Shape protectedRoad) {}
}
