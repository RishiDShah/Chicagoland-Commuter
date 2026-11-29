package com.chicagoland.commuter.bike;

import com.chicagoland.commuter.web.Http;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Live Divvy station data from the public GBFS feed: where stations are, and how many bikes and open
 * docks each one has right now.
 */
@Service
public class DivvyService {

    private static final Logger log = LoggerFactory.getLogger(DivvyService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration STATUS_MAX_AGE = Duration.ofSeconds(60);
    private static final Duration INFO_MAX_AGE = Duration.ofHours(12);

    /** One station right now. {@code bikes} counts classic bikes and e-bikes. */
    public record Station(String id, String name, double lat, double lon, int bikes, int ebikes, int docks,
                          boolean renting, boolean returning) {
    }

    private final String informationUrl;
    private final String statusUrl;
    private volatile List<Station> stations = List.of();
    private volatile Map<String, JsonNode> info = Map.of();
    private volatile Instant statusFetched = Instant.EPOCH;
    private volatile Instant infoFetched = Instant.EPOCH;

    public DivvyService(@Value("${commuter.divvy.station-information-url}") String informationUrl,
                        @Value("${commuter.divvy.station-status-url}") String statusUrl) {
        this.informationUrl = informationUrl;
        this.statusUrl = statusUrl;
    }

    /** All stations with current counts; refreshed at most once a minute. Empty if the feed is unreachable. */
    public synchronized List<Station> stations() {
        Instant now = Instant.now();
        try {
            if (now.isAfter(infoFetched.plus(INFO_MAX_AGE)) || info.isEmpty()) {
                info = parseInformation(fetch(informationUrl));
                infoFetched = now;
            }
            if (now.isAfter(statusFetched.plus(STATUS_MAX_AGE))) {
                stations = merge(info, fetch(statusUrl));
                statusFetched = now;
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Divvy feed unavailable: {}", e.getMessage());
        }
        return stations;
    }

    /** Nearest station within {@code maxMeters} that has a bike to rent. */
    public Optional<Station> nearestWithBike(double lat, double lon, double maxMeters) {
        return nearest(lat, lon, maxMeters, s -> s.renting() && s.bikes() > 0);
    }

    /** Nearest station within {@code maxMeters} with an open dock to return a bike. */
    public Optional<Station> nearestWithDock(double lat, double lon, double maxMeters) {
        return nearest(lat, lon, maxMeters, s -> s.returning() && s.docks() > 0);
    }

    private Optional<Station> nearest(double lat, double lon, double maxMeters,
                                      java.util.function.Predicate<Station> ok) {
        return stations().stream()
                .filter(ok)
                .filter(s -> meters(lat, lon, s.lat(), s.lon()) <= maxMeters)
                .min(Comparator.comparingDouble(s -> meters(lat, lon, s.lat(), s.lon())));
    }

    static Map<String, JsonNode> parseInformation(String json) {
        Map<String, JsonNode> result = new HashMap<>();
        for (JsonNode s : JSON.readTree(json).path("data").path("stations")) {
            result.put(s.path("station_id").asString(), s);
        }
        return result;
    }

    static List<Station> merge(Map<String, JsonNode> info, String statusJson) {
        List<Station> result = new ArrayList<>();
        for (JsonNode s : JSON.readTree(statusJson).path("data").path("stations")) {
            JsonNode i = info.get(s.path("station_id").asString());
            if (i == null || s.path("is_installed").asInt(1) == 0) {
                continue;
            }
            result.add(new Station(s.path("station_id").asString(), i.path("name").asString(),
                    i.path("lat").asDouble(), i.path("lon").asDouble(),
                    s.path("num_bikes_available").asInt(), s.path("num_ebikes_available").asInt(),
                    s.path("num_docks_available").asInt(),
                    s.path("is_renting").asInt(1) == 1, s.path("is_returning").asInt(1) == 1));
        }
        return List.copyOf(result);
    }

    private static String fetch(String url) throws IOException {
        if (url.startsWith("classpath:")) {
            try (InputStream in = DivvyService.class.getResourceAsStream(url.substring(10))) {
                if (in == null) {
                    throw new IOException("missing resource " + url);
                }
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        return Http.getString(url, Duration.ofSeconds(15));
    }

    static double meters(double lat1, double lon1, double lat2, double lon2) {
        double x = Math.toRadians(lon2 - lon1) * Math.cos(Math.toRadians((lat1 + lat2) / 2));
        double y = Math.toRadians(lat2 - lat1);
        return Math.sqrt(x * x + y * y) * 6_371_000;
    }
}
