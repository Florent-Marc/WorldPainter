package org.pepsoft.worldpainter.operations;

import java.util.Arrays;

/** The 11 columns needed by Smooth, including its five-block margin. */
final class SmoothingWindow {
    SmoothingWindow(int height) {
        columns = new float[WIDTH][height];
        for (float[] column : columns) {
            Arrays.fill(column, MISSING);
        }
        sums = new double[height];
        counts = new int[height];
        exceptions = new int[height];
    }

    void push(int y, float height) {
        final float old = columns[next][y];
        if (old != MISSING) {
            sums[y] -= old;
            counts[y]--;
            if (!exact(old)) {
                exceptions[y]--;
            }
        }
        columns[next][y] = height;
        if (height != MISSING) {
            sums[y] += height;
            counts[y]++;
            if (!exact(height)) {
                exceptions[y]++;
            }
        }
    }

    void advance() {
        next = (next + 1) % WIDTH;
    }

    float centre(int y) {
        float height = columns[(next + 5) % WIDTH][y];
        return height == MISSING ? 0f : height;
    }

    float average(int y) {
        double total = 0;
        int count = 0;
        for (int row = y - 5; row <= y + 5; row++) {
            if (exceptions[row] != 0) {
                return orderedAverage(y);
            }
            total += sums[row];
            count += counts[row];
        }
        return (float) total / count;
    }

    // 121 samples at 1/256 precision in this range sum exactly in a float.
    // Outside it, keep the original addition order to preserve rounding.
    private static boolean exact(float height) {
        return Math.abs(height) <= 512 && height * 256 == (int) (height * 256);
    }

    private float orderedAverage(int y) {
        float total = 0;
        int count = 0;
        for (int x = 0; x < WIDTH; x++) {
            float[] column = columns[(next + x) % WIDTH];
            for (int row = y - 5; row <= y + 5; row++) {
                if (column[row] != MISSING) {
                    total += column[row];
                    count++;
                }
            }
        }
        return total / count;
    }

    private static final float MISSING = -Float.MAX_VALUE;
    private static final int WIDTH = 11;
    private final float[][] columns;
    private final double[] sums;
    private final int[] counts, exceptions;
    private int next;
}
