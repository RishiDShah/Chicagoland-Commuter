package com.chicagoland.commuter.live;

import com.chicagoland.commuter.web.Http;
import com.google.transit.realtime.GtfsRealtime;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Live Metra delays from Metra's GTFS-realtime trip updates feed. */
@Service
public class MetraRealtime {

    private static final Logger log = LoggerFactory.getLogger(MetraRealtime.class);

    /** Delays for one train: by stop (seconds late, negative = early), plus the latest known delay. */
    public record TripDelays(Map<String, Integer> byStop, Integer latest) {
        /** Delay at a stop; if the feed has none for it, the latest delay reported for the train. */
        public OptionalInt at(String stopId) {
            Integer d = byStop.get(stopId);
            if (d == null) {
                d = latest;
            }
            return d == null ? OptionalInt.empty() : OptionalInt.of(d);
        }
    }

    private final LiveProperties properties;
    private final LiveCache<Map<String, TripDelays>> cache = new LiveCache<>(Duration.ofSeconds(30));

    public MetraRealtime(LiveProperties properties) {
        this.properties = properties;
    }

    public boolean enabled() {
        return properties.metraEnabled();
    }

    /** Delays for a Metra trip (GTFS trip id without the "metra:" prefix). */
    public OptionalInt delayAt(String tripId, String stopId) {
        if (!enabled()) {
            return OptionalInt.empty();
        }
        TripDelays trip = all().get(tripId);
        return trip == null ? OptionalInt.empty() : trip.at(stopId);
    }

    private Map<String, TripDelays> all() {
        return cache.get("all", () -> {
            try {
                String url = properties.metraTripUpdatesUrl() + "?api_token="
                        + java.net.URLEncoder.encode(properties.metraKey(), java.nio.charset.StandardCharsets.UTF_8);
                byte[] body = Http.getBytes(url, Duration.ofSeconds(10),
                        Map.of("Authorization", "Bearer " + properties.metraKey()));
                return parse(body);
            } catch (IOException | RuntimeException e) {
                log.warn("Metra live feed unavailable: {}", e.getMessage());
                return Map.of();
            }
        });
    }

    static Map<String, TripDelays> parse(byte[] protobuf) throws IOException {
        var feed = GtfsRealtime.FeedMessage.parseFrom(protobuf);
        Map<String, TripDelays> result = new HashMap<>();
        for (var entity : feed.getEntityList()) {
            if (!entity.hasTripUpdate()) {
                continue;
            }
            var update = entity.getTripUpdate();
            Map<String, Integer> byStop = new HashMap<>();
            Integer latest = update.hasDelay() ? update.getDelay() : null;
            List<GtfsRealtime.TripUpdate.StopTimeUpdate> stops = update.getStopTimeUpdateList();
            for (var stu : stops) {
                Integer d = stu.hasArrival() && stu.getArrival().hasDelay() ? stu.getArrival().getDelay()
                        : stu.hasDeparture() && stu.getDeparture().hasDelay() ? stu.getDeparture().getDelay() : null;
                if (d != null && stu.hasStopId()) {
                    byStop.put(stu.getStopId(), d);
                    latest = d;
                }
            }
            result.put(update.getTrip().getTripId(), new TripDelays(Map.copyOf(byStop), latest));
        }
        return result;
    }
}
