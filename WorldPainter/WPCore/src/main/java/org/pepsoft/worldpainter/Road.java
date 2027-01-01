package org.pepsoft.worldpainter;

import org.pepsoft.util.AttributeKey;
import org.pepsoft.util.Immutable;

import java.awt.BasicStroke;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Area;
import java.util.UUID;
import java.util.ArrayList;
import java.io.Serializable;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.IntSummaryStatistics;
import java.util.Set;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;

/** Editable centreline in block coordinates. Replacing a road is one undoable edit. */
public record Road(List<Node> nodes, int width, Terrain surface, boolean curved, Terrain edge, boolean markings, boolean smooth, boolean slopes, int edgeWidth, boolean loop, int lanes, Terrain markingTerrain, RoadTunnel.Options tunnel, RoadMotorway.Options motorway, RoadStructures.Options structures, RoadDesign.Settings design) implements Serializable, Immutable {
    public Road {
        nodes = List.copyOf(nodes);
        design = design == null ? RoadDesign.Settings.DEFAULT : design;
        structures = structures == null ? RoadStructures.Options.DEFAULT : structures;
        edgeWidth = edgeWidth == 0 ? 1 : edgeWidth;
        lanes = lanes == 0 ? (markings ? 2 : 1) : lanes;
        markingTerrain = markingTerrain == null ? MARKING_TERRAIN : markingTerrain;
        if ((loop && (tunnel != null || motorway != null)) || (tunnel != null && motorway != null) || nodes.size() < (loop ? 3 : 1) || width < 1 || width > 64 || surface == null || edgeWidth < 1 || edgeWidth > 8 || lanes < 1 || lanes > 8) {
            throw new IllegalArgumentException("Invalid road");
        }
    }

    public Road(List<Node> nodes, int width, Terrain surface, boolean curved, Terrain edge, boolean markings,
                boolean smooth, boolean slopes, int edgeWidth, boolean loop, int lanes, Terrain markingTerrain,
                RoadTunnel.Options tunnel, RoadMotorway.Options motorway, RoadStructures.Options structures) {
        this(nodes, width, surface, curved, edge, markings, smooth, slopes, edgeWidth, loop, lanes,
                markingTerrain, tunnel, motorway, structures, RoadDesign.Settings.DEFAULT);
    }

    public Road withDesign(RoadDesign.Settings settings) {
        return new Road(nodes, width, surface, curved, edge, markings, smooth, slopes, edgeWidth, loop, lanes,
                markingTerrain, tunnel, motorway, structures, settings);
    }

    public Road(List<Node> nodes, int width, Terrain surface, boolean curved) {
        this(nodes, width, surface, curved, null, false, false);
    }

    public Road(List<Node> nodes, int width, Terrain surface, boolean curved, Terrain edge, boolean markings, boolean smooth) {
        this(nodes, width, surface, curved, edge, markings, smooth, false, 1);
    }

    public Road(List<Node> nodes, int width, Terrain surface, boolean curved, Terrain edge, boolean markings,
                boolean smooth, boolean slopes, int edgeWidth) {
        this(nodes, width, surface, curved, edge, markings, smooth, slopes, edgeWidth, false);
    }

    public Road(List<Node> nodes, int width, Terrain surface, boolean curved, Terrain edge, boolean markings,
                boolean smooth, boolean slopes, int edgeWidth, boolean loop) {
        this(nodes, width, surface, curved, edge, markings, smooth, slopes, edgeWidth, loop, 0, null);
    }

    public Road(List<Node> nodes, int width, Terrain surface, boolean curved, Terrain edge, boolean markings,
                boolean smooth, boolean slopes, int edgeWidth, boolean loop, int lanes, Terrain markingTerrain) {
        this(nodes, width, surface, curved, edge, markings, smooth, slopes, edgeWidth, loop, lanes, markingTerrain, null);
    }

    public Road(List<Node> nodes, int width, Terrain surface, boolean curved, Terrain edge, boolean markings,
                boolean smooth, boolean slopes, int edgeWidth, boolean loop, int lanes, Terrain markingTerrain,
                RoadTunnel.Options tunnel) {
        this(nodes, width, surface, curved, edge, markings, smooth, slopes, edgeWidth, loop, lanes, markingTerrain, tunnel, null);
    }

    public Road(List<Node> nodes, int width, Terrain surface, boolean curved, Terrain edge, boolean markings,
                boolean smooth, boolean slopes, int edgeWidth, boolean loop, int lanes, Terrain markingTerrain,
                RoadTunnel.Options tunnel, RoadMotorway.Options motorway) {
        this(nodes, width, surface, curved, edge, markings, smooth, slopes, edgeWidth, loop, lanes, markingTerrain, tunnel,
                motorway, RoadStructures.Options.DEFAULT);
    }

    public Road withStructures(RoadStructures.Options options) {
        return new Road(nodes, width, surface, curved, edge, markings, smooth, slopes, edgeWidth, loop, lanes,
                markingTerrain, tunnel, motorway, options, design);
    }

    public Road withSlopes(boolean enabled) {
        return new Road(nodes, width, surface, curved, edge, markings, smooth, enabled, edgeWidth, loop, lanes,
                markingTerrain, tunnel, motorway, structures, design);
    }

    public Road withGeometry(List<Node> points, boolean curves) {
        return new Road(points, width, surface, curves, edge, markings, smooth, slopes, edgeWidth, loop, lanes,
                markingTerrain, tunnel, motorway, structures, design);
    }

    public Road withMotorway(RoadMotorway.Options options, Style style) {
        return new Road(nodes, style.width, style.surface, curved, style.edge, style.markings, smooth, slopes,
                style.edgeWidth, loop, style.lanes, style.markingTerrain, tunnel, options, structures, design);
    }

    public Road withTunnel(RoadTunnel.Options options) {
        return new Road(nodes, width, surface, curved, edge, markings, smooth, slopes, edgeWidth, loop, lanes, markingTerrain, options, motorway, structures, design);
    }

    public static Road roundabout(int x, int y, int radius, Style style, boolean smooth, boolean slopes) {
        List<Node> points = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            double angle = i * Math.PI / 8;
            points.add(new Node(x + (int) Math.round(radius * Math.cos(angle)), y + (int) Math.round(radius * Math.sin(angle))));
        }
        return new Road(points, style.width, style.surface, true, style.edge, false, smooth, slopes, style.edgeWidth, true, style.lanes, style.markingTerrain);
    }

    public int segmentCount() {
        return loop ? nodes.size() : nodes.size() - 1;
    }

    public Node nodeAt(int index) {
        return nodes.get(loop ? Math.floorMod(index, nodes.size()) : Math.max(0, Math.min(nodes.size() - 1, index)));
    }

    /** A point can pin the elevation, link to other roads, and style its outgoing segment. */
    public record Node(int x, int y, Integer elevation, UUID junction, Style style, List<RoadDetail> details) implements Serializable {
        public Node {
            details = details == null ? List.of() : List.copyOf(details);
        }

        public Node(int x, int y, Integer elevation, UUID junction, Style style) {
            this(x, y, elevation, junction, style, List.of());
        }

        public Node withDetails(List<RoadDetail> details) {
            return new Node(x, y, elevation, junction, style, details);
        }

        public Node(int x, int y) {
            this(x, y, null, null, null);
        }

        public Node at(int x, int y) {
            return new Node(x, y, elevation, junction, style, details);
        }
    }

    public record Style(int width, Terrain surface, Terrain edge, boolean markings, int edgeWidth, int lanes, Terrain markingTerrain, RoadDesign.Roadsides roadsides) implements Serializable {
        public Style {
            lanes = lanes == 0 ? (markings ? 2 : 1) : lanes;
            markingTerrain = markingTerrain == null ? MARKING_TERRAIN : markingTerrain;
            if (width < 1 || width > 64 || surface == null || edgeWidth < 1 || edgeWidth > 8 || lanes < 1 || lanes > 8) {
                throw new IllegalArgumentException("Invalid road style");
            }
        }

        public Style(int width, Terrain surface, Terrain edge, boolean markings, int edgeWidth,
                     int lanes, Terrain markingTerrain) {
            this(width, surface, edge, markings, edgeWidth, lanes, markingTerrain, null);
        }

        public Style withRoadsides(RoadDesign.Roadsides settings) {
            return new Style(width, surface, edge, markings, edgeWidth, lanes, markingTerrain, settings);
        }

        public Style(int width, Terrain surface, Terrain edge, boolean markings, int edgeWidth) {
            this(width, surface, edge, markings, edgeWidth, 0, null);
        }

        public int pavedWidth() {
            return width - 2 * (edge == null ? 0 : Math.min(edgeWidth, (width - 1) / 2));
        }
    }

    public Style defaultStyle() {
        return new Style(width, surface, edge, markings, edgeWidth, lanes, markingTerrain, inheritedRoadsides());
    }

    public Road withNodes(List<Node> points) {
        return withGeometry(points, curved);
    }

    /**
     * Inserts a block-aligned point and projects existing details onto the replacement sections
     * so a click does not redistribute markings by segment length.
     */
    public Road insertPoint(int segment, double fraction) {
        RoadDetail.Alignment old = new RoadDetail.Alignment(path(segment, segment + 1));
        RoadDetail.Frame frame = old.frame(fraction);
        int x = (int) Math.floor(frame.x()), y = (int) Math.floor(frame.y());
        Node start = nodeAt(segment), end = nodeAt(segment + 1);
        if ((x == start.x && y == start.y) || (x == end.x && y == end.y)) {
            return this;
        }
        List<Node> points = new ArrayList<>(nodes);
        points.set(segment, start.withDetails(List.of()));
        points.add(segment + 1, new Node(x, y, null, null, start.style));
        Road split = withNodes(points);
        RoadDetail.Alignment before = new RoadDetail.Alignment(split.path(segment, segment + 1));
        RoadDetail.Alignment after = new RoadDetail.Alignment(split.path(segment + 1, segment + 2));
        List<RoadDetail> earlier = new ArrayList<>(), later = new ArrayList<>();
        for (RoadDetail detail : start.details) {
            RoadDetail.Frame location = old.frame(detail.fraction());
            if (detail.fraction() < fraction) {
                earlier.add(detail.at(before.project(location.x(), location.y()).fraction()));
            } else {
                later.add(detail.at(after.project(location.x(), location.y()).fraction()));
            }
        }
        points.set(segment, start.withDetails(earlier));
        points.set(segment + 1, points.get(segment + 1).withDetails(later));

        // Inserting into a Catmull–Rom spline also changes its two neighbouring cubics.
        if (curved) {
            reprojectDetails(points, split, segment - 1, segment - 1);
            reprojectDetails(points, split, segment + 1, segment + 2);
        }
        return withNodes(points);
    }

    private void reprojectDetails(List<Node> points, Road split, int previousSegment, int newSegment) {
        if (loop) {
            previousSegment = Math.floorMod(previousSegment, segmentCount());
            newSegment = Math.floorMod(newSegment, split.segmentCount());
        } else if (previousSegment < 0 || previousSegment >= segmentCount()) {
            return;
        }
        Node old = nodes.get(previousSegment);
        if (old.details.isEmpty()) {
            return;
        }
        RoadDetail.Alignment previous = new RoadDetail.Alignment(path(previousSegment, previousSegment + 1));
        RoadDetail.Alignment updated = new RoadDetail.Alignment(split.path(newSegment, newSegment + 1));
        List<RoadDetail> projected = old.details.stream().map(detail -> {
            RoadDetail.Frame location = previous.frame(detail.fraction());
            return detail.at(updated.project(location.x(), location.y()).fraction());
        }).toList();
        points.set(newSegment, points.get(newSegment).withDetails(projected));
    }

    public Road translate(int dx, int dy) {
        return withNodes(nodes.stream().map(node -> node.at(node.x + dx, node.y + dy)).toList());
    }

    public double radius() {
        Point2D.Double centre = ringCentre();
        return nodes.stream().mapToDouble(node -> centre.distance(node.x, node.y)).max().orElseThrow();
    }

    public Road resizeRoundabout(int radius) {
        if (!loop) {
            throw new IllegalStateException("Expected a roundabout");
        }
        Point2D.Double centre = ringCentre();
        int maxWidth = Math.max(width, nodes.stream().map(Node::style).filter(Objects::nonNull)
                .mapToInt(Style::width).max().orElse(0));
        double current = radius();
        if (current == 0) {
            return this;
        }
        double scale = Math.max(radius, (maxWidth + 1) / 2 + 3) / current;
        return withNodes(nodes.stream().map(node -> node.at(
                (int) Math.round(centre.x + (node.x - centre.x) * scale),
                (int) Math.round(centre.y + (node.y - centre.y) * scale))).toList());
    }

    private Point2D.Double ringCentre() {
        IntSummaryStatistics x = nodes.stream().mapToInt(Node::x).summaryStatistics();
        IntSummaryStatistics y = nodes.stream().mapToInt(Node::y).summaryStatistics();
        return new Point2D.Double((x.getMin() + (double) x.getMax()) / 2, (y.getMin() + (double) y.getMax()) / 2);
    }

    /** Replaces a road and updates every shared junction in the same edit. */
    public static List<Road> replaceLinked(List<Road> roads, int index, Road replacement) {
        Map<UUID, Node> junctions = new HashMap<>();
        Road original = roads.get(index);
        for (int i = 0; i < replacement.nodes.size(); i++) {
            Node node = replacement.nodes.get(i);
            if (node.junction != null && !node.equals(original.nodes.get(i))) {
                junctions.put(node.junction, node);
            }
        }
        List<Road> edited = new ArrayList<>(roads);
        edited.set(index, replacement);
        if (!junctions.isEmpty()) {
            for (int i = 0; i < edited.size(); i++) {
                Road other = edited.get(i);
                List<Node> points = other.nodes.stream().map(node -> {
                    Node junction = junctions.get(node.junction);
                    return junction != null ? new Node(junction.x, junction.y, junction.elevation,
                            node.junction, node.style, node.details) : node;
                }).toList();
                if (!points.equals(other.nodes)) {
                    edited.set(i, other.withNodes(points));
                }
            }
        }
        return edited;
    }

    /** Slides a shared entrance along its roundabout and moves every approach using that junction. */
    public static List<Road> slideRoundaboutEntrance(List<Road> roads, UUID junction, double x, double y) {
        if (junction == null) {
            return null;
        }
        for (int i = 0; i < roads.size(); i++) {
            Road ring = roads.get(i);
            if (!ring.loop) {
                continue;
            }
            int oldIndex = -1;
            for (int j = 0; j < ring.nodes.size(); j++) {
                if (junction.equals(ring.nodes.get(j).junction)) {
                    oldIndex = j;
                    break;
                }
            }
            if (oldIndex < 0) {
                continue;
            }
            int segment = 0;
            RoadDetail.Projection nearest = null;
            for (int j = 0; j < ring.segmentCount(); j++) {
                var projection = new RoadDetail.Alignment(ring.path(j, j + 1)).project(x, y);
                if (nearest == null || projection.distanceSquared() < nearest.distanceSquared()) {
                    nearest = projection;
                    segment = j;
                }
            }
            Road split = ring.insertPoint(segment, nearest.fraction());
            var frame = new RoadDetail.Alignment(ring.path(segment, segment + 1)).frame(nearest.fraction());
            Node start = ring.nodeAt(segment);
            int next = (segment + 1) % split.nodes.size();
            int targetIndex = split == ring && start.x == (int) Math.floor(frame.x())
                    && start.y == (int) Math.floor(frame.y()) ? segment : next;
            Node target = split.nodes.get(targetIndex);
            if (target.junction != null) {
                return roads;
            }
            int formerIndex = split != ring && oldIndex > segment ? oldIndex + 1 : oldIndex;
            Node former = split.nodes.get(formerIndex);
            List<Node> ringNodes = new ArrayList<>(split.nodes);
            ringNodes.set(formerIndex, new Node(former.x, former.y, former.elevation, null, former.style, former.details));
            Integer elevation = target.elevation != null ? target.elevation : former.elevation;
            ringNodes.set(targetIndex, new Node(target.x, target.y, elevation, junction, target.style, target.details));
            List<Road> edited = new ArrayList<>(roads);
            edited.set(i, split.withNodes(ringNodes));
            for (int j = 0; j < edited.size(); j++) {
                if (j != i) {
                    Road approach = edited.get(j);
                    List<Node> points = approach.nodes.stream().map(node -> junction.equals(node.junction)
                            ? new Node(target.x, target.y, elevation, junction, node.style, node.details) : node).toList();
                    if (!points.equals(approach.nodes)) {
                        edited.set(j, approach.withNodes(points));
                    }
                }
            }
            return edited;
        }
        return null;
    }

    public Path2D.Double path() {
        return path(0, segmentCount());
    }

    public Path2D.Double path(int first, int last) {
        Path2D.Double path = new Path2D.Double();
        path.moveTo(nodes.get(first).x + 0.5, nodes.get(first).y + 0.5);
        for (int i = first + 1; i <= last; i++) {
            Node a = nodeAt(i - 1), b = nodeAt(i);
            if (curved && nodes.size() > 2) {
                // Catmull-Rom converted to cubic Bezier segments through the handles.
                Node prev = nodeAt(i - 2);
                Node next = nodeAt(i + 1);
                path.curveTo(a.x + 0.5 + (b.x - prev.x) / 6.0, a.y + 0.5 + (b.y - prev.y) / 6.0,
                        b.x + 0.5 - (next.x - a.x) / 6.0, b.y + 0.5 - (next.y - a.y) / 6.0,
                        b.x + 0.5, b.y + 0.5);
            } else {
                path.lineTo(b.x + 0.5, b.y + 0.5);
            }
        }
        if (loop && first == 0 && last == segmentCount()) {
            path.closePath();
        }
        return path;
    }

    public BasicStroke stroke() {
        return new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    }

    public List<Section> sections() {
        List<Section> sections = new ArrayList<>();
        int first = 0;
        while (first < segmentCount()) {
            Style style = styleAt(first);
            int last = first + 1;
            while (last < segmentCount() && style.equals(styleAt(last))) {
                last++;
            }
            Path2D path = path(first, last);
            if (motorway != null) {
                sections.add(RoadMotorway.section(path, style, motorway));
            } else {
                Shape outer = outline(path, style.width);
                Shape inner = style.pavedWidth() < style.width ? outline(path, style.pavedWidth()) : outer;
                Shape centre = style.markings && style.lanes > 1 ? laneMarkings(path, style) : null;
                sections.add(new Section(path, style, outer, inner, centre, null, null, style.width));
            }
            first = last;
        }
        return sections;
    }

    public List<RoadDetail.Geometry> detailGeometry() {
        List<RoadDetail.Geometry> result = new ArrayList<>();
        if (motorway != null || nodes.stream().noneMatch(node -> !node.details.isEmpty())) {
            return result;
        }
        Area carriageway = new Area();
        for (Section section : sections()) {
            carriageway.add(new Area(section.inner));
        }
        for (int i = 0; i < segmentCount(); i++) {
            if (!nodes.get(i).details.isEmpty()) {
                RoadDetail.Alignment alignment = new RoadDetail.Alignment(path(i, i + 1));
                for (RoadDetail detail : nodes.get(i).details) {
                    result.add(detail.geometry(alignment, styleAt(i)).clipMarkings(carriageway));
                }
            }
        }
        return result;
    }

    public Style styleAt(int index) {
        Style style = nodes.get(index).style;
        return style == null ? defaultStyle()
                : style.roadsides() == null && inheritedRoadsides() != null ? style.withRoadsides(inheritedRoadsides()) : style;
    }

    private RoadDesign.Roadsides inheritedRoadsides() {
        return design.roadsides().equals(RoadDesign.Roadsides.NONE) ? null : design.roadsides();
    }

    private static Shape outline(Path2D path, float width) {
        return new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(path);
    }

    private static Shape laneMarkings(Path2D path, Style style) {
        Area stripes = new Area();
        double spacing = (double) style.pavedWidth() / style.lanes;
        for (int i = style.lanes % 2; i < style.lanes; i += 2) {
            // The difference between two symmetric strokes gives the two matching dividers.
            float diameter = (float) (i * spacing);
            Area pair = new Area(dashed(path, diameter + 1));
            if (diameter > 1) {
                pair.subtract(new Area(dashed(path, diameter - 1)));
            }
            stripes.add(pair);
        }
        return stripes;
    }

    private static Shape dashed(Path2D path, float width) {
        return new BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND,
                10, new float[] {3, 5}, 0).createStrokedShape(path);
    }

    public record Section(Path2D path, Style style, Shape outer, Shape inner, Shape centre,
                          Shape median, Terrain medianTerrain, int totalWidth) {}

    /** At-grade crossings use the overlapping roadway as unmarked pavement. */
    public static List<Area> crossings(List<List<Section>> networks) {
        List<Area> overlaps = new ArrayList<>(networks.size());
        for (int i = 0; i < networks.size(); i++) {
            overlaps.add(new Area());
        }
        for (int i = 0; i < networks.size(); i++) {
            for (int j = 0; j < i; j++) {
                for (Section a : networks.get(i)) {
                    for (Section b : networks.get(j)) {
                        if (a.outer.getBounds2D().intersects(b.outer.getBounds2D())) {
                            Area overlap = new Area(a.outer);
                            overlap.intersect(new Area(b.outer));
                            overlaps.get(i).add(overlap);
                            overlaps.get(j).add(overlap);
                        }
                    }
                }
            }
        }
        return overlaps;
    }

    /** Called inside the exporter's temporary changes, after applying combined layers. */
    public static void applyForExport(Dimension dimension, Set<Point> selection) {
        List<Road> original = dimension.getAttribute(ROADS);
        if (original.isEmpty()) {
            return;
        }
        RoadRamp.Layout layout = RoadRamp.layout(original);
        List<Road> roads = layout.roads();
        List<List<Section>> sections = layout.sections();
        List<Area> crossings = layout.crossings();
        List<RoadGrade> profiles = new ArrayList<>(roads.size());
        for (Road road : roads) {
            profiles.add(RoadStructures.isSurface(road) && road.graded() ? new RoadGrade(dimension, road) : null);
        }
        Set<Point> tiles = selection != null ? selection : dimension.getTileCoords();
        Area pavement = new Area();
        if (roads.stream().anyMatch(Road::slopes)) {
            for (int i = 0; i < sections.size(); i++) {
                List<Section> route = sections.get(i);
                for (Section section : route) {
                    pavement.add(new Area(section.outer));
                }
                if (RoadDesign.hasWalls(roads.get(i))) {
                    for (RoadDesign.WallRun wall : RoadDesign.walls(route)) {
                        pavement.add(new Area(wall.shape()));
                    }
                }
            }
        }
        // Blend the shoulders before painting any roadway so nearby slopes cannot overwrite the roadbed.
        for (int i = 0; i < roads.size(); i++) {
            if (roads.get(i).slopes && profiles.get(i) != null) {
                for (Section section : sections.get(i)) {
                    if (section != layout.tapers().get(i)) {
                        applySection(dimension, tiles, section, crossings.get(i), profiles.get(i), pavement, RoadDesign.supportsWalls(roads.get(i)));
                    }
                }
            }
        }
        for (int i = 0; i < roads.size(); i++) {
            for (Section section : sections.get(i)) {
                applySection(dimension, tiles, section, crossings.get(i), section == layout.tapers().get(i) ? null : profiles.get(i), null, false);
            }
        }
        if (roads.stream().anyMatch(road -> !road.design.roadsides().equals(RoadDesign.Roadsides.NONE)
                || road.nodes.stream().anyMatch(node -> node.style != null && node.style.roadsides != null))) {
            for (List<Section> route : sections) {
                for (Section section : route) {
                    pavement.add(new Area(section.outer));
                }
            }
            for (int i = 0; i < roads.size(); i++) {
                if (roads.get(i).structures.ramp() == null) {
                    for (RoadDesign.Strip strip : RoadDesign.strips(sections.get(i))) {
                        Area stripArea = new Area(strip.shape());
                        stripArea.subtract(pavement);
                        applyStrip(dimension, tiles, stripArea, strip.band(), profiles.get(i));
                        pavement.add(stripArea);
                    }
                }
            }
        }
        // Draw markings and paved pull-outs on top of the carriageway.
        for (int i = 0; i < roads.size(); i++) {
            if (RoadStructures.isSurface(roads.get(i))) {
                for (RoadDetail.Geometry detail : roads.get(i).detailGeometry()) {
                    applyDetail(dimension, tiles, detail, profiles.get(i));
                }
                for (RoadDetail.Geometry detail : RoadDesign.markings(layout, i)) {
                    applyDetail(dimension, tiles, detail, profiles.get(i));
                }
            }
        }
    }

    private static void applyStrip(Dimension dimension, Set<Point> tiles, Area shape, RoadDesign.Band band,
                                   RoadGrade profile) {
        Rectangle bounds = shape.getBounds();
        Terrain material = configured(band.terrain(), Terrain.GRASS);
        for (Point coords : tiles) {
            int x0 = coords.x << TILE_SIZE_BITS, y0 = coords.y << TILE_SIZE_BITS;
            if (!shape.intersects(x0, y0, TILE_SIZE, TILE_SIZE)) {
                continue;
            }
            Tile tile = dimension.getTileForEditing(coords);
            if (tile == null) {
                continue;
            }
            List<RoadGrade.Segment> grade = profile == null ? List.of() : profile.segmentsNear(x0, y0, TILE_SIZE, 80);
            tile.inhibitEvents();
            try {
                for (int y = Math.max(y0, bounds.y); y < Math.min(y0 + TILE_SIZE, bounds.y + bounds.height); y++) {
                    for (int x = Math.max(x0, bounds.x); x < Math.min(x0 + TILE_SIZE, bounds.x + bounds.width); x++) {
                        if (shape.contains(x + 0.5, y + 0.5)) {
                            int lx = x - x0, ly = y - y0;
                            tile.setTerrain(lx, ly, material);
                            RoadGrade.Projection projected = RoadGrade.project(grade, x + 0.5, y + 0.5);
                            double height = projected != null ? projected.height() : tile.getHeight(lx, ly);
                            tile.setHeight(lx, ly, (float) Math.max(dimension.getMinHeight(),
                                    Math.min(dimension.getMaxHeight() - 1, height + band.rise())));
                        }
                    }
                }
            } finally {
                tile.releaseEvents();
            }
        }
    }

    private static void applyDetail(Dimension dimension, Set<Point> tiles, RoadDetail.Geometry detail, RoadGrade grade) {
        Shape pavement = detail.pavement(), markings = detail.markings();
        Rectangle bounds = pavement != null ? pavement.getBounds() : markings.getBounds();
        RoadGrade.Projection projection = grade != null && pavement != null
                ? grade.project(detail.anchor().x, detail.anchor().y) : null;
        float elevation = projection != null ? (float) projection.height()
                : dimension.getHeightAt((int) Math.floor(detail.anchor().x), (int) Math.floor(detail.anchor().y));
        for (Point coords : tiles) {
            int x0 = coords.x << TILE_SIZE_BITS, y0 = coords.y << TILE_SIZE_BITS;
            if (!bounds.intersects(x0, y0, TILE_SIZE, TILE_SIZE)) {
                continue;
            }
            Tile tile = dimension.getTileForEditing(coords);
            if (tile == null) {
                continue;
            }
            tile.inhibitEvents();
            try {
                for (int y = Math.max(y0, bounds.y); y < Math.min(y0 + TILE_SIZE, bounds.y + bounds.height); y++) {
                    for (int x = Math.max(x0, bounds.x); x < Math.min(x0 + TILE_SIZE, bounds.x + bounds.width); x++) {
                        double px = x + 0.5, py = y + 0.5;
                        boolean marked = markings.contains(px, py);
                        boolean paved = pavement != null && pavement.contains(px, py);
                        if (marked || paved) {
                            tile.setTerrain(x - x0, y - y0, marked ? configured(detail.markingTerrain(), MARKING_TERRAIN) : configured(detail.surface(), Terrain.STONE));
                            if (paved && elevation != -Float.MAX_VALUE) {
                                tile.setHeight(x - x0, y - y0, elevation);
                            }
                        }
                    }
                }
            } finally {
                tile.releaseEvents();
            }
        }
    }

    public boolean graded() {
        return nodes.size() > 1 && (tunnel != null || smooth || RoadDesign.hasWalls(this) || nodes.stream().anyMatch(node -> node.elevation != null || node.junction != null));
    }

    private static void applySection(Dimension dimension, Set<Point> tiles, Section section, Area crossing,
                                     RoadGrade profile, Area pavement, boolean supportsWalls) {
        boolean slopes = pavement != null;
        float width = section.totalWidth;
        RoadDesign.Roadsides roadsides = section.style.roadsides;
        boolean asymmetric = slopes && supportsWalls && roadsides != null && roadsides.hasWalls();
        int vergeWidth = asymmetric ? Math.max(roadsides.left().width(), roadsides.right().width()) : 0;
        RoadDetail.Alignment axis = asymmetric ? new RoadDetail.Alignment(section.path) : null;
        Shape footprint = slopes ? outline(section.path, width + 2 * (SLOPE_WIDTH + vergeWidth)) : section.outer;
        Rectangle bounds = footprint.getBounds();
        for (Point coords : tiles) {
            int x0 = coords.x << TILE_SIZE_BITS, y0 = coords.y << TILE_SIZE_BITS;
            if (!bounds.intersects(x0, y0, TILE_SIZE, TILE_SIZE) || !footprint.intersects(x0, y0, TILE_SIZE, TILE_SIZE)) {
                continue;
            }
            Tile tile = dimension.getTileForEditing(coords);
            if (tile == null) {
                continue;
            }
            List<RoadGrade.Segment> grade = profile == null ? List.of()
                    : profile.segmentsNear(x0, y0, TILE_SIZE, width / 2 + (slopes ? SLOPE_WIDTH + vergeWidth : 0));
            tile.inhibitEvents();
            try {
                for (int y = Math.max(y0, bounds.y); y < Math.min(y0 + TILE_SIZE, bounds.y + bounds.height); y++) {
                    for (int x = Math.max(x0, bounds.x); x < Math.min(x0 + TILE_SIZE, bounds.x + bounds.width); x++) {
                        double px = x + 0.5, py = y + 0.5;
                        if (!footprint.contains(px, py) || (slopes && pavement.contains(px, py))) {
                            continue;
                        }
                        int localX = x - x0, localY = y - y0;
                        if (!slopes) {
                            Terrain terrain = configured(section.style.surface, Terrain.STONE);
                            if (!crossing.contains(px, py)) {
                                if (section.median != null && section.median.contains(px, py)) {
                                    terrain = configured(section.medianTerrain, Terrain.GRASS);
                                } else if (section.style.edge != null && !section.inner.contains(px, py)) {
                                    terrain = configured(section.style.edge, terrain);
                                } else if (section.centre != null && section.centre.contains(px, py)) {
                                    terrain = configured(section.style.markingTerrain, MARKING_TERRAIN);
                                }
                            }
                            tile.setTerrain(localX, localY, terrain);
                        }
                        if (!grade.isEmpty()) {
                            float original = tile.getHeight(localX, localY);
                            RoadGrade.Projection projected = RoadGrade.project(grade, px, py);
                            if (projected != null) {
                                int verge = 0;
                                if (asymmetric) {
                                    RoadDesign.Side side = axis.project(px, py).side() < 0 ? roadsides.left() : roadsides.right();
                                    if (side.wall() != null) {
                                        continue;
                                    }
                                    verge = side.width();
                                }
                                double blend = slopes ? Math.max(0, Math.min(1,
                                        (width / 2 + verge + SLOPE_WIDTH - projected.distance()) / SLOPE_WIDTH)) : 1;
                                tile.setHeight(localX, localY, (float) (original + blend * (projected.height() - original)));
                            }
                        }
                    }
                }
            } finally {
                tile.releaseEvents();
            }
        }
    }

    static Terrain configured(Terrain terrain, Terrain fallback) {
        return terrain.isConfigured() ? terrain : fallback;
    }

    private static final int SLOPE_WIDTH = 4;
    public static final Terrain MARKING_TERRAIN = Terrain.DIORITE;

    public static final AttributeKey<List<Road>> ROADS = new AttributeKey<>("org.pepsoft.worldpainter.roads", List.of());
}
