package org.pepsoft.worldpainter.tools;

import org.pepsoft.worldpainter.AbstractTool;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Terrain;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.TileFactoryFactory;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.WorldIO;
import org.pepsoft.worldpainter.layers.Biome;
import org.pepsoft.worldpainter.layers.DeciduousForest;
import org.pepsoft.worldpainter.layers.Void;
import org.pepsoft.worldpainter.selection.SelectionBlock;

import java.awt.Point;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.ByteOrder.LITTLE_ENDIAN;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE;
import static org.pepsoft.worldpainter.DefaultPlugin.JAVA_ANVIL_1_19;
import static org.pepsoft.worldpainter.Dimension.Anchor.END_DETAIL;
import static org.pepsoft.worldpainter.Dimension.Anchor.NETHER_DETAIL;
import static org.pepsoft.worldpainter.Dimension.Anchor.NORMAL_DETAIL;

/** Creates a new Java WorldPainter project from a Rust terrain file. */
public final class ConvertWptToWorld extends AbstractTool {
    private static final int MAX_SIDE = 2048;
    private static final int MIN_Y = -64;
    private static final int MAX_Y_EXCLUSIVE = 320;
    private static final Terrain[] MATERIALS = {
            null, Terrain.GRASS, Terrain.DIRT, Terrain.STONE, Terrain.SAND, Terrain.GRAVEL
    };
    private static final int[] BIOMES = {255, 1, 4, 2, 6, 5, 12, 0};

    private ConvertWptToWorld() {
    }

    public static void main(String[] args) {
        try {
            if (args.length != 2 && args.length != 3) {
                throw new IllegalArgumentException(
                        "Usage: ConvertWptToWorld input.wpt|- output.world [--dimension=overworld|nether|end]");
            }
            final Dimension.Anchor anchor = args.length == 2 ? null : switch (args[2]) {
                case "--dimension=overworld" -> NORMAL_DETAIL;
                case "--dimension=nether" -> NETHER_DETAIL;
                case "--dimension=end" -> END_DETAIL;
                default -> throw new IllegalArgumentException("Unknown dimension option: " + args[2]);
            };
            final Path output = Path.of(args[1]);
            initialisePlatform();
            final World2 world;
            try (InputStream input = "-".equals(args[0]) ? System.in : Files.newInputStream(Path.of(args[0]))) {
                world = convert(input, output.getFileName().toString(), anchor);
            }
            final OutputStream stream = Files.newOutputStream(output, CREATE_NEW, WRITE);
            try (stream) {
                new WorldIO(world).save(stream);
            } catch (IOException | RuntimeException e) {
                try {
                    Files.deleteIfExists(output);
                } catch (IOException cleanupError) {
                    e.addSuppressed(cleanupError);
                }
                throw e;
            }
        } catch (Exception e) {
            System.err.println("Conversion failed: " + e);
            System.exit(1);
        }
    }

    private static World2 convert(InputStream input, String name, Dimension.Anchor requestedAnchor) throws IOException {
        final var factory = TileFactoryFactory.createFlatTileFactory(
                0, Terrain.GRASS, MIN_Y, MAX_Y_EXCLUSIVE, 64, MIN_Y, false, false);
        final World2 world = new World2(JAVA_ANVIL_1_19, 0, factory);
        world.setName(name.replaceFirst("(?i)\\.world$", ""));
        final PushbackInputStream source = new PushbackInputStream(input, 8);
        final byte[] magic = source.readNBytes(8);
        if ("WPMULT01".equals(new String(magic, US_ASCII))) {
            if (requestedAnchor != null) {
                throw new IOException("A dimension override requires a single-terrain WPT.");
            }
            final int count = source.read();
            if (count < 2 || count > 3) {
                throw new IOException("Invalid WPT dimension count.");
            }
            for (int i = 0; i < count; i++) {
                final byte[] size = source.readNBytes(4);
                if (size.length != 4) {
                    throw new EOFException("Incomplete WPT dimension size.");
                }
                final int length = ByteBuffer.wrap(size).order(LITTLE_ENDIAN).getInt();
                if (length < 16 || length > 17 + MAX_SIDE * MAX_SIDE * 7) {
                    throw new IOException("Invalid WPT dimension size.");
                }
                final byte[] data = source.readNBytes(length);
                if (data.length != length) {
                    throw new EOFException("Incomplete WPT dimension.");
                }
                readTerrain(new ByteArrayInputStream(data), world, null);
            }
            if (source.read() != -1) {
                throw new IOException("Unexpected data after the last WPT dimension.");
            }
        } else {
            source.unread(magic);
            readTerrain(source, world, requestedAnchor);
        }
        final Dimension overworld = world.getDimension(NORMAL_DETAIL);
        if (overworld.getTileCount() == 0) {
            // WorldPainter Java opens on the Overworld and expects it to have tiles.
            overworld.addTile(factory.createTile(0, 0));
            world.setSpawnPoint(new Point(TILE_SIZE / 2, TILE_SIZE / 2));
        }
        return world;
    }

    private static void readTerrain(InputStream input, World2 world, Dimension.Anchor requestedAnchor) throws IOException {
        final byte[] header = input.readNBytes(16);
        if (header.length != 16) {
            throw new EOFException("Incomplete WPT header.");
        }
        final String version = new String(header, 0, 8, US_ASCII);
        final int stride = switch (version) {
            case "WPTILE01" -> 3;
            case "WPTILE02" -> 5;
            case "WPTILE03" -> 6;
            case "WPTILE04", "WPTILE05", "WPTILE06" -> 7;
            default -> throw new IOException("Unknown WPT format.");
        };
        final ByteBuffer size = ByteBuffer.wrap(header, 8, 8).order(LITTLE_ENDIAN);
        final int width = size.getInt(), depth = size.getInt();
        if (width < 1 || width > MAX_SIDE || depth < 1 || depth > MAX_SIDE) {
            throw new IOException("Invalid WPT dimensions.");
        }
        final boolean selectionEncoded = "WPTILE06".equals(version);
        final Dimension.Anchor storedAnchor = (selectionEncoded || "WPTILE05".equals(version)) ? switch (input.read()) {
            case 0 -> NORMAL_DETAIL;
            case 1 -> NETHER_DETAIL;
            case 2 -> END_DETAIL;
            default -> throw new IOException("Unknown or missing WPT dimension.");
        } : NORMAL_DETAIL;
        final Dimension.Anchor anchor = requestedAnchor != null ? requestedAnchor : storedAnchor;
        final int length = width * depth * stride;
        final byte[] data = input.readNBytes(length);
        if (data.length != length || input.read() != -1) {
            throw new IOException("Invalid WPT data length.");
        }
        final ByteBuffer cells = ByteBuffer.wrap(data).order(LITTLE_ENDIAN);
        final Dimension overworld = world.getDimension(NORMAL_DETAIL);
        final Dimension existing = world.getDimension(anchor);
        if (existing != null && (!anchor.equals(NORMAL_DETAIL) || existing.getTileCount() != 0)) {
            throw new IOException("Duplicate WPT dimension: " + anchor.getDefaultName());
        }
        final Dimension target;
        if (anchor.equals(NORMAL_DETAIL)) {
            target = overworld;
            world.setSpawnPoint(new Point(width / 2, depth / 2));
        } else {
            target = new Dimension(world, anchor.getDefaultName(), 0, overworld.getTileFactory(), anchor);
            world.addDimension(target);
        }
        for (int tileZ = 0; tileZ * TILE_SIZE < depth; tileZ++) {
            for (int tileX = 0; tileX * TILE_SIZE < width; tileX++) {
                final Tile tile = new Tile(tileX, tileZ, MIN_Y, MAX_Y_EXCLUSIVE);
                for (int z = 0; z < TILE_SIZE; z++) {
                    final int worldZ = tileZ * TILE_SIZE + z;
                    for (int x = 0; x < TILE_SIZE; x++) {
                        final int worldX = tileX * TILE_SIZE + x;
                        if (worldX < width && worldZ < depth) {
                            cells.position((worldZ * width + worldX) * stride);
                            readColumn(cells, stride, tile, x, z, selectionEncoded);
                        } else {
                            tile.setBitLayerValue(Void.INSTANCE, x, z, true);
                        }
                    }
                }
                target.addTile(tile);
            }
        }
    }

    private static void readColumn(ByteBuffer cells, int stride, Tile tile, int x, int z, boolean selectionEncoded) throws IOException {
        final int sample = Short.toUnsignedInt(cells.getShort());
        final int material = Byte.toUnsignedInt(cells.get());
        final int water = stride >= 5 ? cells.getShort() : Short.MIN_VALUE;
        final int biome = stride >= 6 ? Byte.toUnsignedInt(cells.get()) : 0;
        final int woodlandByte = stride >= 7 ? Byte.toUnsignedInt(cells.get()) : 0;
        final int woodland = selectionEncoded ? woodlandByte & 0x7f : woodlandByte;
        if (material >= MATERIALS.length || biome >= BIOMES.length || woodland > 100
                || (water != Short.MIN_VALUE && (water < MIN_Y || water > MAX_Y_EXCLUSIVE))) {
            throw new IOException("Invalid WPT column data.");
        }
        final int rawHeight = Math.min((MAX_Y_EXCLUSIVE - 1 - MIN_Y) * 256,
                (int) Math.round(sample * ((MAX_Y_EXCLUSIVE - MIN_Y) * 256.0 / 65535)));
        final boolean flooded = water != Short.MIN_VALUE && (water - MIN_Y) * 256 > rawHeight;
        tile.setRawHeight(x, z, rawHeight);
        tile.setWaterLevel(x, z, water == Short.MIN_VALUE ? MIN_Y : Math.min(water, MAX_Y_EXCLUSIVE - 1));
        tile.setTerrain(x, z, material == 0 ? (flooded ? Terrain.SAND : Terrain.GRASS) : MATERIALS[material]);
        if (biome != 0) {
            tile.setLayerValue(Biome.INSTANCE, x, z, BIOMES[biome]);
        }
        if (selectionEncoded && (woodlandByte & 0x80) != 0) {
            tile.setBitLayerValue(SelectionBlock.INSTANCE, x, z, true);
        }
        if (woodland != 0) {
            tile.setLayerValue(DeciduousForest.INSTANCE, x, z, (woodland * 15 + 50) / 100);
        }
    }
}
