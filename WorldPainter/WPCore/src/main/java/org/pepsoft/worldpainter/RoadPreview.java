package org.pepsoft.worldpainter;

import org.pepsoft.minecraft.Chunk;
import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.exporting.WorldPainterChunkFactory;
import org.pepsoft.worldpainter.exporting.WorldRegion;
import org.pepsoft.worldpainter.layers.FloodWithLava;
import org.pepsoft.worldpainter.layers.Layer;
import org.pepsoft.worldpainter.layers.NotPresent;
import org.pepsoft.worldpainter.layers.NotPresentBlock;
import org.pepsoft.worldpainter.layers.ReadOnly;
import org.pepsoft.worldpainter.layers.Void;

import java.awt.Point;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import static org.pepsoft.minecraft.Material.TYPE;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;

/** Builds a local block preview in memory without modifying or saving the editor's world. */
public final class RoadPreview {
    private RoadPreview() {}

    public record Camera(double x, double y, double z, double yaw, double pitch) {}

    public static Scene build(Dimension terrain, List<Road> roads, int selected, double station,
                              ColourScheme colours, BooleanSupplier cancelled) {
        Road road = RoadRamp.layout(roads).roads().get(selected);
        if (road.segmentCount() == 0) {
            throw new IllegalArgumentException("Need at least two road points");
        }
        var alignment = new RoadDetail.Alignment(road.path());
        var frame = alignment.frame(station);
        int x = (int) Math.floor(frame.x()), z = (int) Math.floor(frame.y());
        int ground = terrain.getIntHeightAt(x, z, terrain.getMinHeight());
        RoadStructures.Bridge bridge = road.structures().bridge();
        var profile = new RoadGrade(terrain, road).project(frame.x(), frame.y());
        double roadHeight = bridge != null ? bridge.elevation() : road.graded() && profile != null ? profile.height() : ground;

        Rectangle area = new Rectangle(x - RADIUS, z - RADIUS, RADIUS * 2 + 1, RADIUS * 2 + 1);
        int minY = Math.max(terrain.getMinHeight(), (int) Math.floor(roadHeight) - 25);
        int maxY = Math.min(terrain.getMaxHeight(), (int) Math.ceil(roadHeight) + 52);
        int volume = area.width * area.height * (maxY - minY);
        int[] rgb = new int[volume];
        byte[] shapes = new byte[volume];
        Camera camera = new Camera(frame.x(), Math.min(maxY - 0.5, roadHeight + 2.65), frame.y(),
                Math.atan2(frame.dx(), frame.dy()), 0);
        Dimension slice = copyTerrain(terrain, roads, area, cancelled);
        Platform platform = slice.getWorld().getPlatform();
        var factory = new WorldPainterChunkFactory(slice, Map.of(), platform, slice.getMaxHeight());
        for (int rz = area.y >> 9; rz <= (area.y + area.height - 1) >> 9; rz++) {
            for (int rx = area.x >> 9; rx <= (area.x + area.width - 1) >> 9; rx++) {
                check(cancelled);
                Rectangle region = area.intersection(new Rectangle(rx << 9, rz << 9, 512, 512));
                WorldRegion chunks = new WorldRegion(rx, rz, slice.getMinHeight(), slice.getMaxHeight(), platform);
                for (int cz = region.y >> 4; cz <= (region.y + region.height - 1) >> 4; cz++) {
                    for (int cx = region.x >> 4; cx <= (region.x + region.width - 1) >> 4; cx++) {
                        check(cancelled);
                        var created = factory.createChunk(cx, cz);
                        if (created != null) {
                            chunks.addChunk(created.chunk);
                        }
                    }
                }
                RoadTunnel.export(slice, platform, chunks, region);
                RoadStructures.export(slice, platform, chunks, region);
                RoadMotorway.exportBarriers(slice, platform, chunks, region);
                readBlocks(chunks, region, area, minY, maxY, rgb, shapes, colours, cancelled);
            }
        }
        return new Scene(area.x, minY, area.y, area.width, maxY - minY, area.height, rgb, shapes, camera);
    }

    private static Dimension copyTerrain(Dimension snapshot, List<Road> roads, Rectangle area, BooleanSupplier cancelled) {
        World2 world = new World2(snapshot.getWorld().getPlatform(), snapshot.getMinHeight(), snapshot.getMaxHeight());
        Dimension slice = new Dimension(world, snapshot.getName(), snapshot.getMinecraftSeed(), snapshot.getTileFactory(),
                snapshot.getAnchor()) {
            @Override
            public float getHeightAt(int x, int y) {
                return getTile(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS) != null
                        ? super.getHeightAt(x, y) : snapshot.getHeightAt(x, y);
            }
        };
        world.addDimension(slice);
        slice.setSubsurfaceMaterial(snapshot.getSubsurfaceMaterial());
        slice.setCoverSteepTerrain(snapshot.isCoverSteepTerrain());
        slice.setBottomless(snapshot.isBottomless());
        Set<Layer> bits = Set.of(Void.INSTANCE, NotPresent.INSTANCE, NotPresentBlock.INSTANCE, ReadOnly.INSTANCE, FloodWithLava.INSTANCE);
        Rectangle terrainArea = new Rectangle(area);
        if (roads.stream().anyMatch(RoadDesign::hasWalls)) {
            terrainArea.grow(8, 8);
        }
        for (int ty = terrainArea.y >> TILE_SIZE_BITS; ty <= (terrainArea.y + terrainArea.height - 1) >> TILE_SIZE_BITS; ty++) {
            for (int tx = terrainArea.x >> TILE_SIZE_BITS; tx <= (terrainArea.x + terrainArea.width - 1) >> TILE_SIZE_BITS; tx++) {
                check(cancelled);
                Tile old = snapshot.getTile(tx, ty);
                if (old == null) {
                    continue;
                }
                Tile tile = new Tile(tx, ty, old.getMinHeight(), old.getMaxHeight());
                for (int y = 0; y < TILE_SIZE; y++) {
                    for (int x = 0; x < TILE_SIZE; x++) {
                        tile.setHeight(x, y, old.getHeight(x, y));
                        tile.setWaterLevel(x, y, old.getWaterLevel(x, y));
                        tile.setTerrain(x, y, old.getTerrain(x, y));
                        for (Layer layer : bits) {
                            if (old.getBitLayerValue(layer, x, y)) {
                                tile.setBitLayerValue(layer, x, y, true);
                            }
                        }
                    }
                }
                slice.addTile(tile);
            }
        }
        // Keep a connected ramp's motorway available even if its controller points are outside the crop.
        List<Road> nearby = new ArrayList<>();
        for (Road road : roads) {
            Rectangle bounds = road.path().getBounds();
            bounds.grow(110, 110);
            if (bounds.intersects(area) || road.motorway() != null) {
                nearby.add(road);
            }
        }
        slice.setAttribute(Road.ROADS, List.copyOf(nearby), true);
        Road.applyForExport(slice, null);
        return slice;
    }

    private static void readBlocks(WorldRegion world, Rectangle region, Rectangle area, int minY, int maxY,
                                   int[] rgb, byte[] shapes, ColourScheme colours, BooleanSupplier cancelled) {
        Map<Material, Integer> palette = new HashMap<>();
        for (int z = region.y; z < region.y + region.height; z++) {
            check(cancelled);
            for (int x = region.x; x < region.x + region.width; x++) {
                Chunk chunk = world.getChunk(x >> 4, z >> 4);
                if (chunk == null) {
                    continue;
                }
                int cx = x & 15, cz = z & 15;
                int top = chunk.getHighestNonAirBlock(cx, cz);
                int column = ((z - area.y) * area.width + x - area.x) * (maxY - minY);
                for (int y = minY; y <= Math.min(top, maxY - 1); y++) {
                    Material material = chunk.getMaterial(cx, y, cz);
                    if (material.air) {
                        continue;
                    }
                    int idx = column + y - minY;
                    rgb[idx] = palette.computeIfAbsent(material, m -> m.watery ? 0x386fbe : colours.getColour(m));
                    if (material.simpleName.endsWith("_slab")) {
                        String type = material.getProperty(TYPE);
                        shapes[idx] = "bottom".equals(type) ? (byte) 2 : "top".equals(type) ? (byte) 3 : (byte) 1;
                    } else {
                        shapes[idx] = 1;
                    }
                }
            }
        }
    }

    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException();
        }
    }

    public record Scene(int x, int y, int z, int width, int height, int depth, int[] colours, byte[] shapes, Camera start) {
        public int index(int wx, int wy, int wz) {
            if (wx < x || wx >= x + width || wy < y || wy >= y + height || wz < z || wz >= z + depth) {
                return -1;
            }
            return ((wz - z) * width + wx - x) * height + wy - y;
        }
    }

    private static final int RADIUS = 44;
}
