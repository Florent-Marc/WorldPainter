package org.pepsoft.worldpainter;

import org.pepsoft.util.AttributeKey;
import org.pepsoft.util.Immutable;

import java.awt.BasicStroke;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.io.Serializable;
import java.util.List;
import java.util.Set;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;

/** Editable centreline in block coordinates. Replacing a road is one undoable edit. */
public record Road(List<Node> nodes, int width, Terrain surface, boolean curved, Terrain edge, boolean markings, boolean smooth) implements Serializable, Immutable {
    public Road {
        nodes = List.copyOf(nodes);
        if (nodes.isEmpty() || width < 1 || width > 64 || surface == null) {
            throw new IllegalArgumentException("Invalid road");
        }
    }

    public Road(List<Node> nodes, int width, Terrain surface, boolean curved) {
        this(nodes, width, surface, curved, null, false, false);
    }

    public record Node(int x, int y) implements Serializable {}

    public Path2D.Double path() {
        Path2D.Double path = new Path2D.Double();
        path.moveTo(nodes.get(0).x + 0.5, nodes.get(0).y + 0.5);
        for (int i = 1; i < nodes.size(); i++) {
            Node a = nodes.get(i - 1), b = nodes.get(i);
            if (curved && nodes.size() > 2) {
                // Catmull-Rom converted to cubic Bezier segments through the handles.
                Node prev = nodes.get(Math.max(0, i - 2));
                Node next = nodes.get(Math.min(nodes.size() - 1, i + 1));
                path.curveTo(a.x + 0.5 + (b.x - prev.x) / 6.0, a.y + 0.5 + (b.y - prev.y) / 6.0,
                        b.x + 0.5 - (next.x - a.x) / 6.0, b.y + 0.5 - (next.y - a.y) / 6.0,
                        b.x + 0.5, b.y + 0.5);
            } else {
                path.lineTo(b.x + 0.5, b.y + 0.5);
            }
        }
        return path;
    }

    public BasicStroke stroke() {
        return new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    }

    /** Shapes shared by the map preview and the block rasterizer. The edge occupies one block per side. */
    public Footprint footprint() {
        Path2D path = path();
        Shape outer = stroke().createStrokedShape(path);
        Shape inner = edge != null && width > 2
                ? new BasicStroke(width - 2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND).createStrokedShape(path) : outer;
        Shape centre = markings ? new BasicStroke(1, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND,
                10, new float[] {3, 5}, 0).createStrokedShape(path) : null;
        return new Footprint(outer, inner, centre);
    }

    public record Footprint(Shape outer, Shape inner, Shape centre) {}

    /** Called inside the exporter's temporary changes, after applying combined layers. */
    public static void applyForExport(Dimension dimension, Set<Point> selection) {
        List<Road> roads = dimension.getAttribute(ROADS);
        if (roads.isEmpty()) {
            return;
        }
        Set<Point> tiles = selection != null ? selection : dimension.getTileCoords();
        // Sample every profile before any road changes the height map, including at crossings.
        List<RoadGrade> profiles = new ArrayList<>(roads.size());
        for (Road road : roads) {
            profiles.add(road.smooth && road.nodes.size() > 1 ? new RoadGrade(dimension, road.path()) : null);
        }
        for (int i = 0; i < roads.size(); i++) {
            Road road = roads.get(i);
            if (road.nodes.size() < 2) {
                continue;
            }
            Footprint style = road.footprint();
            Shape footprint = style.outer;
            RoadGrade profile = profiles.get(i);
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
                        : profile.segmentsNear(x0, y0, TILE_SIZE, road.width / 2.0);
                tile.inhibitEvents();
                try {
                    int endX = Math.min(x0 + TILE_SIZE, bounds.x + bounds.width);
                    int endY = Math.min(y0 + TILE_SIZE, bounds.y + bounds.height);
                    for (int y = Math.max(y0, bounds.y); y < endY; y++) {
                        for (int x = Math.max(x0, bounds.x); x < endX; x++) {
                            if (footprint.contains(x + 0.5, y + 0.5)) {
                                int localX = x - x0, localY = y - y0;
                                Terrain terrain = road.surface;
                                if (!style.inner.contains(x + 0.5, y + 0.5)) {
                                    terrain = road.edge;
                                } else if (style.centre != null && style.centre.contains(x + 0.5, y + 0.5)) {
                                    terrain = MARKING_TERRAIN;
                                }
                                tile.setTerrain(localX, localY, terrain);
                                if (!grade.isEmpty()) {
                                    tile.setHeight(localX, localY, RoadGrade.heightAt(grade, x + 0.5, y + 0.5,
                                            tile.getHeight(localX, localY)));
                                }
                            }
                        }
                    }
                } finally {
                    tile.releaseEvents();
                }
            }
        }
    }

    public static final Terrain MARKING_TERRAIN = Terrain.DIORITE;

    public static final AttributeKey<List<Road>> ROADS = new AttributeKey<>("org.pepsoft.worldpainter.roads", List.of());
}
