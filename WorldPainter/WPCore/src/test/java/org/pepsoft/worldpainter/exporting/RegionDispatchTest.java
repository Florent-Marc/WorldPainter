package org.pepsoft.worldpainter.exporting;

import org.junit.Test;

import java.awt.Point;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class RegionDispatchTest {
    @Test
    public void sparseRowsKeepFixupOrder() {
        List<Point> expected = List.of(new Point(-90000, -1), new Point(1, -2),
                new Point(1, -1), new Point(0, 0), new Point(90000, 70000));
        assertEquals(expected, AbstractWorldExporter.orderRegions(new HashSet<>(expected)));
    }

    @Test
    public void workersClaimEveryRegionOnce() throws InterruptedException {
        List<Point> regions = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            regions.add(new Point(i, 1));
        }
        ThreadPoolExecutor pool = (ThreadPoolExecutor) Executors.newFixedThreadPool(3);
        Map<Point, Integer> counts = new ConcurrentHashMap<>();
        try {
            AbstractWorldExporter.dispatchRegions(pool, 3, regions, new AtomicBoolean(), p -> counts.merge(p, 1, Integer::sum));
        } finally {
            pool.shutdown();
        }
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(3, pool.getCompletedTaskCount());
        assertEquals(new HashSet<>(regions), counts.keySet());
        assertEquals(Set.of(1), new HashSet<>(counts.values()));
    }

    @Test
    public void cancellationStopsClaims() throws InterruptedException {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        AtomicBoolean abort = new AtomicBoolean();
        AtomicInteger calls = new AtomicInteger();
        try {
            AbstractWorldExporter.dispatchRegions(pool, 1, List.of(new Point(), new Point(1, 0)), abort, p -> {
                calls.incrementAndGet();
                abort.set(true);
            });
        } finally {
            pool.shutdown();
        }
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(1, calls.get());
    }
}
