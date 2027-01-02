package org.pepsoft.worldpainter.tools;

import org.pepsoft.worldpainter.AbstractTool;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.WorldIO;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.layers.Biome;
import org.pepsoft.worldpainter.layers.DeciduousForest;
import org.pepsoft.worldpainter.layers.FloodWithLava;
import org.pepsoft.worldpainter.layers.Jungle;
import org.pepsoft.worldpainter.layers.NotPresent;
import org.pepsoft.worldpainter.layers.NotPresentBlock;
import org.pepsoft.worldpainter.layers.PineForest;
import org.pepsoft.worldpainter.layers.SwampLand;
import org.pepsoft.worldpainter.layers.Void;
import org.pepsoft.worldpainter.selection.SelectionBlock;
import org.pepsoft.worldpainter.selection.SelectionChunk;

import java.awt.Point;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE;
import static org.pepsoft.worldpainter.Dimension.Anchor.END_DETAIL;
import static org.pepsoft.worldpainter.Dimension.Anchor.NETHER_DETAIL;
import static org.pepsoft.worldpainter.Dimension.Anchor.NORMAL_DETAIL;

/** Extracts the supported surface data from a trusted WorldPainter project into a WPT project. */
public final class ConvertWorldToWpt extends AbstractTool {
    private ConvertWorldToWpt() {
    }

    public static void main(String[] args) {
        final PrintStream output = System.out;
        System.setOut(System.err);
        try {
            final boolean hasDimension = args.length > 2 && args[args.length - 1].startsWith("--dimension=");
            final int positionalCount = args.length - (hasDimension ? 1 : 0);
            if ((positionalCount != 2) && (positionalCount != 6)) {
                throw new IllegalArgumentException(
                        "Usage: ConvertWorldToWpt input.world output.wpt|- [tileX tileZ tilesWide tilesDeep]"
                                + " [--dimension=overworld|nether|end|all]");
            }
            final String dimensionName = hasDimension
                    ? args[args.length - 1].substring("--dimension=".length())
                    : "overworld";
            if ("all".equals(dimensionName) && positionalCount != 2) {
                throw new IllegalArgumentException("Select one dimension to import a tile rectangle.");
            }
            initialisePlatform();
            final WorldIO reader = new WorldIO();
            try (InputStream input = Files.newInputStream(Path.of(args[0]))) {
                reader.load(input);
            }
            final World2 world = reader.getWorld();
            final byte[] data;
            if ("all".equals(dimensionName)) {
                data = convertAll(world);
            } else {
                final Dimension.Anchor anchor = switch (dimensionName) {
                    case "overworld" -> NORMAL_DETAIL;
                    case "nether" -> NETHER_DETAIL;
                    case "end" -> END_DETAIL;
                    default -> throw new IllegalArgumentException("Unknown dimension: " + dimensionName);
                };
                final Dimension dimension = world.getDimension(anchor);
                if (dimension == null) {
                    throw new IllegalArgumentException("The project has no detail dimension for " + dimensionName + ".");
                }
                final TileArea area = positionalCount == 6
                        ? new TileArea(Integer.parseInt(args[2]), Integer.parseInt(args[3]),
                                Integer.parseInt(args[4]), Integer.parseInt(args[5]))
                        : TileArea.covering(dimension.getTileCoords());
                data = convert(dimension, area, dimensionId(anchor));
            }
            if ("-".equals(args[1])) {
                output.write(data);
                output.flush();
                if (output.checkError()) {
                    throw new java.io.IOException("Could not write the converted terrain.");
                }
            } else {
                Files.write(Path.of(args[1]), data, CREATE_NEW, WRITE);
            }
        } catch (Exception e) {
            System.err.println("Conversion failed: " + e);
            System.exit(1);
        }
    }

    private static byte dimensionId(Dimension.Anchor anchor) {
        return (byte) (anchor.equals(NETHER_DETAIL) ? 1 : anchor.equals(END_DETAIL) ? 2 : 0);
    }

    private static byte[] convertAll(World2 world) {
        final List<byte[]> entries = new ArrayList<>(3);
        for (Dimension.Anchor anchor : List.of(NORMAL_DETAIL, NETHER_DETAIL, END_DETAIL)) {
            final Dimension dimension = world.getDimension(anchor);
            if (dimension == null) {
                continue;
            }
            try {
                entries.add(convert(dimension, TileArea.covering(dimension.getTileCoords()), dimensionId(anchor)));
            } catch (IllegalArgumentException | ArithmeticException e) {
                throw new IllegalArgumentException(anchor.getDefaultName() + ": " + e.getMessage(), e);
            }
        }
        if (entries.isEmpty()) {
            throw new IllegalArgumentException("The project has no supported detail dimensions.");
        }
        if (entries.size() == 1) {
            return entries.get(0);
        }
        final int length = 9 + entries.stream().mapToInt(entry -> 4 + entry.length).sum();
        final ByteBuffer output = ByteBuffer.allocate(length).order(LITTLE_ENDIAN);
        output.put(new byte[] {'W', 'P', 'M', 'U', 'L', 'T', '0', '1'});
        output.put((byte) entries.size());
        for (byte[] entry : entries) {
            output.putInt(entry.length).put(entry);
        }
        return output.array();
    }

    private static byte[] convert(Dimension dimension, TileArea area, byte dimensionId) {
        boolean selectionEncoded = false;
        final Tile[][] tiles = new Tile[area.depth][area.width];
        for (int z = 0; z < area.depth; z++) {
            for (int x = 0; x < area.width; x++) {
                final Tile tile = dimension.getTile(area.x + x, area.z + z);
                if (tile == null) {
                    throw new IllegalArgumentException("Missing tile at " + (area.x + x) + ", " + (area.z + z)
                            + ". Select a fully populated rectangle of tiles.");
                }
                selectionEncoded |= tile.hasLayer(SelectionBlock.INSTANCE) || tile.hasLayer(SelectionChunk.INSTANCE);
                tiles[z][x] = tile;
            }
        }
        final int width = area.width * TILE_SIZE, depth = area.depth * TILE_SIZE;
        final boolean tagged = selectionEncoded || dimensionId != 0;
        final ByteBuffer output = ByteBuffer.allocate((tagged ? 17 : 16) + width * depth * 7).order(LITTLE_ENDIAN);
        output.put(new byte[] {'W', 'P', 'T', 'I', 'L', 'E', '0', (byte) (selectionEncoded ? '6' : tagged ? '5' : '4')});
        output.putInt(width).putInt(depth);
        if (tagged) {
            output.put(dimensionId);
        }
        for (int z = 0; z < depth; z++) {
            for (int x = 0; x < width; x++) {
                final Tile tile = tiles[z / TILE_SIZE][x / TILE_SIZE];
                writeColumn(output, tile, x % TILE_SIZE, z % TILE_SIZE, selectionEncoded);
            }
        }
        return output.array();
    }

    private static void writeColumn(ByteBuffer out, Tile tile, int x, int z, boolean selectionEncoded) {
        if (tile.getBitLayerValue(Void.INSTANCE, x, z)
                || tile.getBitLayerValue(NotPresent.INSTANCE, x, z)
                || tile.getBitLayerValue(NotPresentBlock.INSTANCE, x, z)) {
            throw new IllegalArgumentException("The selected area contains missing or void columns.");
        }
        final float height = tile.getHeight(x, z);
        final int water = tile.getWaterLevel(x, z);
        final boolean flooded = water > height && !tile.getBitLayerValue(FloodWithLava.INSTANCE, x, z);
        if (!Float.isFinite(height) || height < -64 || height > 320 || (flooded && water > 320)) {
            throw new IllegalArgumentException("The selected area contains elevations outside Y -64 to 320.");
        }
        out.putShort((short) Math.round((height + 64) / 384 * 65535));
        out.put((byte) switch (tile.getTerrain(x, z)) {
            case GRASS -> 1;
            case DIRT -> 2;
            case STONE -> 3;
            case SAND -> 4;
            case GRAVEL -> 5;
            default -> 0;
        });
        out.putShort(flooded ? (short) water : Short.MIN_VALUE);
        out.put((byte) switch (tile.getLayerValue(Biome.INSTANCE, x, z)) {
            case 1 -> 1; // Plains
            case 4 -> 2; // Forest
            case 2 -> 3; // Desert
            case 6 -> 4; // Swamp
            case 5 -> 5; // Taiga
            case 12 -> 6; // Snowy Plains
            case 0 -> 7; // Ocean
            default -> 0;
        });
        final int woodland = Math.max(
                Math.max(tile.getLayerValue(DeciduousForest.INSTANCE, x, z), tile.getLayerValue(PineForest.INSTANCE, x, z)),
                Math.max(tile.getLayerValue(SwampLand.INSTANCE, x, z), tile.getLayerValue(Jungle.INSTANCE, x, z)));
        final boolean selected = selectionEncoded &&
                (tile.getBitLayerValue(SelectionBlock.INSTANCE, x, z)
                        || tile.getBitLayerValue(SelectionChunk.INSTANCE, x, z));
        out.put((byte) (((woodland * 100 + 7) / 15) | (selected ? 0x80 : 0)));
    }

    private record TileArea(int x, int z, int width, int depth) {
        private TileArea {
            if (width < 1 || width > 16 || depth < 1 || depth > 16) {
                throw new IllegalArgumentException("Select between 1 and 16 tiles per side (up to 2048 blocks).");
            }
            if ((long) x + width - 1 > Integer.MAX_VALUE || (long) z + depth - 1 > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("The selected tile coordinates overflow.");
            }
        }

        static TileArea covering(Set<Point> coordinates) {
            if (coordinates.isEmpty()) {
                throw new IllegalArgumentException("The selected dimension contains no tiles.");
            }
            int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (Point point : coordinates) {
                minX = Math.min(minX, point.x);
                minZ = Math.min(minZ, point.y);
                maxX = Math.max(maxX, point.x);
                maxZ = Math.max(maxZ, point.y);
            }
            return new TileArea(minX, minZ,
                    Math.toIntExact((long) maxX - minX + 1), Math.toIntExact((long) maxZ - minZ + 1));
        }
    }
}
