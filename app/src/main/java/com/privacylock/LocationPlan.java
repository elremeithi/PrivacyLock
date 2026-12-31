package com.privacylock;

import java.util.Random;

/** One continuous mock session. All times are elapsed milliseconds, not wall time. */
final class LocationPlan {
    static final int FIXED = 0, NEARBY = 1, CITY = 2, WORLD = 3;
    static final long MAX_INTERVAL = 365L * 24 * 60 * 60 * 1000;
    static final double MAX_RADIUS = 20000;
    private static final double EARTH_KM = 6371.0088;
    private static final double[][] CITIES = {
            {25.2048, 55.2708}, {24.4539, 54.3773}, {51.5072, -0.1276}, {48.8566, 2.3522}, {52.5200, 13.4050}, {41.9028, 12.4964},
            {40.4168, -3.7038}, {59.3293, 18.0686}, {55.7558, 37.6173}, {41.0082, 28.9784}, {30.0444, 31.2357}, {-1.2921, 36.8219},
            {6.5244, 3.3792}, {-33.9249, 18.4241}, {19.0760, 72.8777}, {28.6139, 77.2090}, {13.7563, 100.5018}, {1.3521, 103.8198},
            {35.6762, 139.6503}, {37.5665, 126.9780}, {31.2304, 121.4737}, {22.3193, 114.1694}, {-33.8688, 151.2093}, {-37.8136, 144.9631},
            {-36.8485, 174.7633}, {40.7128, -74.0060}, {34.0522, -118.2437}, {41.8781, -87.6298}, {43.6532, -79.3832}, {49.2827, -123.1207},
            {19.4326, -99.1332}, {-23.5505, -46.6333}, {-34.6037, -58.3816}, {-12.0464, -77.0428}, {4.7110, -74.0721}, {64.1466, -21.9426},
            {60.1699, 24.9384}, {50.0755, 14.4378}, {47.4979, 19.0402}, {38.7223, -9.1393}};

    private final Random random;
    private int mode = -1, lastCity = -1;
    private double centerLat, centerLon, radius;
    private long interval;
    long next;
    double lat, lon;

    LocationPlan(Random random) { this.random = random; }

    static long intervalMillis(long value, int unit) {
        long factor = switch (unit) {
            case 0 -> 1000;
            case 1 -> 60000;
            case 2 -> 3600000;
            default -> throw new IllegalArgumentException();
        };
        if (value < 1 || value > MAX_INTERVAL / factor) throw new IllegalArgumentException();
        return value * factor;
    }

    void configure(int type, double a, double b, double km, long period, long now) {
        if (type < FIXED || type > WORLD) type = FIXED;
        if (!Double.isFinite(a) || Math.abs(a) > 90) a = 25.2048;
        if (!Double.isFinite(b) || Math.abs(b) > 180) b = 55.2708;
        if (!Double.isFinite(km) || km < 0.1 || km > MAX_RADIUS) km = 5;
        if (type == FIXED || period < 1000 || period > MAX_INTERVAL) period = 0;
        boolean changed = type != mode
                || (type <= NEARBY && (centerLat != a || centerLon != b))
                || (type == NEARBY && radius != km);
        mode = type;
        centerLat = a;
        centerLon = b;
        radius = km;
        if (period != interval || changed) next = period == 0 ? 0 : now + period;
        interval = period;
        if (changed) pick();
    }

    void shuffle(long now) {
        if (mode == FIXED) return;
        pick();
        next = interval == 0 ? 0 : now + interval;
    }

    void advance(long now) {
        if (next == 0 || now < next) return;
        // Skip missed periods after sleep without a burst of updates or timer drift.
        next += ((now - next) / interval + 1) * interval;
        pick();
    }

    private void pick() {
        switch (mode) {
            case FIXED -> { lat = centerLat; lon = centerLon; }
            case CITY -> {
                int i = random.nextInt(CITIES.length - (lastCity < 0 ? 0 : 1));
                if (lastCity >= 0 && i >= lastCity) i++;
                lastCity = i;
                nearby(CITIES[i][0], CITIES[i][1], 2);
            }
            case WORLD -> {
                lat = Math.toDegrees(Math.asin(2 * random.nextDouble() - 1));
                lon = random.nextDouble() * 360 - 180;
            }
            case NEARBY -> nearby(centerLat, centerLon, radius);
        }
    }

    // Uniform surface area in a spherical cap. Rotate a local vector to the
    // center latitude so the poles and date line need no special cases.
    private void nearby(double a, double b, double km) {
        double d = 2 * Math.asin(Math.sqrt(random.nextDouble()) * Math.sin(km / (2 * EARTH_KM)));
        double bearing = 2 * Math.PI * random.nextDouble();
        double phi = Math.toRadians(a);
        double north = Math.sin(d) * Math.cos(bearing);
        double east = Math.sin(d) * Math.sin(bearing);
        double x = Math.cos(phi) * Math.cos(d) - Math.sin(phi) * north;
        double z = Math.sin(phi) * Math.cos(d) + Math.cos(phi) * north;
        lat = Math.toDegrees(Math.atan2(z, Math.hypot(x, east)));
        lon = (b + Math.toDegrees(Math.atan2(east, x)) + 540) % 360 - 180;
    }
}
