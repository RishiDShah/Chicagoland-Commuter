package com.chicagoland.commuter.streets;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Typical city traffic by region, weekday and hour, from the City of Chicago Traffic Tracker
 * (see src/main/resources/data/chicago-traffic-by-region.csv).
 *
 * <p>GraphHopper's driving times assume normal speeds on every road. For the part of a route inside
 * the city, this stretches the time by how much slower traffic usually is at that hour compared with
 * the region's free-flowing speed late at night. Suburban parts keep GraphHopper's times.
 */
@Component
public class TrafficModel {

    /** Never assume traffic makes a city stretch more than this much slower. */
    static final double MAX_SLOWDOWN = 2.5;

    record Region(int id, String name, double west, double east, double south, double north,
                  double[] speed /* index: (dayOfWeek-1)*24 + hour */, double freeFlow) {
        boolean contains(double lat, double lon) {
            return lat >= south && lat <= north && lon >= west && lon <= east;
        }
    }

    private final List<Region> regions;

    public TrafficModel() {
        this.regions = load();
    }

    /** How many times longer the city part of a route takes at {@code when} (1.0 = no slowdown). */
    public double slowdown(double lat, double lon, LocalDateTime when) {
        for (Region r : regions) {
            if (r.contains(lat, lon)) {
                double speed = r.speed[index(when)];
                if (speed <= 0) {
                    return 1.0;
                }
                return Math.max(1.0, Math.min(MAX_SLOWDOWN, r.freeFlow / speed));
            }
        }
        return 1.0;
    }

    /**
     * Adjusts a driving time for typical traffic, weighting each part of the route by its points.
     *
     * @return the adjusted seconds, and whether any of the route was inside the city's traffic regions
     */
    public Adjusted adjust(StreetRouter.Route route, LocalDateTime when) {
        if (route.points().isEmpty()) {
            return new Adjusted(route.seconds(), false);
        }
        double total = 0;
        int inCity = 0;
        for (double[] p : route.points()) {
            double factor = slowdown(p[0], p[1], when);
            total += factor;
            if (isInCity(p[0], p[1])) {
                inCity++;
            }
        }
        double average = total / route.points().size();
        return new Adjusted((int) Math.round(route.seconds() * average), inCity > 0);
    }

    public record Adjusted(int seconds, boolean usedCityTraffic) {
    }

    boolean isInCity(double lat, double lon) {
        return regions.stream().anyMatch(r -> r.contains(lat, lon));
    }

    private static int index(LocalDateTime when) {
        // Data uses 1 = Sunday ... 7 = Saturday
        int dow = when.getDayOfWeek() == DayOfWeek.SUNDAY ? 1 : when.getDayOfWeek().getValue() + 1;
        return (dow - 1) * 24 + when.getHour();
    }

    private static List<Region> load() {
        var in = TrafficModel.class.getResourceAsStream("/data/chicago-traffic-by-region.csv");
        if (in == null) {
            return List.of();
        }
        Map<Integer, String[]> boxes = new HashMap<>();
        Map<Integer, double[]> speeds = new HashMap<>();
        try (var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            boolean header = true;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("#")) {
                    continue;
                }
                if (header) {
                    header = false;
                    continue;
                }
                String[] f = line.split(",");
                int id = Integer.parseInt(f[0]);
                boxes.putIfAbsent(id, f);
                double[] s = speeds.computeIfAbsent(id, k -> new double[7 * 24]);
                s[(Integer.parseInt(f[6]) - 1) * 24 + Integer.parseInt(f[7])] = Double.parseDouble(f[8]);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<Region> result = new ArrayList<>();
        boxes.forEach((id, f) -> {
            double[] s = speeds.get(id);
            fillGaps(s);
            double freeFlow = 0;
            for (double v : s) {
                freeFlow = Math.max(freeFlow, v);
            }
            result.add(new Region(id, f[1], Double.parseDouble(f[2]), Double.parseDouble(f[3]),
                    Double.parseDouble(f[4]), Double.parseDouble(f[5]), s, freeFlow));
        });
        return List.copyOf(result);
    }

    /** Hours with no samples borrow the nearest earlier hour that has one. */
    private static void fillGaps(double[] s) {
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < s.length; i++) {
                if (s[i] <= 0) {
                    s[i] = s[(i + s.length - 1) % s.length];
                }
            }
        }
    }
}
