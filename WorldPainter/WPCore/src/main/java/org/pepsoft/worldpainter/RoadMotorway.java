package org.pepsoft.worldpainter;

import org.pepsoft.minecraft.Chunk;
import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.exporting.MinecraftWorld;
import org.pepsoft.worldpainter.layers.NotPresent;
import org.pepsoft.worldpainter.layers.NotPresentBlock;
import org.pepsoft.worldpainter.layers.ReadOnly;
import org.pepsoft.worldpainter.layers.Void;

import java.awt.BasicStroke;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.io.Serializable;
import java.util.List;

import static org.pepsoft.minecraft.Material.*;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_MASK;
import static org.pepsoft.worldpainter.Platform.Capability.NAME_BASED;

/** Two carriageways generated from one editable centreline. */
public final class RoadMotorway {
    private RoadMotorway() {}

    public record Options(int medianWidth, Terrain medianTerrain, boolean barrier) implements Serializable {
        public Options {
            if (medianWidth < (barrier ? 3 : 1) || medianWidth > 24 || medianTerrain == null) {
                throw new IllegalArgumentException("Invalid motorway median");
            }
        }
    }

    static Road.Section section(Path2D path, Road.Style style, Options options) {
        int total = 2 * style.width() + options.medianWidth();
        int shoulder = (style.width() - style.pavedWidth()) / 2;
        Shape outer = stroke(path, total, false);
        Shape median = stroke(path, options.medianWidth(), false);
        Area inner = new Area(shoulder > 0 ? stroke(path, total - 2 * shoulder, false) : outer);
        inner.subtract(new Area(shoulder > 0 ? stroke(path, options.medianWidth() + 2 * shoulder, false) : median));
        Area lines = null;
        if (style.markings()) {
            double nearEdge = options.medianWidth() / 2.0 + shoulder;
            double farEdge = nearEdge + style.pavedWidth();
            lines = new Area();
            if (style.pavedWidth() >= 3) {
                lines.add(pair(path, nearEdge + 0.5, false));
                lines.add(pair(path, farEdge - 0.5, false));
            }
            for (int i = 1; i < style.lanes(); i++) {
                lines.add(pair(path, nearEdge + i * (double) style.pavedWidth() / style.lanes(), true));
            }
            lines.intersect(inner);
        }
        return new Road.Section(path, style, outer, inner, lines, median, options.medianTerrain(), total);
    }

    private static Area pair(Path2D path, double offset, boolean dashed) {
        float diameter = (float) (2 * offset);
        Area strips = new Area(stroke(path, diameter + 1, dashed));
        strips.subtract(new Area(stroke(path, diameter - 1, dashed)));
        return strips;
    }

    private static Shape stroke(Path2D path, float width, boolean dashed) {
        return new BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 10,
                dashed ? new float[] {3, 5} : null, 0).createStrokedShape(path);
    }

    /** The band covers cardinal neighbours on a diagonal so iron bars can join around bends. */
    public static Shape barrierShape(Road road) {
        return stroke(road.path(), 1.5f, false);
    }

    public static void exportBarriers(Dimension dimension, Platform platform, MinecraftWorld world, Rectangle area) {
        Dimension editable = dimension.getWorld().getDimension(dimension.getAnchor());
        Dimension source = editable != null ? editable : dimension;
        List<Road> roads = source.getAttribute(Road.ROADS);
        if (roads.stream().noneMatch(road -> road.motorway() != null && road.motorway().barrier())) {
            return;
        }
        List<Road> nearby = roads.stream()
                .filter(road -> road.tunnel() == null && road.segmentCount() > 0)
                .filter(road -> {
                    Rectangle bounds = road.path().getBounds();
                    bounds.grow(78, 78);
                    return bounds.intersects(area);
                }).toList();
        if (nearby.stream().noneMatch(road -> road.motorway() != null && road.motorway().barrier())) {
            return;
        }
        List<Area> crossings = Road.crossings(nearby.stream().map(Road::sections).toList());
        for (int i = 0; i < nearby.size(); i++) {
            Road road = nearby.get(i);
            if (road.motorway() == null || !road.motorway().barrier()) {
                continue;
            }
            Area rail = new Area(barrierShape(road));
            rail.subtract(crossings.get(i));
            placeRail(source, platform, world, rail, area);
        }
    }

    private static void placeRail(Dimension dimension, Platform platform, MinecraftWorld world, Area rail, Rectangle area) {
        Rectangle bounds = rail.getBounds().intersection(area);
        for (int z = bounds.y; z < bounds.y + bounds.height; z++) {
            for (int x = bounds.x; x < bounds.x + bounds.width; x++) {
                if (!rail.contains(x + 0.5, z + 0.5)) {
                    continue;
                }
                int y = railHeight(dimension, x, z);
                if (y < world.getMinHeight() || y >= world.getMaxHeight()) {
                    continue;
                }
                Chunk chunk = world.getChunkForEditing(x >> 4, z >> 4);
                if (chunk == null) {
                    continue;
                }
                placeBar(dimension, platform, rail, chunk, x, y, z);
                if (y + 1 < world.getMaxHeight() && rises(dimension, rail, x, z, y)) {
                    placeBar(dimension, platform, rail, chunk, x, y + 1, z);
                }
            }
        }
    }

    private static void placeBar(Dimension dimension, Platform platform, Shape rail, Chunk chunk, int x, int y, int z) {
        if (!chunk.getMaterial(x & 15, y, z & 15).air) {
            return;
        }
        Material bars = IRON_BARS;
        if (platform.capabilities.contains(NAME_BASED)) {
            bars = bars.withProperty(NORTH, connects(dimension, rail, x, z - 1, y))
                    .withProperty(EAST, connects(dimension, rail, x + 1, z, y))
                    .withProperty(SOUTH, connects(dimension, rail, x, z + 1, y))
                    .withProperty(WEST, connects(dimension, rail, x - 1, z, y));
        }
        chunk.setMaterial(x & 15, y, z & 15, bars);
    }

    private static boolean rises(Dimension dimension, Shape rail, int x, int z, int y) {
        return hasRailAt(dimension, rail, x - 1, z, y + 1) || hasRailAt(dimension, rail, x + 1, z, y + 1)
                || hasRailAt(dimension, rail, x, z - 1, y + 1) || hasRailAt(dimension, rail, x, z + 1, y + 1);
    }

    private static boolean connects(Dimension dimension, Shape rail, int x, int z, int y) {
        if (!rail.contains(x + 0.5, z + 0.5)) {
            return false;
        }
        int base = railHeight(dimension, x, z);
        return base == y || (base == y - 1 && rises(dimension, rail, x, z, base));
    }

    private static boolean hasRailAt(Dimension dimension, Shape rail, int x, int z, int y) {
        return rail.contains(x + 0.5, z + 0.5) && railHeight(dimension, x, z) == y;
    }

    private static int railHeight(Dimension dimension, int x, int z) {
        Tile tile = dimension.getTile(x >> TILE_SIZE_BITS, z >> TILE_SIZE_BITS);
        int tx = x & TILE_SIZE_MASK, tz = z & TILE_SIZE_MASK;
        if (tile == null || tile.getBitLayerValue(ReadOnly.INSTANCE, tx, tz)
                || tile.getBitLayerValue(NotPresent.INSTANCE, tx, tz)
                || tile.getBitLayerValue(NotPresentBlock.INSTANCE, tx, tz)
                || tile.getBitLayerValue(Void.INSTANCE, tx, tz)) {
            return Integer.MIN_VALUE;
        }
        return tile.getIntHeight(tx, tz) + 1;
    }
}
