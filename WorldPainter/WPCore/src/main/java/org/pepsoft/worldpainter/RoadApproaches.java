package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.layers.NotPresent;
import org.pepsoft.worldpainter.layers.NotPresentBlock;
import org.pepsoft.worldpainter.layers.ReadOnly;
import org.pepsoft.worldpainter.layers.Void;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_MASK;

/** Finds outward roads that meet the exact elevation of a bridge end or tunnel portal. */
public final class RoadApproaches {
    private RoadApproaches() {}

    public record Options(int gradePercent, int maxLength) {
        public Options {
            if (gradePercent < 3 || gradePercent > 35 || maxLength < 16 || maxLength > 512) {
                throw new IllegalArgumentException("Invalid approach search settings");
            }
        }
    }

    public record Approach(int end, Status status, Road road, double length, double grade,
                           int destinationRoad, int destinationNode) {}

    public enum Status { READY, ALREADY_LINKED, UNREACHABLE }

    public static List<Approach> plan(Dimension dimension, List<Road> roads, int selected, Options options) {
        Road structure = roads.get(selected);
        if (structure.segmentCount() == 0 || (structure.structures().bridge() == null && structure.tunnel() == null)) {
            return List.of();
        }
        var axis = new RoadDetail.Alignment(structure.path());
        var profile = new RoadGrade(dimension, structure).vertices();
        List<Approach> result = new ArrayList<>(2);
        for (int end : new int[] {0, structure.nodes().size() - 1}) {
            Road.Node portal = structure.nodes().get(end);
            if (portal.junction() != null && roads.stream().anyMatch(road -> road != structure
                    && road.nodes().stream().anyMatch(node -> portal.junction().equals(node.junction())))) {
                result.add(new Approach(end, Status.ALREADY_LINKED, null, 0, 0, -1, -1));
                continue;
            }
            boolean first = end == 0;
            double height = structure.structures().bridge() != null ? structure.structures().bridge().elevation()
                    : profile.get(first ? 0 : profile.size() - 1).road();
            var direction = axis.frame(first ? 0 : 1);
            result.add(Double.isFinite(height) && axis.length() > 0
                    ? choose(dimension, roads, selected, structure, end, (int) Math.round(height),
                        direction.dx() * (first ? -1 : 1), direction.dy() * (first ? -1 : 1), options)
                    : new Approach(end, Status.UNREACHABLE, null, 0, 0, -1, -1));
        }
        return List.copyOf(result);
    }

    private static Approach choose(Dimension dimension, List<Road> roads, int selected, Road structure, int end,
                                   int elevation, double dx, double dy, Options options) {
        Road.Node portal = structure.nodes().get(end);
        Road.Style style = structure.styleAt(end == 0 ? 0 : structure.segmentCount() - 1);
        Candidate best = null;
        // Approach roads begin in the direction of the structure before bending towards their destination.
        for (int length = 8; length <= options.maxLength; length += 4) {
            checkCancelled();
            for (int angle : new int[] {0, -10, 10, -20, 20, -32, 32}) {
                double radians = Math.toRadians(angle), cos = Math.cos(radians), sin = Math.sin(radians);
                int x = portal.x() + (int) Math.round((dx * cos - dy * sin) * length);
                int y = portal.y() + (int) Math.round((dy * cos + dx * sin) * length);
                int target = dimension.getIntHeightAt(x, y);
                if (target != Integer.MIN_VALUE) {
                    Candidate candidate = consider(dimension, portal, elevation, x, y, target, dx, dy, style.width(),
                            options, -1, -1);
                    if (candidate != null && (best == null || candidate.cost < best.cost)) {
                        best = candidate;
                    }
                }
            }
        }

        for (int i = 0; i < roads.size(); i++) {
            checkCancelled();
            Road other = roads.get(i);
            if (i == selected || !RoadStructures.isSurface(other) || other.motorway() != null
                    || other.loop() || other.structures().ramp() != null || other.segmentCount() == 0) {
                continue;
            }
            for (int j : new int[] {0, other.nodes().size() - 1}) {
                Road.Node target = other.nodes().get(j);
                int height = target.elevation() != null ? target.elevation() : dimension.getIntHeightAt(target.x(), target.y());
                Candidate candidate = consider(dimension, portal, elevation, target.x(), target.y(), height,
                        dx, dy, style.width(), options, i, j);
                if (candidate != null && (best == null || candidate.cost < best.cost)) {
                    best = candidate;
                }
            }
        }

        if (best == null) {
            return new Approach(end, Status.UNREACHABLE, null, 0, 0, -1, -1);
        }
        Road road = new Road(best.points, style.width(), style.surface(), false, style.edge(), style.markings(),
                true, true, style.edgeWidth(), false, style.lanes(), style.markingTerrain())
                .withStructures(new RoadStructures.Options(structure.structures().halfSteps(), null, null));
        return new Approach(end, Status.READY, road, best.length, best.grade, best.road, best.node);
    }

    private static Candidate consider(Dimension dimension, Road.Node portal, int elevation, int x, int y, int ground,
                                      double dx, double dy, int width, Options options, int road, int node) {
        double vx = (double) x - portal.x(), vy = (double) y - portal.y(), direct = Math.hypot(vx, vy);
        if (ground == Integer.MIN_VALUE || direct < 6 || direct > options.maxLength
                || (vx * dx + vy * dy) < direct * 0.84) {
            return null;
        }
        int guideLength = Math.min(7, (int) (direct / 3));
        Road.Node start = new Road.Node(portal.x(), portal.y(), elevation, null, null);
        Road.Node guide = new Road.Node(start.x() + (int) Math.round(dx * guideLength),
                start.y() + (int) Math.round(dy * guideLength));
        Road.Node finish = new Road.Node(x, y, ground, null, null);
        double runA = distance(start, guide), runB = distance(guide, finish), length = runA + runB;
        double grade = 100 * Math.abs((double) elevation - ground) / length;
        if (length > options.maxLength + 1 || grade > options.gradePercent) {
            return null;
        }
        double middle = elevation + (ground - (double) elevation) * runA / length;
        double workA = earthwork(dimension, start, elevation, guide, middle, width, true);
        if (!Double.isFinite(workA)) {
            return null;
        }
        double workB = earthwork(dimension, guide, middle, finish, ground, width, false);
        double cost = (length + 0.12 * (workA + workB) + grade * 0.25) * (road >= 0 ? 0.72 : 1);
        return Double.isFinite(cost) ? new Candidate(List.of(start, guide, finish), length, grade, cost, road, node) : null;
    }

    private static double earthwork(Dimension dimension, Road.Node start, double startY, Road.Node finish, double endY,
                                    int width, boolean atPortal) {
        double dx = (double) finish.x() - start.x(), dy = (double) finish.y() - start.y(), length = Math.hypot(dx, dy);
        int samples = Math.max(1, (int) Math.ceil(length / 2));
        double sideX = -dy / length * (width - 1) / 2, sideY = dx / length * (width - 1) / 2;
        double work = 0;
        for (int i = atPortal ? 1 : 0; i <= samples; i++) {
            double t = i / (double) samples;
            double x = start.x() + dx * t, y = start.y() + dy * t, level = startY + (endY - startY) * t;
            for (int side : new int[] {-1, 0, 1}) {
                int wx = (int) Math.round(x + sideX * side), wy = (int) Math.round(y + sideY * side);
                Tile tile = dimension.getTile(new java.awt.Point(wx >> TILE_SIZE_BITS, wy >> TILE_SIZE_BITS));
                int tx = wx & TILE_SIZE_MASK, ty = wy & TILE_SIZE_MASK;
                if (tile == null || tile.getBitLayerValue(Void.INSTANCE, tx, ty)
                        || tile.getBitLayerValue(NotPresent.INSTANCE, tx, ty) || tile.getBitLayerValue(NotPresentBlock.INSTANCE, tx, ty)
                        || tile.getBitLayerValue(ReadOnly.INSTANCE, tx, ty)
                        || tile.getWaterLevel(tx, ty) > tile.getIntHeight(tx, ty)) {
                    return Double.POSITIVE_INFINITY;
                }
                work += Math.abs(level - tile.getHeight(tx, ty));
            }
        }
        return work * length / samples / 3;
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) {
            throw new java.util.concurrent.CancellationException();
        }
    }

    private static double distance(Road.Node a, Road.Node b) {
        return Math.hypot((double) a.x() - b.x(), (double) a.y() - b.y());
    }

    public static List<Road> apply(List<Road> original, int selected, List<Approach> approaches) {
        List<Road> roads = new ArrayList<>(original);
        for (Approach approach : approaches) {
            if (approach.status != Status.READY) {
                continue;
            }
            Road road = approach.road;
            List<Road.Node> points = new ArrayList<>(road.nodes());
            attach(roads, selected, approach.end, points, 0);
            if (approach.destinationRoad >= 0) {
                attach(roads, approach.destinationRoad, approach.destinationNode, points, points.size() - 1);
            }
            roads.add(road.withNodes(points));
        }
        return List.copyOf(roads);
    }

    private static void attach(List<Road> roads, int targetRoad, int targetIndex, List<Road.Node> points, int index) {
        Road target = roads.get(targetRoad);
        List<Road.Node> targetPoints = new ArrayList<>(target.nodes());
        Road.Node original = targetPoints.get(targetIndex), match = points.get(index);
        UUID id = original.junction() != null ? original.junction() : UUID.randomUUID();
        targetPoints.set(targetIndex, new Road.Node(original.x(), original.y(), match.elevation(), id, original.style(), original.details()));
        roads.set(targetRoad, target.withNodes(targetPoints));
        points.set(index, new Road.Node(match.x(), match.y(), match.elevation(), id, null));
    }

    private record Candidate(List<Road.Node> points, double length, double grade, double cost, int road, int node) {}
}
