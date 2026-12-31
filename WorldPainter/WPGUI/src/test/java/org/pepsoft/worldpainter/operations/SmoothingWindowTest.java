package org.pepsoft.worldpainter.operations;

import org.junit.Test;
import java.util.Random;
import static org.junit.Assert.assertEquals;

public class SmoothingWindowTest {
    @Test
    public void matchOrderedAveragesAtEdgesAndAcrossWraps() {
        Random random = new Random(42);
        float[][] heights = new float[100][43];
        SmoothingWindow window = new SmoothingWindow(43);
        for (int x = 0; x < heights.length; x++) {
            for (int y = 0; y < 43; y++) {
                float value = random.nextInt(384 * 256) / 256f - 64;
                if (x == 27) {
                    value += 2048;
                }
                if (x < 15 || y < 5 || random.nextInt(8) == 0) {
                    value = -Float.MAX_VALUE;
                }
                window.push(y, heights[x][y] = value);
            }
            window.advance();
            if (x >= 10) {
                for (int y = 5; y < 38; y++) {
                    float sum = 0;
                    int count = 0;
                    for (int i = x - 10; i <= x; i++) {
                        for (int j = y - 5; j <= y + 5; j++) {
                            if (heights[i][j] != -Float.MAX_VALUE) {
                                sum += heights[i][j];
                                count++;
                            }
                        }
                    }
                    assertEquals(sum / count, window.average(y), 0f);
                    float centre = heights[x - 5][y];
                    assertEquals(centre == -Float.MAX_VALUE ? 0f : centre, window.centre(y), 0f);
                }
            }
        }
    }
}
