package org.pepsoft.worldpainter;

import org.junit.Test;
import org.pepsoft.util.undo.UndoManager;

import static org.junit.Assert.*;

public class TerrainUndoTest {
    @Test
    public void unchangedTerrainLeavesHistoryClean() {
        Tile tile = new Tile(0, 0, -64, 320);
        tile.setTerrain(0, 0, Terrain.GRASS);
        UndoManager history = new UndoManager();
        tile.register(history);
        history.savePoint();
        tile.setTerrain(0, 0, Terrain.GRASS);
        assertFalse(history.isDirty());
        tile.setTerrain(0, 0, Terrain.SAND);
        assertTrue(history.undo());
        assertSame(Terrain.GRASS, tile.getTerrain(0, 0));
        assertTrue(history.redo());
        assertSame(Terrain.SAND, tile.getTerrain(0, 0));
    }
}
