package org.pepsoft.worldpainter.painting;

import org.junit.Test;
import org.pepsoft.worldpainter.*;
import org.pepsoft.worldpainter.brushes.SymmetricBrush;

import static org.junit.Assert.*;
import static org.pepsoft.worldpainter.Dimension.Anchor.NORMAL_DETAIL;

public class TerrainPaintTest {
    @Test
    public void negativeCoordinatesAndMissingTiles() {
        TileFactory factory = TileFactoryFactory.createFlatTileFactory(42, Terrain.GRASS, -64, 320, 70, 62, false, false);
        Dimension dimension = new World2(DefaultPlugin.JAVA_ANVIL_1_19, 42, factory).getDimension(NORMAL_DETAIL);
        dimension.addTile(new Tile(-1, -1, -64, 320));
        dimension.addTile(new Tile(0, -1, -64, 320));
        TerrainPaint paint = new TerrainPaint(Terrain.SAND);
        SymmetricBrush brush = SymmetricBrush.CONSTANT_CIRCLE.clone();
        brush.setRadius(70);
        paint.setBrush(brush);
        paint.setDither(false);
        dimension.setEventsInhibited(true);
        try {
            paint.apply(dimension, -1, -3, 1f);
        } finally {
            dimension.setEventsInhibited(false);
        }
        assertNull(dimension.getTile(0, 0));
        for (int x = -128; x < 128; x++) {
            for (int y = -128; y < 0; y++) {
                assertEquals(brushContains(x, y), dimension.getTerrainAt(x, y) == Terrain.SAND);
            }
        }
    }

    private boolean brushContains(int x, int y) {
        return (x + 1) * (x + 1) + (y + 3) * (y + 3) <= 70 * 70;
    }
}
