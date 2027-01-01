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

    public record Link(int from, int to, RoadPlanner.Result route, List<Road.Node> via) {
        public Link {
            via = List.copyOf(via);
        }

        public Link(int from, int to, RoadPlanner.Result route) {
            this(from, to, route, List.of());
        }

        public boolean available() {
            return !route.points().isEmpty();
        }
    }

    public static final RoadPlanner.Result UNREACHABLE = new RoadPlanner.Result(List.of(), false, Double.POSITIVE_INFINITY);

    public static Link recalculate(Dimension dimension, List<Road.Node> points, Link link, RoadPlanner.Options options,
                                   RoadPlanner.Guidance guidance, BooleanSupplier cancelled) {
        List<Road.Node> stops = new ArrayList<>();
        stops.add(points.get(link.from));
        stops.addAll(link.via);
        stops.add(points.get(link.to));
        List<Road.Node> route = new ArrayList<>();
        double cost = 0;
        boolean curved = false;
        for (int i = 1; i < stops.size(); i++) {
            Road.Node start = stops.get(i - 1), end = stops.get(i);
            if (start.equals(end)) {
                continue;
            }
            RoadPlanner.Result part = RoadPlanner.plan(dimension, start, end, options, guidance, cancelled);
            if (part.points().isEmpty()) {
                return new Link(link.from, link.to, UNREACHABLE, link.via);
            }
            route.addAll(part.points().subList(route.isEmpty() ? 0 : 1, part.points().size()));
            cost += part.cost();
            curved = part.curved();
        }
        return new Link(link.from, link.to, route.size() > 1
                ? new RoadPlanner.Result(route, link.via.isEmpty() && curved, cost) : UNREACHABLE, link.via);
    }

    public static List<Link> plan(Dimension dimension, List<Road.Node> points, RoadPlanner.Options options,
                                  BooleanSupplier cancelled, IntConsumer searched) {
        return plan(dimension, points, options, RoadPlanner.UNCONSTRAINED, cancelled, searched);
    }

    public static List<Link> plan(Dimension dimension, List<Road.Node> points, RoadPlanner.Options options,
                                  RoadPlanner.Guidance guidance, BooleanSupplier cancelled, IntConsumer searched) {
        PriorityQueue<Candidate> queue = new PriorityQueue<>(Comparator.comparingDouble(Candidate::cost)
                .thenComparingInt(Candidate::from).thenComparingInt(Candidate::to));
        for (int i = 0; i < points.size(); i++) {
            Road.Node a = points.get(i);
            for (int j = i + 1; j < points.size(); j++) {
                Road.Node b = points.get(j);
                // Straight distance is a lower bound. Only search paths that could improve the tree.
                queue.add(new Candidate(i, j, Math.hypot((double) a.x() - b.x(), (double) a.y() - b.y()) * guidance.minimumCostPerBlock(), null));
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
                RoadPlanner.Result route = RoadPlanner.plan(dimension, points.get(edge.from), points.get(edge.to), options, guidance, cancelled);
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
        return assemble(links, style, slopes, motorway, List.of(), false);
    }

    public static List<Road> reusableRoads(List<Road> roads, Road.Style style, RoadMotorway.Options motorway) {
        return roads.stream().filter(road -> eligible(road, style, motorway)).toList();
    }

    private static boolean eligible(Road road, Road.Style style, RoadMotorway.Options motorway) {
        return RoadStructures.isSurface(road) && road.structures().ramp() == null && !road.loop() && road.segmentCount() > 0
                && java.util.Objects.equals(road.motorway(), motorway)
                && road.sections().stream().allMatch(section -> section.style().width() >= style.width());
    }

    public static List<Road> assemble(List<Link> links, Road.Style style, boolean slopes, RoadMotorway.Options motorway,
                                      List<Road> existing, boolean reuse) {
        List<Road> roads = new ArrayList<>(existing);
        Set<Integer> joinable = new HashSet<>();
        if (reuse) {
            for (int i = 0; i < existing.size(); i++) {
                if (eligible(existing.get(i), style, motorway)) {
                    joinable.add(i);
                }
            }
        }
        for (Link link : links) {
            Road source = road(link, style, slopes, motorway);
            if (link.via.isEmpty()) {
                if (reuse && entirelyReused(source, roads, joinable, existing.size())) {
                    continue;
                }
                source = trimSharedApproach(source, roads, joinable, existing.size());
                source = reversed(trimSharedApproach(reversed(source), roads, joinable, existing.size()));
            }
            joinable.add(roads.size());
            roads.add(source);
        }
        Set<Point> seen = new HashSet<>(), duplicated = new HashSet<>();
        Map<Point, UUID> shared = new HashMap<>();
        for (int i = 0; i < roads.size(); i++) {
            if (joinable.contains(i)) {
                for (Road.Node node : roads.get(i).nodes()) {
                    Point point = new Point(node.x(), node.y());
                    if (node.junction() != null) {
                        shared.putIfAbsent(point, node.junction());
                    }
                    if (!seen.add(point) && i >= existing.size()) {
                        duplicated.add(point);
                    }
                }
            }
        }
        duplicated.forEach(point -> shared.computeIfAbsent(point, ignored -> UUID.randomUUID()));
        for (int i = 0; i < roads.size(); i++) {
            if (joinable.contains(i)) {
                Road road = roads.get(i);
                roads.set(i, road.withNodes(road.nodes().stream().map(node -> {
                    UUID junction = duplicated.contains(new Point(node.x(), node.y()))
                            ? shared.get(new Point(node.x(), node.y())) : null;
                    return junction == null || node.junction() != null ? node
                            : new Road.Node(node.x(), node.y(), node.elevation(), junction, node.style(), node.details());
                }).toList()));
            }
        }
        return List.copyOf(roads);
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

    private static boolean entirelyReused(Road source, List<Road> roads, Set<Integer> joinable, int existingCount) {
        var whole = new RoadDetail.Alignment(source.path());
        int steps = Math.max(1, (int) Math.ceil(whole.length() / 2));
        for (int i = 0; i < existingCount; i++) {
            if (!joinable.contains(i)) {
                continue;
            }
            AlignedRoad candidate = new AlignedRoad(i, roads.get(i));
            int sample = 0;
            while (sample <= steps && candidate.near(whole.frame(sample / (double) steps)) != null) {
                sample++;
            }
            if (sample > steps) {
                return true;
            }
        }
        return false;
    }

    private static Road trimSharedApproach(Road source, List<Road> roads, Set<Integer> joinable, int existingCount) {
        Road.Node start = source.nodes().get(0);
        List<AlignedRoad> candidates = new ArrayList<>();
        for (int i = 0; i < roads.size(); i++) {
            if (joinable.contains(i)) {
                Road existing = roads.get(i);
                AlignedRoad aligned = new AlignedRoad(i, existing);
                if (existing.nodes().stream().anyMatch(node -> samePosition(node, start.x(), start.y()))
                        || (i < existingCount && aligned.near(new RoadDetail.Frame(start.x() + 0.5, start.y() + 0.5, 0, 0)) != null)) {
                    candidates.add(aligned);
                }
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
            // A branch can leave an existing road immediately, without a shared approach.
            for (AlignedRoad candidate : candidates) {
                if (candidate.index < existingCount) {
                    var touching = candidate.near(new RoadDetail.Frame(start.x() + 0.5, start.y() + 0.5, 0, 0));
                    if (touching != null && samePosition(start, touching.x, touching.y)) {
                        best = touching;
                        break;
                    }
                }
            }
            if (best == null) {
                return source;
            }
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
            retained.add(0, new Road.Node(junction.x(), junction.y(), junction.elevation(), junction.junction(), null));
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
