package org.pepsoft.worldpainter;

import org.junit.Test;
import org.pepsoft.util.undo.UndoManager;
import org.pepsoft.worldpainter.Road.Node;

import java.awt.Point;
import java.io.*;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;
import static org.pepsoft.worldpainter.Dimension.Anchor.NORMAL_DETAIL;
import static org.pepsoft.worldpainter.Road.ROADS;

public class RoadTest {
    private final Dimension dimension = new World2(DefaultPlugin.JAVA_ANVIL_1_19, 42,
            TileFactoryFactory.createFlatTileFactory(42, Terrain.GRASS, -64, 320, 70, 62, false, false))
            .getDimension(NORMAL_DETAIL);
    private final Road line = new Road(List.of(new Node(-5, 10), new Node(10, 10)), 3, Terrain.COBBLESTONE, false);

    @Test
    public void exportOnlyTouchesSelectedTilesAndRollsBack() {
        dimension.addTile(new Tile(-1, 0, -64, 320));
        dimension.addTile(new Tile(0, 0, -64, 320));
        dimension.setAttribute(ROADS, List.of(line), true);
        Terrain original = dimension.getTerrainAt(2, 10);
        dimension.registerUndoManager(new UndoManager());
        dimension.rememberChanges();
        Road.applyForExport(dimension, Set.of(new Point(0, 0)));
        assertSame(original, dimension.getTerrainAt(-1, 10));
        for (int y = 9; y <= 11; y++) {
            assertSame(Terrain.COBBLESTONE, dimension.getTerrainAt(2, y));
        }
        assertSame(original, dimension.getTerrainAt(2, 12));
        assertTrue(dimension.undoChanges());
        assertSame(original, dimension.getTerrainAt(2, 10));
    }

    @Test
    public void styledRoadExportsMarkingsAndLevelsRoadbed() {
        Tile tile = new Tile(0, 0, -64, 320);
        for (int x = 0; x < Constants.TILE_SIZE; x++) {
            for (int y = 0; y < Constants.TILE_SIZE; y++) {
                tile.setHeight(x, y, (x == 28 && y == 32) ? 80 : 64 + (y - 32) * 0.125f);
            }
        }
        dimension.addTile(tile);
        Road road = new Road(List.of(new Node(8, 32), new Node(64, 32)), 11,
                Terrain.GREY_STAINED_CLAY, false, Terrain.DIORITE, true, true);
        dimension.setAttribute(ROADS, List.of(road), true);
        dimension.registerUndoManager(new UndoManager());
        dimension.rememberChanges();

        Road.applyForExport(dimension, null);

        assertSame(Terrain.DIORITE, dimension.getTerrainAt(9, 32));
        assertSame(Terrain.GREY_STAINED_CLAY, dimension.getTerrainAt(12, 32));
        assertSame(Terrain.GREY_STAINED_CLAY, dimension.getTerrainAt(12, 36));
        assertSame(Terrain.DIORITE, dimension.getTerrainAt(12, 37));
        assertEquals(64.75f, dimension.getHeightAt(28, 38), 0);
        assertTrue(dimension.getHeightAt(28, 32) < 70);
        assertEquals(dimension.getHeightAt(28, 32), dimension.getHeightAt(28, 37), 0);
        assertTrue(dimension.undoChanges());
        assertEquals(80f, dimension.getHeightAt(28, 32), 0);
    }

    @Test
    public void editUndoRedoAndSave() throws Exception {
        UndoManager history = new UndoManager();
        dimension.registerUndoManager(history);
        dimension.armSavePoint();
        dimension.setAttribute(ROADS, List.of(line), true);
        dimension.armSavePoint();
        Road bend = new Road(List.of(new Node(0, 0), new Node(10, 10), new Node(20, 0)), 5, Terrain.GRAVEL, true, Terrain.ANDESITE, true, true);
        dimension.setAttribute(ROADS, List.of(bend), true);
        assertTrue(history.undo());
        assertEquals(List.of(line), dimension.getAttribute(ROADS));
        assertTrue(history.redo());
        assertEquals(List.of(bend), dimension.getAttribute(ROADS));
        assertTrue(bend.stroke().createStrokedShape(bend.path()).contains(10.5, 10.5));
        assertFalse(new java.awt.BasicStroke(1).createStrokedShape(bend.path()).contains(5.5, 5.5));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ObjectOutputStream stream = new ObjectOutputStream(out)) {
            stream.writeObject(dimension.getWorld());
        }
        try (ObjectInputStream stream = new ObjectInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            World2 world = (World2) stream.readObject();
            assertEquals(List.of(bend), world.getDimension(NORMAL_DETAIL).getAttribute(ROADS));
        }
    }
}
