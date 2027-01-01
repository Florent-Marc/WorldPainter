package org.pepsoft.worldpainter;

import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.util.ArrayList;
import java.util.List;

/** Roadside strips, entrance markings and bend checks shared by the editor and export. */
public final class RoadDesign {
    private RoadDesign() {}

    public record Band(int width, Terrain terrain, int rise) implements java.io.Serializable {
        public Band {
            if (width < 0 || width > 16 || terrain == null || rise < -3 || rise > 1) {
                throw new IllegalArgumentException("Invalid roadside band");
            }
        }
    }

    public record Wall(int width, Terrain terrain) implements java.io.Serializable {
        public Wall {
            if (width < 1 || width > 4 || terrain == null) {
                throw new IllegalArgumentException("Invalid retaining wall");
            }
        }
    }

    public record Side(Band shoulder, Band sidewalk, Band ditch, Wall wall) implements java.io.Serializable {
        public Side(Band shoulder, Band sidewalk, Band ditch) {
            this(shoulder, sidewalk, ditch, null);
        }

        public int width() {
            return shoulder.width + sidewalk.width + ditch.width;
        }

        public static final Side EMPTY = new Side(new Band(0, Terrain.GRAVEL, 0),
                new Band(0, Terrain.STONE, 1), new Band(0, Terrain.GRASS, -2));
    }

    public record Roadsides(Side left, Side right) implements java.io.Serializable {
        public static final Roadsides NONE = new Roadsides(Side.EMPTY, Side.EMPTY);

        public boolean hasWalls() {
            return left.wall != null || right.wall != null;
        }
    }

    public enum Priority { NONE, STOP, YIELD }

    public enum Direction { NONE, STRAIGHT, LEFT, RIGHT }

    public record Entrance(Priority priority, boolean crosswalk, List<Direction> directions) implements java.io.Serializable {
        public Entrance {
            directions = List.copyOf(directions);
        }

        public boolean enabled() {
            return priority != Priority.NONE || crosswalk || directions.stream().anyMatch(direction -> direction != Direction.NONE);
        }

        public static final Entrance NONE = new Entrance(Priority.NONE, false, List.of());
    }

    public static int incomingLanes(Road.Style style) {
        return Math.max(1, style.lanes() / 2);
    }

    public record Settings(Roadsides roadsides, Entrance start, Entrance finish, int radius)
            implements java.io.Serializable {
        public static final Settings DEFAULT = new Settings(Roadsides.NONE, Entrance.NONE, Entrance.NONE, 0);
    }

    public record Strip(Shape shape, Band band) {}

    public static List<Strip> strips(List<Road.Section> sections) {
        List<Strip> strips = new ArrayList<>();
        for (int i = 0; i < sections.size(); i++) {
            Road.Section section = sections.get(i);
            Roadsides current = roadsides(section);
            Roadsides previous = i > 0 ? roadsides(sections.get(i - 1)) : current;
            Roadsides next = i + 1 < sections.size() ? roadsides(sections.get(i + 1)) : current;
            if (!current.equals(Roadsides.NONE) || !previous.equals(Roadsides.NONE) || !next.equals(Roadsides.NONE)) {
                addSide(strips, section, current.left, previous.left, next.left, -1);
                addSide(strips, section, current.right, previous.right, next.right, 1);
            }
        }
        return strips;
    }

    public static boolean supportsWalls(Road road) {
        return RoadStructures.isSurface(road) && road.structures().ramp() == null;
    }

    static boolean hasWalls(Road road) {
        return supportsWalls(road) && (road.design().roadsides().hasWalls() || road.nodes().stream()
                .anyMatch(node -> node.style() != null && node.style().roadsides() != null
                        && node.style().roadsides().hasWalls()));
    }

    public static List<WallRun> walls(List<Road.Section> sections) {
        List<WallRun> runs = new ArrayList<>();
        for (int i = 0; i < sections.size(); i++) {
            Road.Section section = sections.get(i);
            Roadsides current = roadsides(section);
            if (!current.hasWalls()) {
                continue;
            }
            Roadsides previous = i > 0 ? roadsides(sections.get(i - 1)) : current;
            Roadsides next = i + 1 < sections.size() ? roadsides(sections.get(i + 1)) : current;
            addWall(runs, section, current.left, previous.left, next.left, -1);
            addWall(runs, section, current.right, previous.right, next.right, 1);
        }
        return runs;
    }

    private static void addWall(List<WallRun> runs, Road.Section section, Side side, Side before, Side after, int sign) {
        if (side.wall == null) {
            return;
        }
        double centre = section.totalWidth() / 2.0;
        double[] near = {
                sign * (centre + (side.width() + before.width()) / 2.0),
                sign * (centre + side.width()),
                sign * (centre + (side.width() + after.width()) / 2.0)
        };
        double[] far = {
                near[0] + sign * side.wall.width, near[1] + sign * side.wall.width, near[2] + sign * side.wall.width
        };
        runs.add(new WallRun(section.path(), offsetBand(section.path(), near, far), side.wall, sign, near));
    }

    public static final class WallRun {
        private WallRun(Path2D path, Shape shape, Wall wall, int side, double[] innerEdge) {
            this.path = path;
            this.shape = shape;
            this.wall = wall;
            this.side = side;
            this.innerEdge = innerEdge;
        }

        public Shape shape() { return shape; }

        public Wall wall() { return wall; }

        RoadDetail.Alignment alignment() { return new RoadDetail.Alignment(path); }

        int side() { return side; }

        double innerOffset(double station, double length) {
            return Math.abs(taperedOffset(innerEdge, station, length, Math.min(8, length / 2)));
        }

        private final Path2D path;
        private final Shape shape;
        private final Wall wall;
        private final int side;
        private final double[] innerEdge;
    }

    private static Roadsides roadsides(Road.Section section) {
        Roadsides settings = section.style().roadsides();
        return settings == null ? Roadsides.NONE : settings;
    }

    private static List<Band> bands(Side side) {
        return List.of(side.shoulder, side.sidewalk, side.ditch);
    }

    private static void addSide(List<Strip> strips, Road.Section section, Side side, Side previous, Side next, int sign) {
        var current = bands(side);
        var before = bands(previous);
        var after = bands(next);
        double offset = section.totalWidth() / 2.0, startOffset = offset, finishOffset = offset;
        for (int i = 0; i < current.size(); i++) {
            Band band = current.get(i), leading = before.get(i), trailing = after.get(i);
            double startWidth = (band.width + leading.width) / 2.0;
            double finishWidth = (band.width + trailing.width) / 2.0;
            if (band.width > 0 || startWidth > 0 || finishWidth > 0) {
                Band material = band.width > 0 ? band : leading.width > 0 ? leading : trailing;
                double[] near = {sign * startOffset, sign * offset, sign * finishOffset};
                double[] far = {sign * (startOffset + startWidth), sign * (offset + band.width),
                        sign * (finishOffset + finishWidth)};
                strips.add(new Strip(offsetBand(section.path(), near, far), material));
            }
            offset += band.width;
            startOffset += startWidth;
            finishOffset += finishWidth;
        }
    }

    private static Path2D offsetBand(Path2D path, double[] near, double[] far) {
        List<double[]> points = new ArrayList<>();
        double[] xy = new double[6];
        double length = 0;
        for (PathIterator it = path.getPathIterator(null, 0.25); !it.isDone(); it.next()) {
            int type = it.currentSegment(xy);
            if (type == PathIterator.SEG_CLOSE) {
                continue;
            }
            if (!points.isEmpty()) {
                double[] last = points.get(points.size() - 1);
                double distance = Math.hypot(xy[0] - last[0], xy[1] - last[1]);
                if (distance == 0) {
                    continue;
                }
                length += distance;
            }
            points.add(new double[] {xy[0], xy[1], length});
        }
        double fade = Math.min(8, length / 2);
        if (fade > 0 && (near[0] != near[1] || near[1] != near[2] || far[0] != far[1] || far[1] != far[2])) {
            insertStation(points, fade);
            insertStation(points, length - fade);
        }
        Path2D shape = new Path2D.Double();
        if (points.size() < 2) {
            return shape;
        }
        double[] first = points.get(0), last = points.get(points.size() - 1);
        boolean closed = points.size() > 2 && first[0] == last[0] && first[1] == last[1];
        double[][] normals = new double[points.size()][];
        for (int i = 0; i < points.size(); i++) {
            double[] p = points.get(i);
            double[] a = points.get(i == 0 && closed ? points.size() - 2 : Math.max(0, i - 1));
            double[] b = points.get(i == points.size() - 1 && closed ? 1 : Math.min(points.size() - 1, i + 1));
            double ax = p[0] - a[0], ay = p[1] - a[1], bx = b[0] - p[0], by = b[1] - p[1];
            double al = Math.hypot(ax, ay), bl = Math.hypot(bx, by);
            if (al == 0) { ax = bx; ay = by; al = bl; }
            if (bl == 0) { bx = ax; by = ay; bl = al; }
            ax /= al;
            ay /= al;
            bx /= bl;
            by /= bl;
            double miter = Math.max(0.5, 1 + ax * bx + ay * by);
            normals[i] = new double[] {-(ay + by) / miter, (ax + bx) / miter};
        }
        for (int i = 0; i < points.size(); i++) {
            double[] p = points.get(i), n = normals[i];
            double offset = taperedOffset(near, p[2], length, fade);
            if (i == 0) {
                shape.moveTo(p[0] + offset * n[0], p[1] + offset * n[1]);
            } else {
                shape.lineTo(p[0] + offset * n[0], p[1] + offset * n[1]);
            }
        }
        for (int i = points.size() - 1; i >= 0; i--) {
            double[] p = points.get(i), n = normals[i];
            double offset = taperedOffset(far, p[2], length, fade);
            shape.lineTo(p[0] + offset * n[0], p[1] + offset * n[1]);
        }
        shape.closePath();
        return shape;
    }

    private static void insertStation(List<double[]> points, double station) {
        for (int i = 1; i < points.size(); i++) {
            double[] a = points.get(i - 1), b = points.get(i);
            if (a[2] < station && station < b[2]) {
                double fraction = (station - a[2]) / (b[2] - a[2]);
                points.add(i, new double[] {a[0] + (b[0] - a[0]) * fraction,
                        a[1] + (b[1] - a[1]) * fraction, station});
                return;
            }
        }
    }

    private static double taperedOffset(double[] offsets, double station, double length, double fade) {
        if (station < fade) {
            return offsets[0] + (offsets[1] - offsets[0]) * station / fade;
        }
        if (length - station < fade) {
            return offsets[2] + (offsets[1] - offsets[2]) * (length - station) / fade;
        }
        return offsets[1];
    }

    public static List<RoadDetail.Geometry> markings(RoadRamp.Layout layout, int index) {
        Road road = layout.roads().get(index);
        if (!RoadStructures.isSurface(road) || road.loop() || road.motorway() != null || road.segmentCount() == 0) {
            return List.of();
        }
        List<RoadDetail.Geometry> result = new ArrayList<>();
        addEntrance(result, layout, index, road, road.design().start, true);
        addEntrance(result, layout, index, road, road.design().finish, false);
        return result;
    }

    private static void addEntrance(List<RoadDetail.Geometry> result, RoadRamp.Layout layout, int index, Road road,
                                    Entrance entrance, boolean start) {
        if (!entrance.enabled()) {
            return;
        }
        int segment = start ? 0 : road.segmentCount() - 1;
        var junction = road.nodeAt(start ? 0 : road.segmentCount()).junction();
        if (junction == null || java.util.stream.IntStream.range(0, layout.roads().size()).noneMatch(i -> i != index
                && layout.roads().get(i).nodes().stream().anyMatch(node -> junction.equals(node.junction())))) {
            return;
        }
        var alignment = new RoadDetail.Alignment(road.path(segment, segment + 1));
        Road.Style style = road.styleAt(segment);
        Area crossing = layout.crossings().get(index);
        Area carriageway = new Area();
        for (Road.Section section : layout.sections().get(index)) {
            carriageway.add(new Area(section.inner()));
        }
        carriageway.subtract(crossing);
        double length = alignment.length(), offset = 0;
        while (offset < length) {
            var frame = alignment.frame(start ? offset / length : 1 - offset / length);
            if (!crossing.intersects(frame.x() - 0.5, frame.y() - 0.5, 1, 1)) {
                break;
            }
            offset += 0.5;
        }
        int side = start ? -1 : 1;
        if (entrance.crosswalk) {
            addMark(result, alignment, style, carriageway, start, offset + 2, side, RoadDetail.Kind.CROSSWALK, -1);
            offset += 4;
        }
        if (entrance.priority != Priority.NONE) {
            addMark(result, alignment, style, carriageway, start, offset + 1, side,
                    entrance.priority == Priority.STOP ? RoadDetail.Kind.STOP : RoadDetail.Kind.YIELD, -1);
            offset += 2;
        }
        for (int lane = 0; lane < Math.min(entrance.directions.size(), incomingLanes(style)); lane++) {
            var direction = entrance.directions.get(lane);
            if (direction != Direction.NONE) {
                var kind = switch (direction) {
                    case LEFT -> RoadDetail.Kind.TURN_LEFT;
                    case RIGHT -> RoadDetail.Kind.TURN_RIGHT;
                    default -> RoadDetail.Kind.ARROW;
                };
                addMark(result, alignment, style, carriageway, start, offset + 4, side, kind, lane);
            }
        }
    }

    private static void addMark(List<RoadDetail.Geometry> result, RoadDetail.Alignment alignment, Road.Style style,
                                Area carriageway, boolean start, double distance, int side, RoadDetail.Kind kind, int lane) {
        double length = alignment.length();
        if (distance + 0.5 <= length) {
            double fraction = start ? distance / length : 1 - distance / length;
            int width = kind == RoadDetail.Kind.CROSSWALK || kind == RoadDetail.Kind.STOP || kind == RoadDetail.Kind.YIELD
                    ? style.pavedWidth() : 1;
            result.add(new RoadDetail(kind, fraction, side, width)
                    .geometry(alignment, style, lane).clipMarkings(carriageway));
        }
    }

    public record Bends(Path2D warnings, double worstRadius, int failingSegments) {}

    /** Samples the radius of curvature of each cubic used for the actual road. */
    public static Bends bends(Road road, int minimum) {
        Path2D warnings = new Path2D.Double();
        double worst = Double.POSITIVE_INFINITY;
        int failures = 0;
        for (int i = 0; i < road.segmentCount(); i++) {
            Path2D segment = road.path(i, i + 1);
            double radius = segmentRadius(road, i, segment);
            worst = Math.min(worst, radius);
            if (radius < minimum) {
                warnings.append(segment, false);
                failures++;
            }
        }
        return new Bends(warnings, worst, failures);
    }

    private static double segmentRadius(Road road, int segment, Path2D path) {
        if (!road.curved()) {
            if (segment == 0 && !road.loop()) {
                return Double.POSITIVE_INFINITY;
            }
            var a = road.nodeAt(segment - 1);
            var b = road.nodeAt(segment);
            var c = road.nodeAt(segment + 1);
            double ux = (double) b.x() - a.x(), uy = (double) b.y() - a.y();
            double vx = (double) c.x() - b.x(), vy = (double) c.y() - b.y();
            return Math.abs(ux * vy - uy * vx) > 1e-8 || ux * vx + uy * vy < 0 ? 0 : Double.POSITIVE_INFINITY;
        }
        double[] p = new double[6];
        PathIterator it = path.getPathIterator(null);
        it.currentSegment(p);
        double x = p[0], y = p[1];
        it.next();
        if (it.currentSegment(p) != PathIterator.SEG_CUBICTO) {
            return Double.POSITIVE_INFINITY;
        }
        double radius = Double.POSITIVE_INFINITY;
        for (int sample = 0; sample <= 24; sample++) {
            double t = sample / 24.0, s = 1 - t;
            double dx = 3 * (s * s * (p[0] - x) + 2 * t * s * (p[2] - p[0]) + t * t * (p[4] - p[2]));
            double dy = 3 * (s * s * (p[1] - y) + 2 * t * s * (p[3] - p[1]) + t * t * (p[5] - p[3]));
            double ddx = 6 * (s * (p[2] - 2 * p[0] + x) + t * (p[4] - 2 * p[2] + p[0]));
            double ddy = 6 * (s * (p[3] - 2 * p[1] + y) + t * (p[5] - 2 * p[3] + p[1]));
            double speed = Math.hypot(dx, dy), turn = Math.abs(dx * ddy - dy * ddx);
            if (speed < 1e-8) {
                return 0;
            }
            if (turn > 1e-8) {
                radius = Math.min(radius, speed * speed * speed / turn);
            }
        }
        return radius;
    }

    public static Road soften(Road road, int minimum) {
        if (road.loop() || road.nodes().size() < 3) {
            return road;
        }
        Bends best = bends(road, minimum);
        if (best.failingSegments == 0) {
            return road;
        }
        Road result = road;
        List<Road.Node> points = road.nodes();
        for (int pass = 0; pass <= 6; pass++) {
            Road candidate = road.withGeometry(points, true);
            Bends metric = bends(candidate, minimum);
            if (metric.failingSegments < best.failingSegments || (metric.failingSegments == best.failingSegments
                    && metric.worstRadius > best.worstRadius)) {
                best = metric;
                result = candidate;
            }
            if (best.failingSegments == 0 || pass == 6) {
                break;
            }
            List<Road.Node> next = new ArrayList<>(points);
            for (int i = 1; i < points.size() - 1; i++) {
                Road.Node a = points.get(i - 1), b = points.get(i), c = points.get(i + 1);
                if (b.junction() == null && b.elevation() == null) {
                    int x = (int) Math.round((a.x() + 2.0 * b.x() + c.x()) / 4);
                    int y = (int) Math.round((a.y() + 2.0 * b.y() + c.y()) / 4);
                    if ((x != a.x() || y != a.y()) && (x != c.x() || y != c.y())) {
                        next.set(i, b.at(x, y));
                    }
                }
            }
            points = next;
        }
        return result;
    }
}
