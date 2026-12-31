package org.pepsoft.worldpainter;

import java.awt.Point;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** Selects terrain-costed links and turns them into editable roads with shared junctions. */
public final class RoadNetworkPlanner {
    private RoadNetworkPlanner() {}

    public record Link(int from, int to, RoadPlanner.Result route) {}

    public static List<Link> plan(Dimension dimension, List<Road.Node> points, RoadPlanner.Options options,
                                  BooleanSupplier cancelled, IntConsumer searched) {
        PriorityQueue<Candidate> queue = new PriorityQueue<>(Comparator.comparingDouble(Candidate::cost)
                .thenComparingInt(Candidate::from).thenComparingInt(Candidate::to));
        for (int i = 0; i < points.size(); i++) {
            Road.Node a = points.get(i);
            for (int j = i + 1; j < points.size(); j++) {
                Road.Node b = points.get(j);
                // Straight distance is a lower bound. Only search paths that could improve the tree.
                queue.add(new Candidate(i, j, Math.hypot((double) a.x() - b.x(), (double) a.y() - b.y()), null));
            }
        }
        Components groups = new Components(points.size());
        List<Link> selected = new ArrayList<>();
        int searches = 0;
        while (!queue.isEmpty() && groups.count > 1) {
            if (cancelled.getAsBoolean()) {
                throw new CancellationException();
            }
            Candidate edge = queue.remove();
            if (groups.root(edge.from) == groups.root(edge.to)) {
                continue;
            }
            if (edge.route == null) {
                RoadPlanner.Result route = RoadPlanner.plan(dimension, points.get(edge.from), points.get(edge.to), options, cancelled);
                searched.accept(++searches);
                if (!route.points().isEmpty()) {
                    queue.add(new Candidate(edge.from, edge.to, route.cost(), route));
                }
            } else {
                groups.join(edge.from, edge.to);
                selected.add(new Link(edge.from, edge.to, edge.route));
            }
        }
        return List.copyOf(selected);
    }

    public static int groups(int pointCount, List<Link> links) {
        Components groups = new Components(pointCount);
        for (Link link : links) {
            groups.join(link.from, link.to);
        }
        return groups.count;
    }

    /**
     * Rebuilds the selected links from scratch. Dropping a link in preview cannot leave
     * an enabled link depending on a removed trunk.
     */
    public static List<Road> assemble(List<Link> links, Road.Style style, boolean slopes, RoadMotorway.Options motorway) {
        List<Road> roads = new ArrayList<>();
        for (Link link : links) {
            Road source = road(link, style, slopes, motorway);
            source = trimSharedApproach(source, roads);
            source = reversed(trimSharedApproach(reversed(source), roads));
            roads.add(source);
        }
        Set<Point> seen = new HashSet<>();
        Map<Point, UUID> shared = new HashMap<>();
        for (Road road : roads) {
            for (Road.Node node : road.nodes()) {
                Point point = new Point(node.x(), node.y());
                if (!seen.add(point)) {
                    shared.computeIfAbsent(point, ignored -> UUID.randomUUID());
                }
            }
        }
        return roads.stream().map(road -> road.withNodes(road.nodes().stream().map(node -> {
            UUID junction = shared.get(new Point(node.x(), node.y()));
            return junction == null ? node : new Road.Node(node.x(), node.y(), node.elevation(), junction, node.style(), node.details());
        }).toList())).toList();
    }

    public static Road road(Link link, Road.Style style, boolean slopes, RoadMotorway.Options motorway) {
        return new Road(link.route.points(), style.width(), style.surface(), link.route.curved(), style.edge(),
                style.markings(), true, slopes, style.edgeWidth(), false, style.lanes(), style.markingTerrain(), null, motorway);
    }

    private static Road reversed(Road road) {
        List<Road.Node> reversed = new ArrayList<>(road.nodes());
        Collections.reverse(reversed);
        return road.withNodes(reversed);
    }

    private static Road trimSharedApproach(Road source, List<Road> roads) {
        Road.Node start = source.nodes().get(0);
        List<AlignedRoad> candidates = new ArrayList<>();
        for (int i = 0; i < roads.size(); i++) {
            Road existing = roads.get(i);
            if (existing.nodes().stream().anyMatch(node -> node.x() == start.x() && node.y() == start.y())) {
                candidates.add(new AlignedRoad(i, existing));
            }
        }
        if (candidates.isEmpty()) {
            return source;
        }
        double longest = MIN_SHARED_LENGTH;
        Match best = null;
        int sourceSegment = 0;
        for (AlignedRoad candidate : candidates) {
            double distance = 0;
            boolean diverged = false;
            for (int segment = 0; segment < source.segmentCount() && !diverged; segment++) {
                RoadDetail.Alignment approach = new RoadDetail.Alignment(source.path(segment, segment + 1));
                int steps = Math.max(1, (int) Math.ceil(approach.length() / 2));
                for (int i = 1; i <= steps; i++) {
                    if (segment == source.segmentCount() - 1 && i == steps) {
                        break; // Always keep the destination point.
                    }
                    double fraction = i / (double) steps;
                    double run = distance + approach.length() * fraction;
                    if (run > SHARED_SEARCH_DISTANCE) {
                        diverged = true;
                        break;
                    }
                    RoadDetail.Frame sample = approach.frame(fraction);
                    Match match = candidate.near(sample);
                    if (match == null) {
                        diverged = true;
                        break;
                    }
                    if (run >= longest) {
                        longest = run;
                        best = match;
                        sourceSegment = segment;
                    }
                }
                distance += approach.length();
            }
        }
        if (best == null) {
            return source;
        }

        Road existing = roads.get(best.road);
        Road split = existing.insertPoint(best.segment, best.fraction);
        int point = best.segment;
        if (split != existing || !samePosition(existing.nodes().get(point), best.x, best.y)) {
            point++;
        }
        Road.Node junction = split.nodes().get(point);
        List<Road.Node> retained = new ArrayList<>(source.nodes().subList(sourceSegment + 1, source.nodes().size()));
        if (!samePosition(retained.get(0), junction.x(), junction.y())) {
            retained.add(0, junction);
        }
        if (retained.size() < 2) {
            return source;
        }
        roads.set(best.road, split);
        return source.withNodes(retained);
    }

    private static boolean samePosition(Road.Node node, int x, int y) {
        return node.x() == x && node.y() == y;
    }

    private record Candidate(int from, int to, double cost, RoadPlanner.Result route) {}
    private record Match(int road, int segment, double fraction, int x, int y) {}

    private static final class AlignedRoad {
        AlignedRoad(int index, Road road) {
            this.index = index;
            for (int i = 0; i < road.segmentCount(); i++) {
                var path = road.path(i, i + 1);
                var bounds = path.getBounds2D();
                double margin = SHARED_TOLERANCE;
                segments.add(new AlignedSegment(new RoadDetail.Alignment(path), new Rectangle2D.Double(
                        bounds.getX() - margin, bounds.getY() - margin, bounds.getWidth() + 2 * margin, bounds.getHeight() + 2 * margin)));
            }
        }

        Match near(RoadDetail.Frame point) {
            Match result = null;
            double distance = SHARED_TOLERANCE * SHARED_TOLERANCE;
            for (int i = 0; i < segments.size(); i++) {
                AlignedSegment segment = segments.get(i);
                if (!segment.bounds.contains(point.x(), point.y())) {
                    continue;
                }
                RoadDetail.Projection projection = segment.alignment.project(point.x(), point.y());
                if (projection.distanceSquared() <= distance) {
                    var frame = segment.alignment.frame(projection.fraction());
                    distance = projection.distanceSquared();
                    result = new Match(index, i, projection.fraction(), (int) Math.floor(frame.x()), (int) Math.floor(frame.y()));
                }
            }
            return result;
        }

        private final int index;
        private final List<AlignedSegment> segments = new ArrayList<>();
    }

    private record AlignedSegment(RoadDetail.Alignment alignment, Rectangle2D bounds) {}

    private static final class Components {
        Components(int size) {
            count = size;
            parent = new int[size];
            for (int i = 0; i < size; i++) {
                parent[i] = i;
            }
        }

        int root(int node) {
            while (node != parent[node]) {
                parent[node] = parent[parent[node]];
                node = parent[node];
            }
            return node;
        }

        void join(int a, int b) {
            int from = root(a), to = root(b);
            if (from != to) {
                parent[to] = from;
                count--;
            }
        }

        private int count;
        private final int[] parent;
    }

    private static final double SHARED_TOLERANCE = 1.25, MIN_SHARED_LENGTH = 8, SHARED_SEARCH_DISTANCE = 512;
}
