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
import java.awt.geom.Rectangle2D;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

import static org.pepsoft.minecraft.Material.TYPE;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_MASK;
import static org.pepsoft.worldpainter.Platform.Capability.NAME_BASED;

public final class RoadStructures {
    private RoadStructures() {}

    public record Options(boolean halfSteps, Bridge bridge, RoadRamp.Options ramp) implements Serializable {
        public static final Options DEFAULT = new Options(false, null, null);
    }

    /** Elevation is the Y coordinate of the pavement blocks. A zero spacing omits piers. */
    public record Bridge(int elevation, int pierSpacing, boolean rails) implements Serializable {
        public Bridge {
            if (pierSpacing != 0 && (pierSpacing < 6 || pierSpacing > 96)) {
                throw new IllegalArgumentException("Invalid bridge pier spacing");
            }
        }
    }

    public static boolean isSurface(Road road) {
        return road.tunnel() == null && road.structures().bridge() == null;
    }

    public static void export(Dimension dimension, Platform platform, MinecraftWorld world, Rectangle area) {
        Dimension editable = dimension.getWorld().getDimension(dimension.getAnchor());
        Dimension source = editable != null ? editable : dimension;
        List<Road> roads = source.getAttribute(Road.ROADS);
        boolean walls = roads.stream().anyMatch(RoadDesign::hasWalls);
        if (!walls && roads.stream().noneMatch(r -> r.structures().halfSteps() || r.structures().bridge() != null)) {
            return;
        }
        RoadRamp.Layout layout = RoadRamp.layout(roads);
        if (platform.capabilities.contains(NAME_BASED)) {
            for (int i = 0; i < roads.size(); i++) {
                Road road = roads.get(i);
                if (isSurface(road) && road.structures().halfSteps()) {
                    for (Road.Section section : layout.sections().get(i)) {
                        writeHalfSteps(source, platform, world, area, section);
                    }
                }
            }
        }
        Area roadsBelow = new Area();
        for (List<Road.Section> sections : layout.sections()) {
            for (Road.Section section : sections) {
                if (section.outer().intersects(area)) {
                    roadsBelow.add(new Area(section.outer()));
                }
            }
        }
        if (walls) {
            writeRetainingWalls(source, platform, world, area, layout, roadsBelow);
        }
        for (Road road : roads) {
            if (road.structures().bridge() != null && road.segmentCount() > 0) {
                writeBridge(source, platform, world, area, road, roadsBelow);
            }
        }
    }

    private static void writeRetainingWalls(Dimension dimension, Platform platform, MinecraftWorld world,
                                            Rectangle area, RoadRamp.Layout layout, Area roadsBelow) {
        Area access = new Area(roadsBelow);
        for (int i = 0; i < layout.roads().size(); i++) {
            Road road = layout.roads().get(i);
            Rectangle nearby = road.path().getBounds();
            nearby.grow(110, 110);
            if (!isSurface(road) || !nearby.intersects(area)) {
                continue;
            }
            for (RoadDesign.Strip strip : RoadDesign.strips(layout.sections().get(i))) {
                if (strip.shape().intersects(area)) {
                    access.add(new Area(strip.shape()));
                }
            }
            for (RoadDetail.Geometry detail : road.detailGeometry()) {
                if (detail.pavement() != null && detail.pavement().intersects(area)) {
                    access.add(new Area(detail.pavement()));
                }
            }
        }
        for (int i = 0; i < layout.roads().size(); i++) {
            if (!RoadDesign.hasWalls(layout.roads().get(i))) {
                continue;
            }
            for (RoadDesign.WallRun run : RoadDesign.walls(layout.sections().get(i))) {
                if (run.shape().intersects(area)) {
                    Area footprint = new Area(run.shape());
                    footprint.subtract(access);
                    writeRetainingWall(dimension, platform, world, area, footprint, run);
                    access.add(footprint);
                }
            }
        }
    }

    private static void writeRetainingWall(Dimension dimension, Platform platform, MinecraftWorld world,
                                           Rectangle area, Shape footprint, RoadDesign.WallRun run) {
        RoadDetail.Alignment axis = run.alignment();
        if (axis.length() == 0) {
            return;
        }
        Terrain material = Road.configured(run.wall().terrain(), Terrain.COBBLESTONE);
        visit(dimension, world, area, footprint, (tile, chunk, x, z) -> {
            double fraction = axis.project(x + 0.5, z + 0.5).fraction();
            var frame = axis.frame(fraction);
            double edge = run.innerOffset(axis.length() * fraction, axis.length());
            int inside = bankHeight(dimension, frame, run.side() * (edge - 0.85));
            int outside = bankHeight(dimension, frame, run.side() * (edge + run.wall().width() + 0.85));
            if (inside == Integer.MIN_VALUE || outside == Integer.MIN_VALUE || inside == outside) {
                return;
            }
            int low = Math.max(chunk.getMinHeight(), Math.min(inside, outside) - 1);
            int high = Math.min(chunk.getMaxHeight() - 1, Math.max(inside, outside));
            int ground = tile.getIntHeight(x & TILE_SIZE_MASK, z & TILE_SIZE_MASK);
            int cx = x & 15, cz = z & 15;
            for (int y = low; y <= high; y++) {
                Material existing = chunk.getMaterial(cx, y, cz);
                if (y <= ground || existing.air || existing.isNamed("minecraft:water")) {
                    chunk.setMaterial(cx, y, cz, material.getMaterial(platform, dimension.getSeed(), x, z, y, y));
                }
            }
        });
    }

    private static int bankHeight(Dimension dimension, RoadDetail.Frame frame, double offset) {
        int x = (int) Math.floor(frame.x() - frame.dy() * offset);
        int z = (int) Math.floor(frame.y() + frame.dx() * offset);
        Tile tile = dimension.getTile(x >> TILE_SIZE_BITS, z >> TILE_SIZE_BITS);
        int tx = x & TILE_SIZE_MASK, tz = z & TILE_SIZE_MASK;
        return tile == null || tile.getBitLayerValue(Void.INSTANCE, tx, tz)
                || tile.getBitLayerValue(NotPresent.INSTANCE, tx, tz)
                || tile.getBitLayerValue(NotPresentBlock.INSTANCE, tx, tz)
                ? Integer.MIN_VALUE : tile.getIntHeight(tx, tz);
    }

    private static void writeHalfSteps(Dimension dimension, Platform platform, MinecraftWorld world, Rectangle area,
                                       Road.Section section) {
        visit(dimension, world, area, section.outer(), (tile, chunk, x, z) -> {
            double px = x + 0.5, pz = z + 0.5;
            if (section.median() != null && section.median().contains(px, pz)) {
                return;
            }
            int tx = x & TILE_SIZE_MASK, tz = z & TILE_SIZE_MASK;
            float elevation = tile.getHeight(tx, tz);
            int base = (int) Math.floor(elevation);
            float fraction = elevation - base;
            if (fraction < 0.25f || fraction >= 0.75f || base + 1 >= chunk.getMaxHeight()
                    || base < chunk.getMinHeight() || tile.getWaterLevel(tx, tz) > base) {
                return;
            }
            int top = tile.getIntHeight(tx, tz);
            Terrain terrain = Road.configured(tile.getTerrain(tx, tz), Terrain.STONE);
            Material pavement = terrain.getMaterial(platform, dimension.getSeed(), x, z, top, top);
            Material slab = slabFor(pavement);
            int cx = x & 15, cz = z & 15;
            Material existing = chunk.getMaterial(cx, base + 1, cz);
            if (slab != null && chunk.getMaterial(cx, top, cz).isNamed(pavement.name)
                    && (top == base + 1 || existing.air)) {
                chunk.setMaterial(cx, base + 1, cz, slab);
            }
        });
    }

    public static Material slabFor(Material pavement) {
        String name = switch (pavement.name) {
            case "minecraft:stone", "minecraft:cobblestone", "minecraft:mossy_cobblestone",
                 "minecraft:granite", "minecraft:andesite", "minecraft:diorite",
                 "minecraft:polished_granite", "minecraft:polished_andesite", "minecraft:polished_diorite",
                 "minecraft:sandstone", "minecraft:red_sandstone", "minecraft:stone_bricks",
                 "minecraft:mossy_stone_bricks", "minecraft:bricks", "minecraft:smooth_stone",
                 "minecraft:deepslate_bricks", "minecraft:cobbled_deepslate", "minecraft:blackstone" -> pavement.name;
            default -> null;
        };
        if (name == null) {
            return null;
        }
        if (name.endsWith("_bricks")) {
            name = name.substring(0, name.length() - 1);
        } else if (name.equals("minecraft:bricks")) {
            name = "minecraft:brick";
        }
        return Material.get(name + "_slab").withProperty(TYPE, "bottom");
    }

    private static void writeBridge(Dimension dimension, Platform platform, MinecraftWorld world, Rectangle area,
                                    Road road, Shape roadsBelow) {
        Bridge bridge = road.structures().bridge();
        int deck = bridge.elevation;
        Rectangle bounds = road.path().getBounds();
        bounds.grow(34, 34);
        if (deck - 1 < world.getMinHeight() || deck + (bridge.rails ? 1 : 0) >= world.getMaxHeight()
                || !bounds.intersects(area)) {
            return;
        }
        List<Shape> piers = new ArrayList<>();
        if (bridge.pierSpacing > 0) {
            RoadDetail.Alignment axis = new RoadDetail.Alignment(road.path());
            for (double station = bridge.pierSpacing; station < axis.length() - 3; station += bridge.pierSpacing) {
                var point = axis.frame(station / axis.length());
                var pier = new Rectangle2D.Double(point.x() - 1.5, point.y() - 1.5, 3, 3);
                if (!roadsBelow.intersects(pier)) {
                    piers.add(pier);
                }
            }
        }
        List<RoadDetail.Geometry> markings = road.detailGeometry().stream().filter(detail -> detail.pavement() == null).toList();
        for (Road.Section section : road.sections()) {
            Area rails = new Area();
            if (bridge.rails && section.style().width() > 2) {
                rails.add(new Area(new BasicStroke(section.style().width(), BasicStroke.CAP_BUTT,
                        BasicStroke.JOIN_ROUND).createStrokedShape(section.path())));
                rails.subtract(new Area(new BasicStroke(section.style().width() - 2, BasicStroke.CAP_BUTT,
                        BasicStroke.JOIN_ROUND).createStrokedShape(section.path())));
            }
            visit(dimension, world, area, section.outer(), (tile, chunk, x, z) -> {
                int tx = x & TILE_SIZE_MASK, tz = z & TILE_SIZE_MASK;
                int ground = tile.getIntHeight(tx, tz);
                if (ground >= deck) {
                    return;
                }
                int cx = x & 15, cz = z & 15;
                double px = x + 0.5, pz = z + 0.5;
                if (ground < deck - 1) {
                    chunk.setMaterial(cx, deck - 1, cz, Material.STONE_BRICKS);
                }
                Terrain pavement = Road.configured(section.style().surface(), Terrain.STONE);
                if (section.style().edge() != null && !section.inner().contains(px, pz)) {
                    pavement = Road.configured(section.style().edge(), pavement);
                } else if (section.centre() != null && section.centre().contains(px, pz)) {
                    pavement = Road.configured(section.style().markingTerrain(), Road.MARKING_TERRAIN);
                }
                for (RoadDetail.Geometry marking : markings) {
                    if (marking.markings().contains(px, pz)) {
                        pavement = Road.configured(marking.markingTerrain(), Road.MARKING_TERRAIN);
                    }
                }
                chunk.setMaterial(cx, deck, cz, pavement.getMaterial(platform, dimension.getSeed(), x, z, deck, deck));
                if (rails.contains(px, pz)) {
                    chunk.setMaterial(cx, deck + 1, cz, Material.STONE_BRICKS);
                }
                for (Shape pier : piers) {
                    if (pier.contains(px, pz)) {
                        for (int y = Math.max(ground + 1, chunk.getMinHeight()); y < deck - 1; y++) {
                            chunk.setMaterial(cx, y, cz, Material.STONE_BRICKS);
                        }
                        break;
                    }
                }
            });
        }
    }

    private static void visit(Dimension dimension, MinecraftWorld world, Rectangle area, Shape footprint, Column consumer) {
        Rectangle bounds = footprint.getBounds().intersection(area);
        if (bounds.isEmpty()) {
            return;
        }
        for (int cz = bounds.y >> 4; cz <= (bounds.y + bounds.height - 1) >> 4; cz++) {
            for (int cx = bounds.x >> 4; cx <= (bounds.x + bounds.width - 1) >> 4; cx++) {
                if (!footprint.intersects(cx << 4, cz << 4, 16, 16)) {
                    continue;
                }
                Tile tile = dimension.getTile(cx >> (TILE_SIZE_BITS - 4), cz >> (TILE_SIZE_BITS - 4));
                int tx = (cx << 4) & TILE_SIZE_MASK, tz = (cz << 4) & TILE_SIZE_MASK;
                if (tile == null || tile.getBitLayerValue(ReadOnly.INSTANCE, tx, tz) || tile.getBitLayerValue(NotPresent.INSTANCE, tx, tz)) {
                    continue;
                }
                Chunk chunk = world.getChunkForEditing(cx, cz);
                if (chunk == null) {
                    continue;
                }
                Rectangle columns = bounds.intersection(new Rectangle(cx << 4, cz << 4, 16, 16));
                for (int z = columns.y; z < columns.y + columns.height; z++) {
                    for (int x = columns.x; x < columns.x + columns.width; x++) {
                        if (footprint.contains(x + 0.5, z + 0.5)
                                && !tile.getBitLayerValue(Void.INSTANCE, x & TILE_SIZE_MASK, z & TILE_SIZE_MASK)
                                && !tile.getBitLayerValue(NotPresentBlock.INSTANCE, x & TILE_SIZE_MASK, z & TILE_SIZE_MASK)) {
                            consumer.write(tile, chunk, x, z);
                        }
                    }
                }
            }
        }
    }

    private interface Column {
        void write(Tile tile, Chunk chunk, int x, int z);
    }
}
