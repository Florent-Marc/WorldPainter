package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.layers.NotPresent;
import org.pepsoft.worldpainter.layers.NotPresentBlock;
import org.pepsoft.worldpainter.layers.ReadOnly;
import org.pepsoft.worldpainter.layers.Void;

import java.awt.Point;
import java.awt.geom.Line2D;
import java.awt.geom.PathIterator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_MASK;

/** Searches a bounded terrain grid and reduces the result to editable road points. */
public final class RoadPlanner {
    public record Options(int preferredGradePercent, boolean avoidLongStraights, int width) {
        public Options {
            if (preferredGradePercent < 5 || preferredGradePercent > 40 || width < 1 || width > 152) {
                throw new IllegalArgumentException("Invalid route planning options");
            }
        }
    }

    public record Result(List<Road.Node> points, boolean curved, double cost) {
        public Result {
            points = List.copyOf(points);
        }
    }

    public record Zone(int minX, int minY, int maxX, int maxY) {
        public Zone {
            if (minX > maxX || minY > maxY) {
                throw new IllegalArgumentException("Invalid avoidance zone");
            }
        }

        public boolean contains(double x, double y) {
            return x >= minX && x <= maxX && y >= minY && y <= maxY;
        }
    }

    /** Immutable guidance captured with the terrain before starting a search. */
    public static final class Guidance {
        public Guidance(List<Zone> zones, List<Road> preferredRoads) {
            this.zones = zones.stream().map(zone -> new java.awt.geom.Rectangle2D.Double(
                    zone.minX - 0.5, zone.minY - 0.5, (double) zone.maxX - zone.minX + 1,
                    (double) zone.maxY - zone.minY + 1)).toList();
            var stroke = new java.awt.BasicStroke(6);
            corridors = preferredRoads.stream().map(road -> stroke.createStrokedShape(road.path())).toList();
            bounds = corridors.stream().map(java.awt.Shape::getBounds2D).toList();
        }

        public double minimumCostPerBlock() {
            return corridors.isEmpty() ? 1 : 0.45;
        }

        private boolean excluded(double x, double y, double endX, double endY, double shoulder) {
            for (var zone : zones) {
                if (new java.awt.geom.Rectangle2D.Double(zone.x - shoulder, zone.y - shoulder,
                        zone.width + 2 * shoulder, zone.height + 2 * shoulder).intersectsLine(x, y, endX, endY)) {
                    return true;
                }
            }
            return false;
        }

        private double baseCost(double x, double y) {
            for (int i = 0; i < corridors.size(); i++) {
                if (bounds.get(i).contains(x + 0.5, y + 0.5) && corridors.get(i).contains(x + 0.5, y + 0.5)) {
                    return 0.45;
                }
            }
            return 1;
        }

        private final List<java.awt.geom.Rectangle2D.Double> zones;
        private final List<java.awt.Shape> corridors;
        private final List<java.awt.geom.Rectangle2D> bounds;
    }

    public static final Guidance UNCONSTRAINED = new Guidance(List.of(), List.of());

    public static Result plan(Dimension dimension, Road.Node start, Road.Node finish, Options options,
                              BooleanSupplier cancelled) {
        return plan(dimension, start, finish, options, UNCONSTRAINED, cancelled);
    }

    public static Result plan(Dimension dimension, Road.Node start, Road.Node finish, Options options,
                              Guidance guidance, BooleanSupplier cancelled) {
        return new RoadPlanner(dimension, start, finish, options, guidance, cancelled).plan();
    }

    private RoadPlanner(Dimension dimension, Road.Node start, Road.Node finish, Options options,
                        Guidance guidance, BooleanSupplier cancelled) {
        this.dimension = dimension;
        this.start = start;
        this.finish = finish;
        this.options = options;
        this.guidance = guidance;
        this.cancelled = cancelled;
        double dx = (double) finish.x() - start.x(), dy = (double) finish.y() - start.y();
        directDistance = Math.hypot(dx, dy);
        directionX = directDistance > 0 ? dx / directDistance : 1;
        directionY = directDistance > 0 ? dy / directDistance : 0;
        amplitude = options.avoidLongStraights && directDistance >= 128 ? Math.min(16, 0.075 * directDistance) : 0;
        wavelength = Math.min(224, directDistance);
        shoulder = (options.width - 1) / 2.0;
    }

    private Result plan() {
        checkCancelled();
        if (directDistance < 1 || !Double.isFinite(height(start.x(), start.y())) || !Double.isFinite(height(finish.x(), finish.y()))) {
            return new Result(List.of(), false, Double.POSITIVE_INFINITY);
        }
        int margin = (int) Math.max(96, Math.min(1800, directDistance * 0.32));
        Grid grid = grid(margin);
        List<Road.Node> rough = find(grid);
        if (rough.isEmpty()) {
            Grid wider = grid(margin * 2);
            if (!wider.equals(grid)) {
                grid = wider;
                rough = find(grid);
            }
        }
        if (rough.isEmpty()) {
            return new Result(List.of(), false, Double.POSITIVE_INFINITY);
        }
        List<Road.Node> points = simplify(rough, grid.step);
        return new Result(points, points.size() > 2 && curveFits(points), routeCost);
    }

    private List<Road.Node> find(Grid grid) {
        int startCell = grid.cell(start.x(), start.y());
        int[] previous = new int[grid.columns * grid.rows];
        Arrays.fill(previous, -1);
        double[] scores = new double[previous.length];
        Arrays.fill(scores, Double.POSITIVE_INFINITY);
        scores[startCell] = 0;
        PriorityQueue<Visit> open = new PriorityQueue<>();
        open.add(new Visit(startCell, 0, directDistance * guidance.minimumCostPerBlock()));
        int end = -1;
        double endCost = Double.POSITIVE_INFINITY;
        while (!open.isEmpty()) {
            checkCancelled();
            Visit current = open.remove();
            if (current.estimate >= endCost) {
                break;
            }
            if (current.cost != scores[current.cell]) {
                continue;
            }
            int column = current.cell % grid.columns, row = current.cell / grid.columns;
            int x = grid.x(column), y = grid.y(row);
            double distance = distanceToFinish(x, y);
            if (distance <= grid.step * 1.5) {
                double cost = current.cost + edgeCost(x, y, finish.x(), finish.y());
                if (cost < endCost) {
                    end = current.cell;
                    endCost = cost;
                }
            }
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nextColumn = column + dx, nextRow = row + dy;
                    if ((dx == 0 && dy == 0) || nextColumn < 0 || nextColumn >= grid.columns
                            || nextRow < 0 || nextRow >= grid.rows) {
                        continue;
                    }
                    int next = nextRow * grid.columns + nextColumn;
                    int nx = grid.x(nextColumn), ny = grid.y(nextRow);
                    double distanceCost = Math.hypot(dx, dy) * grid.step * guidance.minimumCostPerBlock();
                    if (current.cost + distanceCost >= scores[next]) {
                        continue;
                    }
                    double cost = current.cost + edgeCost(x, y, nx, ny);
                    if (cost < scores[next]) {
                        scores[next] = cost;
                        previous[next] = current.cell;
                        open.add(new Visit(next, cost, cost + distanceToFinish(nx, ny) * guidance.minimumCostPerBlock()));
                    }
                }
            }
        }
        if (end < 0) {
            return List.of();
        }
        routeCost = endCost;
        List<Road.Node> reversed = new ArrayList<>();
        for (int cell = end; cell != -1; cell = previous[cell]) {
            reversed.add(new Road.Node(grid.x(cell % grid.columns), grid.y(cell / grid.columns)));
        }
        Collections.reverse(reversed);
        if (!reversed.get(reversed.size() - 1).equals(finish)) {
            reversed.add(finish);
        }
        return reversed;
    }

    private double distanceToFinish(int x, int y) {
        return Math.hypot((double) x - finish.x(), (double) y - finish.y());
    }

    private double edgeCost(double x, double y, double endX, double endY) {
        double dx = endX - x, dy = endY - y;
        double length = Math.hypot(dx, dy);
        if (guidance.excluded(x, y, endX, endY, shoulder)) {
            return Double.POSITIVE_INFINITY;
        }
        if (length == 0) {
            return 0;
        }
        int samples = Math.max(1, (int) Math.ceil(length / 2));
        double run = length / samples;
        double offsetX = -dy / length * shoulder, offsetY = dx / length * shoulder;
        Sample previous = corridorSample(x, y, offsetX, offsetY);
        if (!Double.isFinite(previous.elevation)) {
            return Double.POSITIVE_INFINITY;
        }
        double cost = 0, gradeLimit = options.preferredGradePercent / 100.0;
        for (int i = 1; i <= samples; i++) {
            double sampleX = x + dx * i / samples, sampleY = y + dy * i / samples;
            Sample current = corridorSample(sampleX, sampleY, offsetX, offsetY);
            if (!Double.isFinite(current.elevation)) {
                return Double.POSITIVE_INFINITY;
            }
            double grade = Math.abs(current.elevation - previous.elevation) / run;
            double steep = Math.max(0, grade - gradeLimit);
            cost += run * (guidance.baseCost(sampleX, sampleY) + grade + 24 * steep * steep + current.crossSlopeCost + windingCost(sampleX, sampleY));
            previous = current;
        }
        return cost;
    }

    private Sample corridorSample(double x, double y, double offsetX, double offsetY) {
        double elevation = height((int) Math.round(x), (int) Math.round(y));
        if (!Double.isFinite(elevation)) {
            return BLOCKED;
        }
        if (shoulder < 1) {
            return new Sample(elevation, 0);
        }
        double left = height((int) Math.round(x + offsetX), (int) Math.round(y + offsetY));
        double right = height((int) Math.round(x - offsetX), (int) Math.round(y - offsetY));
        if (!Double.isFinite(left) || !Double.isFinite(right)) {
            return BLOCKED;
        }
        double steeperSide = Math.max(Math.abs(left - elevation), Math.abs(right - elevation)) / shoulder;
        return new Sample(elevation, Math.min(4, steeperSide * steeperSide));
    }

    private double height(int x, int y) {
        int tx = x >> TILE_SIZE_BITS, ty = y >> TILE_SIZE_BITS;
        if (lastTileX != tx || lastTileY != ty) {
            // DimensionSnapshot implements the Point overload and retains that key.
            lastTile = dimension.getTile(new Point(tx, ty));
            lastTileX = tx;
            lastTileY = ty;
        }
        Tile tile = lastTile;
        int localX = x & TILE_SIZE_MASK, localY = y & TILE_SIZE_MASK;
        if (tile == null || tile.getBitLayerValue(Void.INSTANCE, localX, localY)
                || tile.getBitLayerValue(NotPresent.INSTANCE, localX, localY)
                || tile.getBitLayerValue(NotPresentBlock.INSTANCE, localX, localY)
                || tile.getBitLayerValue(ReadOnly.INSTANCE, localX, localY)
                || tile.getWaterLevel(localX, localY) > tile.getIntHeight(localX, localY)) {
            return Double.NaN;
        }
        return tile.getHeight(localX, localY);
    }

    private double windingCost(double x, double y) {
        if (amplitude == 0) {
            return 0;
        }
        double dx = x - start.x(), dy = y - start.y();
        double along = dx * directionX + dy * directionY;
        double cross = dy * directionX - dx * directionY;
        double fade = Math.max(0, Math.min(1, Math.min(along, directDistance - along) / 40));
        double target = fade * amplitude * Math.sin(2 * Math.PI * along / wavelength);
        double deviation = (cross - target) / amplitude;
        // A broad, soft preference so terrain can take priority over the suggested bends.
        return Math.min(0.55, 0.30 * deviation * deviation);
    }

    private List<Road.Node> simplify(List<Road.Node> points, int step) {
        List<Road.Node> result = new ArrayList<>();
        result.add(points.get(0));
        double tolerance = Math.min(7, Math.max(2.5, step * 0.7));
        double limit = Math.max(step * 4.0, amplitude > 0 ? 56 : 192);
        int startIndex = 0;
        while (startIndex < points.size() - 1) {
            checkCancelled();
            Road.Node a = points.get(startIndex);
            int next = startIndex + 1;
            double cost = cost(a, points.get(next));
            double distance = distance(a, points.get(next));
            for (int i = next + 1; i < points.size(); i++) {
                Road.Node b = points.get(i), previous = points.get(i - 1);
                distance += distance(previous, b);
                if (distance > limit || !withinTolerance(points, startIndex, i, tolerance)) {
                    break;
                }
                cost += cost(previous, b);
                if (cost(a, b) <= cost * 1.04 + 0.5) {
                    next = i;
                }
            }
            result.add(points.get(next));
            startIndex = next;
        }
        return result;
    }

    private static boolean withinTolerance(List<Road.Node> points, int start, int end, double tolerance) {
        Road.Node a = points.get(start), b = points.get(end);
        for (int i = start + 1; i < end; i++) {
            Road.Node point = points.get(i);
            if (Line2D.ptSegDistSq(a.x(), a.y(), b.x(), b.y(), point.x(), point.y()) > tolerance * tolerance) {
                return false;
            }
        }
        return true;
    }

    private double cost(Road.Node a, Road.Node b) {
        return edgeCost(a.x(), a.y(), b.x(), b.y());
    }

    private static double distance(Road.Node a, Road.Node b) {
        return Math.hypot((double) a.x() - b.x(), (double) a.y() - b.y());
    }

    private boolean curveFits(List<Road.Node> points) {
        Road curve = new Road(points, options.width <= 64 ? options.width : 64, Terrain.STONE, true);
        for (int i = 0; i < points.size() - 1; i++) {
            checkCancelled();
            double[] coords = new double[6];
            double x = 0, y = 0, curveCost = 0;
            for (PathIterator it = curve.path(i, i + 1).getPathIterator(null, 0.3); !it.isDone(); it.next()) {
                if (it.currentSegment(coords) == PathIterator.SEG_LINETO) {
                    curveCost += edgeCost(x, y, coords[0] - 0.5, coords[1] - 0.5);
                }
                x = coords[0] - 0.5;
                y = coords[1] - 0.5;
            }
            if (curveCost > cost(points.get(i), points.get(i + 1)) * 1.15 + 1) {
                return false;
            }
        }
        return true;
    }

    private void checkCancelled() {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException();
        }
    }

    private record Visit(int cell, double cost, double estimate) implements Comparable<Visit> {
        @Override public int compareTo(Visit other) {
            int order = Double.compare(estimate, other.estimate);
            return order != 0 ? order : Double.compare(other.cost, cost);
        }
    }

    private Grid grid(int margin) {
        long left = Math.max((long) Math.min(start.x(), finish.x()) - margin, (long) dimension.getLowestX() << TILE_SIZE_BITS);
        long top = Math.max((long) Math.min(start.y(), finish.y()) - margin, (long) dimension.getLowestY() << TILE_SIZE_BITS);
        long right = Math.min((long) Math.max(start.x(), finish.x()) + margin,
                (((long) dimension.getHighestX() + 1) << TILE_SIZE_BITS) - 1);
        long bottom = Math.min((long) Math.max(start.y(), finish.y()) + margin,
                (((long) dimension.getHighestY() + 1) << TILE_SIZE_BITS) - 1);
        int step = (int) Math.max(4, (Math.max(right - left, bottom - top) + 399) / 400);
        int minX = (int) (start.x() - ((start.x() - left) / step) * step);
        int minY = (int) (start.y() - ((start.y() - top) / step) * step);
        return new Grid(minX, minY, (int) ((right - minX) / step + 1), (int) ((bottom - minY) / step + 1), step);
    }

    private record Grid(int minX, int minY, int columns, int rows, int step) {
        int cell(int x, int y) { return ((y - minY) / step) * columns + (x - minX) / step; }
        int x(int column) { return minX + column * step; }
        int y(int row) { return minY + row * step; }
    }

    private record Sample(double elevation, double crossSlopeCost) {}
    private static final Sample BLOCKED = new Sample(Double.NaN, 0);

    private final Dimension dimension;
    private final Road.Node start, finish;
    private final Options options;
    private final Guidance guidance;
    private final BooleanSupplier cancelled;
    private final double directDistance, directionX, directionY, amplitude, wavelength, shoulder;
    private double routeCost;
    private Tile lastTile;
    private int lastTileX = Integer.MIN_VALUE, lastTileY = Integer.MIN_VALUE;
}
