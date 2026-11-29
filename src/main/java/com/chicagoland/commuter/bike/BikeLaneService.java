package com.chicagoland.commuter.bike;

import com.chicagoland.commuter.web.Http;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps the city's bike lane map in the database (refreshed monthly) and measures how much of a route
 * runs along a bike lane.
 */
@Service
public class BikeLaneService {

    private static final Logger log = LoggerFactory.getLogger(BikeLaneService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration REFRESH_EVERY = Duration.ofDays(30);
    /** A route point counts as "on" a lane when it's within this many meters of one. */
    static final double ON_LANE_METERS = 15;

    /** Shares are between 0 and 1. */
    public record Coverage(double lane, double protectedLane) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final String url;
    private final boolean refreshOnStartup;

    public BikeLaneService(JdbcTemplate jdbc, TransactionTemplate transactions,
                           @Value("${commuter.bike-lanes.url}") String url,
                           @Value("${commuter.bike-lanes.refresh-on-startup:true}") boolean refreshOnStartup) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.url = url;
        this.refreshOnStartup = refreshOnStartup;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void refreshInBackground() {
        if (refreshOnStartup) {
            Thread.ofVirtual().name("bike-lanes").start(() -> {
                try {
                    refreshIfOld();
                } catch (Exception e) {
                    log.warn("Bike lane map refresh failed: {}", e.getMessage());
                }
            });
        }
    }

    public void refreshIfOld() throws IOException {
        List<Instant> last = jdbc.queryForList(
                "SELECT refreshed_at FROM dataset_refresh WHERE name = 'bike_lanes'", Instant.class);
        if (!last.isEmpty() && last.getFirst().isAfter(Instant.now().minus(REFRESH_EVERY))) {
            return;
        }
        String geojson = url.startsWith("classpath:") ? readResource(url.substring(10))
                : Http.getString(url, Duration.ofMinutes(2));
        int count = load(geojson);
        log.info("Loaded {} bike lane segments", count);
    }

    /** Replaces the bike lanes with the features in a GeoJSON FeatureCollection. */
    public int load(String geojson) {
        JsonNode features = JSON.readTree(geojson).path("features");
        return transactions.execute(status -> {
            jdbc.update("DELETE FROM bike_lane");
            int count = 0;
            for (JsonNode f : features) {
                JsonNode geometry = f.path("geometry");
                if (geometry.isMissingNode() || geometry.isNull()) {
                    continue;
                }
                String kind = f.path("properties").path("displayrou").asString("Bike route");
                jdbc.update("""
                        INSERT INTO bike_lane (street, kind, is_lane, is_protected, geom)
                        VALUES (?, ?, ?, ?, ST_Multi(ST_SetSRID(ST_GeomFromGeoJSON(?), 4326))::geography)
                        """, f.path("properties").path("street").asString(null), kind, isLane(kind),
                        isProtected(kind), geometry.toString());
                count++;
            }
            jdbc.update("""
                    INSERT INTO dataset_refresh (name, refreshed_at, row_count) VALUES ('bike_lanes', now(), ?)
                    ON CONFLICT (name) DO UPDATE SET refreshed_at = now(), row_count = EXCLUDED.row_count
                    """, count);
            return count;
        });
    }

    static boolean isLane(String kind) {
        return !kind.toLowerCase(Locale.ROOT).contains("shared lane");
    }

    static boolean isProtected(String kind) {
        String k = kind.toLowerCase(Locale.ROOT);
        return k.contains("protected") || k.contains("buffered") || k.contains("trail") || k.contains("off-street");
    }

    /**
     * Share of a route (points as [lat, lon]) that runs within 15 m of a bike lane, checked every ~20 m.
     * Returns null when the bike lane map isn't loaded.
     */
    public Coverage coverage(List<double[]> points) {
        if (points.size() < 2 || !loaded()) {
            return null;
        }
        String wkt = points.stream().map(p -> p[1] + " " + p[0]).collect(Collectors.joining(",", "LINESTRING(", ")"));
        return jdbc.queryForObject("""
                WITH route AS (SELECT ST_Segmentize(ST_GeogFromText(?), 20) AS g),
                     pts AS (SELECT (ST_DumpPoints(g::geometry)).geom::geography AS p FROM route)
                SELECT count(*),
                       count(*) FILTER (WHERE EXISTS (SELECT 1 FROM bike_lane b
                                        WHERE b.is_lane AND ST_DWithin(b.geom, pts.p, ?))),
                       count(*) FILTER (WHERE EXISTS (SELECT 1 FROM bike_lane b
                                        WHERE b.is_protected AND ST_DWithin(b.geom, pts.p, ?)))
                FROM pts
                """, (rs, i) -> {
            double total = rs.getInt(1);
            return total == 0 ? new Coverage(0, 0) : new Coverage(rs.getInt(2) / total, rs.getInt(3) / total);
        }, "SRID=4326;" + wkt, ON_LANE_METERS, ON_LANE_METERS);
    }

    private boolean loaded() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM bike_lane)", Boolean.class));
    }

    private static String readResource(String path) throws IOException {
        try (InputStream in = BikeLaneService.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("missing resource " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
