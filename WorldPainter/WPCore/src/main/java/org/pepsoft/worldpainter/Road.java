package org.pepsoft.worldpainter;

import org.pepsoft.util.AttributeKey;
import org.pepsoft.util.Immutable;

import java.awt.BasicStroke;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.geom.Path2D;
import java.awt.geom.Area;
import java.util.UUID;
import java.util.ArrayList;
import java.io.Serializable;
import java.util.List;
import java.util.Set;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;

/** Editable centreline in block coordinates. Replacing a road is one undoable edit. */
public record Road(List<Node> nodes, int width, Terrain surface, boolean curved, Terrain edge, boolean markings, boolean smooth, boolean slopes, int edgeWidth, boolean loop) implements Serializable, Immutable {
    public Road {
        nodes = List.copyOf(nodes);
        edgeWidth = edgeWidth == 0 ? 1 : edgeWidth;
        if (nodes.size() < (loop ? 3 : 1) || width < 1 || width > 64 || surface == null || edgeWidth < 1 || edgeWidth > 8) {
            throw new IllegalArgumentException("Invalid road");
        }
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

    public static Road roundabout(int x, int y, int radius, Style style, boolean smooth, boolean slopes) {
        List<Node> points = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            double angle = i * Math.PI / 8;
            points.add(new Node(x + (int) Math.round(radius * Math.cos(angle)), y + (int) Math.round(radius * Math.sin(angle))));
        }
        return new Road(points, style.width, style.surface, true, style.edge, false, smooth, slopes, style.edgeWidth, true);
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

    public record Style(int width, Terrain surface, Terrain edge, boolean markings, int edgeWidth) implements Serializable {
        public Style {
            if (width < 1 || width > 64 || surface == null || edgeWidth < 1 || edgeWidth > 8) {
                throw new IllegalArgumentException("Invalid road style");
            }
        }
    }

    public Style defaultStyle() {
        return new Style(width, surface, edge, markings, edgeWidth);
    }

    public Road withNodes(List<Node> points) {
        return new Road(points, width, surface, curved, edge, markings, smooth, slopes, edgeWidth, loop);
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
            Shape outer = outline(path, style.width);
            int side = Math.min(style.edgeWidth, (style.width - 1) / 2);
            Shape inner = style.edge != null && side > 0 ? outline(path, style.width - 2 * side) : outer;
            Shape centre = style.markings ? new BasicStroke(1, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND,
                    10, new float[] {3, 5}, 0).createStrokedShape(path) : null;
            sections.add(new Section(path, style, outer, inner, centre));
            first = last;
        }
        return sections;
    }

    public List<RoadDetail.Geometry> detailGeometry() {
        List<RoadDetail.Geometry> result = new ArrayList<>();
        if (nodes.stream().noneMatch(node -> !node.details.isEmpty())) {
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
        return style != null ? style : defaultStyle();
    }

    private static Shape outline(Path2D path, float width) {
        return new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(path);
    }

    public record Section(Path2D path, Style style, Shape outer, Shape inner, Shape centre) {}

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
        List<Road> roads = dimension.getAttribute(ROADS);
        if (roads.isEmpty()) {
            return;
        }
        List<List<Section>> sections = roads.stream().map(Road::sections).toList();
        List<Area> crossings = crossings(sections);
        List<RoadGrade> profiles = new ArrayList<>(roads.size());
        for (Road road : roads) {
            profiles.add(road.graded() ? new RoadGrade(dimension, road) : null);
        }
        Set<Point> tiles = selection != null ? selection : dimension.getTileCoords();
        Area pavement = new Area();
        if (roads.stream().anyMatch(Road::slopes)) {
            for (List<Section> route : sections) {
                for (Section section : route) {
                    pavement.add(new Area(section.outer));
                }
            }
        }
        // Blend the shoulders before painting any roadway so nearby slopes cannot overwrite the roadbed.
        for (int i = 0; i < roads.size(); i++) {
            if (roads.get(i).slopes && profiles.get(i) != null) {
                for (Section section : sections.get(i)) {
                    applySection(dimension, tiles, section, crossings.get(i), profiles.get(i), pavement);
                }
            }
        }
        for (int i = 0; i < roads.size(); i++) {
            for (Section section : sections.get(i)) {
                applySection(dimension, tiles, section, crossings.get(i), profiles.get(i), null);
            }
        }
        // Draw markings and paved pull-outs on top of the carriageway.
        for (int i = 0; i < roads.size(); i++) {
            for (RoadDetail.Geometry detail : roads.get(i).detailGeometry()) {
                applyDetail(dimension, tiles, detail, profiles.get(i));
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
                            tile.setTerrain(x - x0, y - y0, marked ? MARKING_TERRAIN : detail.surface());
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
        return nodes.size() > 1 && (smooth || nodes.stream().anyMatch(node -> node.elevation != null || node.junction != null));
    }

    private static void applySection(Dimension dimension, Set<Point> tiles, Section section, Area crossing,
                                     RoadGrade profile, Area pavement) {
        boolean slopes = pavement != null;
        float width = section.style.width;
        Shape footprint = slopes ? outline(section.path, width + 2 * SLOPE_WIDTH) : section.outer;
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
                    : profile.segmentsNear(x0, y0, TILE_SIZE, width / 2 + (slopes ? SLOPE_WIDTH : 0));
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
                            Terrain terrain = section.style.surface;
                            if (!crossing.contains(px, py)) {
                                if (!section.inner.contains(px, py)) {
                                    terrain = section.style.edge;
                                } else if (section.centre != null && section.centre.contains(px, py)) {
                                    terrain = MARKING_TERRAIN;
                                }
                            }
                            tile.setTerrain(localX, localY, terrain);
                        }
                        if (!grade.isEmpty()) {
                            float original = tile.getHeight(localX, localY);
                            RoadGrade.Projection projected = RoadGrade.project(grade, px, py);
                            if (projected != null) {
                                double blend = slopes ? Math.max(0, Math.min(1,
                                        (width / 2 + SLOPE_WIDTH - projected.distance()) / SLOPE_WIDTH)) : 1;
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

    private static final int SLOPE_WIDTH = 4;
    public static final Terrain MARKING_TERRAIN = Terrain.DIORITE;

    public static final AttributeKey<List<Road>> ROADS = new AttributeKey<>("org.pepsoft.worldpainter.roads", List.of());
}
