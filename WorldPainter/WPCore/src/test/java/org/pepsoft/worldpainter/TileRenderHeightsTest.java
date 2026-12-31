package org.pepsoft.worldpainter;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE;

public class TileRenderHeightsTest {
    @Test
    public void cachedHeightsMatchIndividualReads() {
        checkHeights(new Tile(0, 0, 0, 256));
        checkHeights(new Tile(0, 0, -64, 320));
    }

    private void checkHeights(Tile tile) {
        final int size = TILE_SIZE * TILE_SIZE;
        float[] heights = new float[size];
        int[] rounded = new int[size], fluids = new int[size];
        tile.copyRenderHeights(heights, rounded, fluids);
        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int range = tile.getMaxHeight() - tile.getMinHeight();
                tile.setHeight(x, y, tile.getMinHeight() + (x + 7 * y) % range + 0.5f);
                tile.setWaterLevel(x, y, tile.getMinHeight() + (5 * x + y) % range);
            }
        }
        tile.copyRenderHeights(heights, rounded, fluids);
        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int i = x + y * TILE_SIZE;
                assertEquals(tile.getHeight(x, y), heights[i], 0.0f);
                assertEquals(tile.getIntHeight(x, y), rounded[i]);
                assertEquals(tile.getWaterLevel(x, y), fluids[i]);
            }
        }
    }
}
