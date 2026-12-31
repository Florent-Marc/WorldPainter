package org.pepsoft.util;

import org.junit.Test;

import java.util.BitSet;

import static org.junit.Assert.*;

public class PackedArrayCubeTest {
    @Test
    public void matchMinecraftPackingIncludingPadding() {
        for (boolean legacy : new boolean[] {false, true}) {
            for (int paletteSize : new int[] {1, 2, 16, 17, 33, 65, 129, 257, 513, 1025, 2049}) {
                check(16, 4, paletteSize, legacy);
            }
        }
        for (int paletteSize : new int[] {1, 2, 3, 5, 9, 17, 33}) {
            check(4, 1, paletteSize, false);
        }
    }

    private void check(int size, int minBits, int paletteSize, boolean legacy) {
        PackedArrayCube<Integer> cube = new PackedArrayCube<>(size, minBits, legacy, Integer.class);
        int n = size * size * size;
        int bits = Math.max(minBits, 32 - Integer.numberOfLeadingZeros(paletteSize - 1));
        int perLong = 64 / bits;
        int length = legacy ? n * bits / 64 : (n + perLong - 1) / perLong;
        BitSet reference = new BitSet();
        for (int i = 0; i < n; i++) {
            int value = i == n - 1 ? 0 : i % paletteSize;
            cube.setValue(i % size, i / size % size, i / (size * size), value == 0 ? null : value);
            int offset = legacy ? i * bits : i / perLong * 64 + i % perLong * bits;
            for (int b = 0; b < bits; b++) {
                reference.set(offset + b, (value & (1 << b)) != 0);
            }
        }
        PackedArrayCube<Integer>.PackedData packed = cube.pack(0);
        assertEquals(length, packed.data.length);
        assertEquals(reference, BitSet.valueOf(packed.data));
        assertEquals(paletteSize, packed.palette.length);
        for (int i = 0; i < paletteSize; i++) {
            assertEquals(Integer.valueOf(i), packed.palette[i]);
        }
    }
}
