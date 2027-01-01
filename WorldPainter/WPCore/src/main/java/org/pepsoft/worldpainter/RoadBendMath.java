package org.pepsoft.worldpainter;

import java.nio.file.Path;

import org.slf4j.LoggerFactory;

/** Batch curvature calculation with an opt-in Rust backend on Java 17. */
final class RoadBendMath {
    private RoadBendMath() {}

    static double[] radii(double[] coordinates) {
        return Native.ENABLED ? nativeRadii(coordinates) : javaRadii(coordinates);
    }

    static boolean usesRust() {
        return Native.ENABLED;
    }

    static double[] javaRadii(double[] coordinates) {
        double[] results = new double[coordinates.length / 8];
        for (int i = 0; i < results.length; i++) {
            results[i] = minimumRadius(coordinates, i * 8);
        }
        return results;
    }

    private static double minimumRadius(double[] p, int offset) {
        double x = p[offset], y = p[offset + 1];
        double x1 = p[offset + 2], y1 = p[offset + 3];
        double x2 = p[offset + 4], y2 = p[offset + 5];
        double x3 = p[offset + 6], y3 = p[offset + 7];
        double radius = Double.POSITIVE_INFINITY;
        for (int sample = 0; sample <= 24; sample++) {
            double t = sample / 24.0, s = 1 - t;
            double dx = 3 * (s * s * (x1 - x) + 2 * t * s * (x2 - x1) + t * t * (x3 - x2));
            double dy = 3 * (s * s * (y1 - y) + 2 * t * s * (y2 - y1) + t * t * (y3 - y2));
            double ddx = 6 * (s * (x2 - 2 * x1 + x) + t * (x3 - 2 * x2 + x1));
            double ddy = 6 * (s * (y2 - 2 * y1 + y) + t * (y3 - 2 * y2 + y1));
            double speed = Math.hypot(dx, dy), turn = Math.abs(dx * ddy - dy * ddx);
            if (speed < 1e-8) {
                return 0;
            }
            if (turn > 1e-8) {
                radius = Math.min(radius, speed * speed * speed / turn);
            }
        }
        return radius;
    }

    private static native int nativeVersion();

    private static native double[] nativeRadii(double[] coordinates);

    private static final class Native {
        static final boolean ENABLED = load();

        private static boolean load() {
            String library = System.getProperty("org.pepsoft.worldpainter.rustRoadMath");
            if (library == null || library.isBlank()) {
                return false;
            }
            try {
                System.load(Path.of(library).toAbsolutePath().toString());
                if (nativeVersion() != 1) {
                    throw new UnsatisfiedLinkError("Unsupported road-math native API version");
                }
                return true;
            } catch (LinkageError | RuntimeException e) {
                LoggerFactory.getLogger(RoadBendMath.class).warn("Could not load Rust road math; using Java", e);
                return false;
            }
        }
    }
}
