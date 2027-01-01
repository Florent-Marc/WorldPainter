package org.pepsoft.worldpainter;

import org.junit.Test;

import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class RoadBendMathTest {
    @Test
    public void selectedBackendMatchesJavaForBatches() {
        double[] curves = new double[128 * 8];
        Random random = new Random(743);
        for (int i = 16; i < curves.length; i++) {
            curves[i] = random.nextDouble() * 4000 - 2000;
        }
        // The first cubic is stationary; the second is straight.
        curves[10] = 1;
        curves[12] = 2;
        curves[14] = 3;

        if (Boolean.getBoolean("org.pepsoft.worldpainter.requireRustRoadMath")) {
            assertTrue("The tests requested the Rust backend", RoadBendMath.usesRust());
        }
        double[] fromJava = RoadBendMath.javaRadii(curves);
        double[] actual = RoadBendMath.radii(curves);
        assertEquals(0, actual[0], 0);
        assertEquals(Double.POSITIVE_INFINITY, actual[1], 0);
        assertEquals(fromJava.length, actual.length);
        for (int i = 0; i < actual.length; i++) {
            double tolerance = Double.isFinite(fromJava[i]) ? Math.max(1e-10, Math.abs(fromJava[i]) * 1e-12) : 0;
            assertEquals("Cubic " + i, fromJava[i], actual[i], tolerance);
        }
        assertEquals(0, RoadBendMath.radii(new double[0]).length);
    }
}
