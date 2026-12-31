package com.privacylock;

import java.util.Random;

// Compile with LocationPlan.java and run with java -ea com.privacylock.LocationPlanTest.
public final class LocationPlanTest {
    public static void main(String[] args) {
        assert LocationPlan.intervalMillis(1, 0) == 1000;
        assert LocationPlan.intervalMillis(17, 1) == 1020000;
        assert LocationPlan.intervalMillis(8760, 2) == LocationPlan.MAX_INTERVAL;
        for (long value : new long[]{0, -1, 8761, Long.MAX_VALUE}) {
            try {
                LocationPlan.intervalMillis(value, 2);
                throw new AssertionError("Invalid duration accepted");
            } catch (IllegalArgumentException expected) {}
        }
        LocationPlan plan = new LocationPlan(new Random(42));
        plan.configure(LocationPlan.FIXED, 12, 170, 5, 1000, 0);
        plan.advance(999999);
        plan.shuffle(1000000);
        assert plan.lat == 12 && plan.lon == 170 && plan.next == 0;
        for (int mode = 1; mode <= 3; mode++) {
            for (int unit = 0; unit < 3; unit++) {
                long period = LocationPlan.intervalMillis(7, unit);
                plan.configure(mode, 25, 55, 5, 0, 0);
                double lat = plan.lat;
                plan.advance(99999999);
                assert plan.lat == lat && plan.next == 0;
                plan.configure(mode, 25, 55, 5, period, 100);
                plan.configure(mode, 25, 55, 5, period, 200);
                plan.advance(99 + period);
                assert plan.lat == lat && plan.next == 100 + period;
                plan.advance(100 + period);
                assert plan.lat != lat && plan.next == 100 + 2 * period;
                lat = plan.lat;
                plan.advance(350 + 10 * period);
                assert lat != plan.lat && plan.next == 100 + 11 * period;
                lat = plan.lat;
                plan.shuffle(500 + 10 * period);
                assert lat != plan.lat && plan.next == 500 + 11 * period;
            }
        }
        for (double center : new double[]{-90, -89.99, 0, 89.99, 90}) {
            for (double radius : new double[]{0.1, 5, 20000}) {
                plan.configure(LocationPlan.NEARBY, center, 179.999, radius, 0, 0);
                for (int i = 0; i < 1000; i++) {
                    plan.shuffle(i);
                    assert Math.abs(plan.lat) <= 90 && Math.abs(plan.lon) <= 180;
                    double a = Math.toRadians(center), b = Math.toRadians(plan.lat);
                    double dot = Math.sin(a) * Math.sin(b) + Math.cos(a) * Math.cos(b)
                            * Math.cos(Math.toRadians(plan.lon - 179.999));
                    assert Math.acos(Math.min(1, dot)) * 6371.0088 <= radius + 0.0001;
                }
            }
        }
        System.out.println("Location timing and 15,000 radius checks passed");
    }
}
