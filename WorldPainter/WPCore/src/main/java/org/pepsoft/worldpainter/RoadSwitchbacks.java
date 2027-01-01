package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.layers.NotPresent;
import org.pepsoft.worldpainter.layers.NotPresentBlock;
import org.pepsoft.worldpainter.layers.ReadOnly;
import org.pepsoft.worldpainter.layers.Void;

import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_MASK;

/** Surveys broad traverses between two ground-level road endpoints. */
public final class RoadSwitchbacks {
    private RoadSwitchbacks() {}

    public record Options(int gradePercent, int minimumRadius, int sidewaysReach) {
        public Options {
            if (gradePercent < 3 || gradePercent > 35 || minimumRadius < 4 || minimumRadius > 96
                    || sidewaysReach < 16 || sidewaysReach > 512) {
                throw new IllegalArgumentException("Invalid switchback settings");
            }
        }
    }

    public record Result(Road road, double length, double gradePercent, double radius,
                         double cutDepth, double fillDepth, Path2D cut, Path2D fill) {}

    public static Result plan(Dimension dimension, Road.Node start, Road.Node finish, Road.Style style,
                              Options options, BooleanSupplier cancelled) {
        double dx = (double) finish.x() - start.x(), dy = (double) finish.y() - start.y();
        double direct = Math.hypot(dx, dy);
        double groundStart = ground(dimension, start.x(), start.y());
        double groundFinish = ground(dimension, finish.x(), finish.y());
        if (direct < 2 || direct > 4096 || !Double.isFinite(groundStart) || !Double.isFinite(groundFinish)) {
            return null;
        }
        int yStart = (int) Math.round(groundStart), yFinish = (int) Math.round(groundFinish);
        double required = Math.abs(yFinish - yStart) * 100.0 / options.gradePercent;
        int radius = Math.max(options.minimumRadius, style.width() / 2 + 1);
        Result best = null;
        double bestCost = Double.POSITIVE_INFINITY;
        int maxTurns = Math.min(12, (int) (direct / Math.max(12, style.width() * 1.5)));
        for (int turns = 0; turns <= maxTurns; turns++) {
            for (int step = 1; step <= (turns == 0 ? 1 : 16); step++) {
                check(cancelled);
                double reach = turns == 0 ? 0 : step * options.sidewaysReach / 16.0;
                // The total variation gives an upper bound on the length of the ideal traverse.
                if (direct + 2 * reach * turns + 8 < required) {
                    continue;
                }
                for (int side : turns == 0 ? new int[] {1} : new int[] {1, -1}) {
                    for (int spacing : turns == 0 ? new int[] {12} : new int[] {10, 16, 24}) {
                        List<Road.Node> points = controls(start, finish, yStart, yFinish, dx, dy, direct,
                                turns, reach * side, spacing);
                        Road road = new Road(points, style.width(), style.surface(), turns > 0, style.edge(),
                                style.markings(), true, true, style.edgeWidth(), false, style.lanes(), style.markingTerrain())
                                .withDesign(new RoadDesign.Settings(RoadDesign.Roadsides.NONE, RoadDesign.Entrance.NONE,
                                        RoadDesign.Entrance.NONE, options.minimumRadius));
                        double minimum = RoadDesign.bends(road, radius).worstRadius();
                        if (minimum < radius) {
                            continue;
                        }
                        var alignment = new RoadDetail.Alignment(road.path());
                        if (alignment.length() < required - 1e-8) {
                            continue;
                        }
                        Survey survey = survey(dimension, road, cancelled);
                        if (survey == null || survey.grade > options.gradePercent + 1e-8) {
                            continue;
                        }
                        double cost = alignment.length() + 2 * survey.work + 10 * (survey.cutDepth + survey.fillDepth);
                        if (cost < bestCost) {
                            bestCost = cost;
                            best = new Result(road, alignment.length(), survey.grade, minimum, survey.cutDepth,
                                    survey.fillDepth, survey.cut, survey.fill);
                        }
                    }
                }
            }
        }
        return best;
    }

    private static List<Road.Node> controls(Road.Node start, Road.Node finish, int yStart, int yFinish,
                                            double dx, double dy, double length, int turns, double reach, int spacing) {
        List<Road.Node> points = new ArrayList<>();
        points.add(new Road.Node(start.x(), start.y(), yStart, null, null));
        if (turns > 0) {
            double estimate = length + 2 * Math.abs(reach) * turns;
            int samples = Math.max(48, (int) (estimate * 2));
            double normalX = -dy / length, normalY = dx / length, lastX = start.x(), lastY = start.y();
            double travelled = 0, next = spacing;
            for (int i = 1; i < samples; i++) {
                double t = (double) i / samples;
                double lateral = reach * Math.sin(Math.PI * turns * t);
                double x = start.x() + dx * t + normalX * lateral;
                double y = start.y() + dy * t + normalY * lateral;
                travelled += Math.hypot(x - lastX, y - lastY);
                if (travelled >= next && Math.hypot(finish.x() - x, finish.y() - y) >= spacing * 0.6) {
                    var node = new Road.Node((int) Math.round(x), (int) Math.round(y));
                    var previous = points.get(points.size() - 1);
                    if (node.x() != previous.x() || node.y() != previous.y()) {
                        points.add(node);
                    }
                    next += spacing;
                }
                lastX = x;
                lastY = y;
            }
        }
        points.add(new Road.Node(finish.x(), finish.y(), yFinish, null, null));
        return points;
    }

    private static Survey survey(Dimension dimension, Road road, BooleanSupplier cancelled) {
        var vertices = new RoadGrade(dimension, road).vertices();
        Path2D cut = new Path2D.Double(), fill = new Path2D.Double();
        double grade = 0, work = 0, cutDepth = 0, fillDepth = 0;
        int across = Math.max(1, (int) Math.ceil(road.width() / 4.0));
        for (int i = 1; i < vertices.size(); i++) {
            check(cancelled);
            var a = vertices.get(i - 1);
            var b = vertices.get(i);
            double distance = b.distance() - a.distance();
            if (distance <= 0) {
                continue;
            }
            if (!Double.isFinite(a.road()) || !Double.isFinite(b.road())) {
                return null;
            }
            grade = Math.max(grade, b.gradeFrom(a, true));
            double nx = -(b.y() - a.y()) / distance, ny = (b.x() - a.x()) / distance;
            int along = Math.max(1, (int) Math.ceil(distance));
            for (int j = 0; j <= along; j++) {
                double t = (double) j / along;
                double x = a.x() + (b.x() - a.x()) * t, y = a.y() + (b.y() - a.y()) * t;
                double height = a.road() + (b.road() - a.road()) * t;
                for (int k = -across; k <= across; k++) {
                    double offset = k * (road.width() - 1) / (2.0 * across);
                    double rise = ground(dimension, (int) Math.floor(x + offset * nx),
                            (int) Math.floor(y + offset * ny)) - height;
                    if (!Double.isFinite(rise)) {
                        return null;
                    }
                    cutDepth = Math.max(cutDepth, rise);
                    fillDepth = Math.max(fillDepth, -rise);
                    work += Math.abs(rise) * distance / ((along + 1) * (2 * across + 1));
                    if (j < along && Math.abs(rise) >= 1 && (k == 0 || Math.abs(k) == across)) {
                        Path2D marks = rise > 0 ? cut : fill;
                        marks.moveTo(x + offset * nx, y + offset * ny);
                        marks.lineTo(x + offset * nx + (b.x() - a.x()) / along,
                                y + offset * ny + (b.y() - a.y()) / along);
                    }
                }
            }
        }
        return new Survey(grade, work, cutDepth, fillDepth, cut, fill);
    }

    private static double ground(Dimension dimension, int x, int z) {
        Tile tile = dimension.getTile(x >> TILE_SIZE_BITS, z >> TILE_SIZE_BITS);
        int lx = x & TILE_SIZE_MASK, lz = z & TILE_SIZE_MASK;
        if (tile == null || tile.getBitLayerValue(Void.INSTANCE, lx, lz)
                || tile.getBitLayerValue(NotPresent.INSTANCE, lx, lz)
                || tile.getBitLayerValue(NotPresentBlock.INSTANCE, lx, lz)
                || tile.getBitLayerValue(ReadOnly.INSTANCE, lx, lz)
                || tile.getWaterLevel(lx, lz) > tile.getIntHeight(lx, lz)) {
            return Double.NaN;
        }
        return tile.getHeight(lx, lz);
    }

    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException();
        }
    }

    private record Survey(double grade, double work, double cutDepth, double fillDepth, Path2D cut, Path2D fill) {}
}
