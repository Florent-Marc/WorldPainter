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
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_MASK;

/** Builds the underground road after terrain and ordinary layers, before lighting is calculated. */
public final class RoadTunnel {
    private RoadTunnel() {}

    public enum Lining {
        STONE_BRICKS("Stone bricks", Material.STONE_BRICKS),
        SMOOTH_STONE("Stone", Material.STONE),
        SANDSTONE("Sandstone", Material.SANDSTONE);

        Lining(String label, Material material) {
            this.label = label;
            this.material = material;
        }

        @Override public String toString() { return label; }

        private final String label;
        private final Material material;
    }

    public record Options(int clearance, Lining lining, boolean lights) implements Serializable {
        public Options {
            if (clearance < 3 || clearance > 12 || lining == null) {
                throw new IllegalArgumentException("Invalid road tunnel");
            }
        }

        public int roofOffset() { return clearance + 1; }
    }

    public static void export(Dimension dimension, Platform platform, MinecraftWorld world, Rectangle area) {
        // Combined detail/master exports wrap the editable detail dimension.
        Dimension editable = dimension.getWorld().getDimension(dimension.getAnchor());
        Dimension source = editable != null ? editable : dimension;
        for (Road road : source.getAttribute(Road.ROADS)) {
            if (road.tunnel() == null || road.segmentCount() == 0) {
                continue;
            }
            Rectangle bounds = road.path().getBounds();
            bounds.grow(40, 40);
            if (!bounds.intersects(area)) {
                continue;
            }
            new Bore(source, road).export(source, platform, world, area);
        }
    }

    private static final class Bore {
        Bore(Dimension dimension, Road road) {
            List<Road.Section> sections = road.sections();
            for (Road.Section section : sections) {
                Area bore = new Area(stroke(section.path(), section.style().width()));
                inner.add(bore);
                shell.add(new Area(stroke(section.path(), section.style().width() + 2)));
                pavement.add(new Pavement(bore, section));
            }
            addMouth(road, sections.get(0), true);
            addMouth(road, sections.get(sections.size() - 1), false);
            details = road.detailGeometry().stream().filter(detail -> detail.pavement() == null).toList();
            grade = new RoadGrade(dimension, road);
            options = road.tunnel();
        }

        private void addMouth(Road road, Road.Section section, boolean start) {
            int segment = start ? 0 : road.segmentCount() - 1;
            RoadDetail.Frame frame = new RoadDetail.Alignment(road.path(segment, segment + 1)).frame(start ? 0 : 1);
            double width = section.style().width();
            AffineTransform transform = new AffineTransform(frame.dx(), frame.dy(), -frame.dy(), frame.dx(), frame.x(), frame.y());
            Shape mouth = transform.createTransformedShape(new Rectangle2D.Double(start ? -3 : 0, -width / 2, 3, width));
            openings.add(new Area(mouth));
            pavement.add(0, new Pavement(mouth, section));
        }

        void export(Dimension dimension, Platform platform, MinecraftWorld world, Rectangle area) {
            Rectangle bounds = shell.getBounds().union(openings.getBounds()).intersection(area);
            if (bounds.isEmpty()) {
                return;
            }
            long seed = dimension.getSeed();
            for (int cz = bounds.y >> 4; cz <= (bounds.y + bounds.height - 1) >> 4; cz++) {
                for (int cx = bounds.x >> 4; cx <= (bounds.x + bounds.width - 1) >> 4; cx++) {
                    if (!shell.intersects(cx << 4, cz << 4, 16, 16) && !openings.intersects(cx << 4, cz << 4, 16, 16)) {
                        continue;
                    }
                    Tile tile = dimension.getTile(cx >> (TILE_SIZE_BITS - 4), cz >> (TILE_SIZE_BITS - 4));
                    if (tile == null || tile.getBitLayerValue(ReadOnly.INSTANCE, (cx << 4) & TILE_SIZE_MASK, (cz << 4) & TILE_SIZE_MASK)
                            || tile.getBitLayerValue(NotPresent.INSTANCE, (cx << 4) & TILE_SIZE_MASK, (cz << 4) & TILE_SIZE_MASK)) {
                        continue;
                    }
                    Chunk chunk = world.getChunkForEditing(cx, cz);
                    if (chunk == null) {
                        continue;
                    }
                    List<RoadGrade.Segment> nearby = grade.segmentsNear(cx << 4, cz << 4, 16, 40);
                    Rectangle columns = bounds.intersection(new Rectangle(cx << 4, cz << 4, 16, 16));
                    for (int z = columns.y; z < columns.y + columns.height; z++) {
                        for (int x = columns.x; x < columns.x + columns.width; x++) {
                            double px = x + 0.5, pz = z + 0.5;
                            boolean mouth = openings.contains(px, pz) && !inner.contains(px, pz);
                            if ((!mouth && !shell.contains(px, pz))
                                    || tile.getBitLayerValue(Void.INSTANCE, x & TILE_SIZE_MASK, z & TILE_SIZE_MASK)
                                    || tile.getBitLayerValue(NotPresentBlock.INSTANCE, x & TILE_SIZE_MASK, z & TILE_SIZE_MASK)) {
                                continue;
                            }
                            RoadGrade.Projection projected = RoadGrade.project(nearby, px, pz);
                            if (projected != null) {
                                writeColumn(chunk, platform, seed, x, z, projected, mouth);
                            }
                        }
                    }
                }
            }
        }

        private void writeColumn(Chunk chunk, Platform platform, long seed, int x, int z,
                                 RoadGrade.Projection projected, boolean mouth) {
            int floor = (int) Math.round(projected.height()), roof = floor + options.roofOffset();
            if (floor <= chunk.getMinHeight() || roof >= chunk.getMaxHeight()) {
                return;
            }
            int cx = x & 15, cz = z & 15;
            Material lining = options.lining.material;
            boolean road = mouth || inner.contains(x + 0.5, z + 0.5);
            if (!road) {
                for (int y = floor; y <= roof; y++) {
                    chunk.setMaterial(cx, y, cz, lining);
                }
                return;
            }
            Terrain terrain = floorTerrain(x + 0.5, z + 0.5);
            chunk.setMaterial(cx, floor - 1, cz, lining);
            chunk.setMaterial(cx, floor, cz, terrain.getMaterial(platform, seed, x, z, floor, floor));
            for (int y = floor + 1; y < roof; y++) {
                chunk.setMaterial(cx, y, cz, Material.AIR);
            }
            if (mouth) {
                chunk.setMaterial(cx, roof, cz, Material.AIR);
            } else {
                double offset = projected.station() % 12;
                boolean light = options.lights && projected.distance() <= 0.75 && offset >= 5.5 && offset < 6.5;
                chunk.setMaterial(cx, roof, cz, light ? Material.GLOWSTONE : lining);
            }
        }

        private Terrain floorTerrain(double x, double z) {
            for (RoadDetail.Geometry detail : details) {
                if (detail.markings().contains(x, z)) {
                    return Road.configured(detail.markingTerrain(), Road.MARKING_TERRAIN);
                }
            }
            for (int i = pavement.size() - 1; i >= 0; i--) {
                Pavement p = pavement.get(i);
                if (p.area.contains(x, z)) {
                    Road.Section section = p.section;
                    Terrain surface = Road.configured(section.style().surface(), Terrain.STONE);
                    if (section.centre() != null && section.centre().contains(x, z) && section.inner().contains(x, z)) {
                        return Road.configured(section.style().markingTerrain(), Road.MARKING_TERRAIN);
                    }
                    if (section.style().edge() != null && section.outer().contains(x, z) && !section.inner().contains(x, z)) {
                        return Road.configured(section.style().edge(), surface);
                    }
                    return surface;
                }
            }
            return Terrain.STONE;
        }

        private static Shape stroke(Shape path, float width) {
            return new BasicStroke(width, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND).createStrokedShape(path);
        }

        private record Pavement(Shape area, Road.Section section) {}

        private final Area inner = new Area(), shell = new Area(), openings = new Area();
        private final List<Pavement> pavement = new ArrayList<>();
        private final List<RoadDetail.Geometry> details;
        private final RoadGrade grade;
        private final Options options;
    }
}
