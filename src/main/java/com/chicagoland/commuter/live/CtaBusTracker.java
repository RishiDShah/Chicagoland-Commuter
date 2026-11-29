package com.chicagoland.commuter.live;

import com.chicagoland.commuter.web.Http;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Live bus arrivals from the CTA Bus Tracker API (v3). */
@Service
public class CtaBusTracker {

    private static final Logger log = LoggerFactory.getLogger(CtaBusTracker.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMdd HH:mm[:ss]");

    private final LiveProperties properties;
    private final LiveCache<List<Prediction>> cache = new LiveCache<>(Duration.ofSeconds(30));

    public CtaBusTracker(LiveProperties properties) {
        this.properties = properties;
    }

    public boolean enabled() {
        return properties.busEnabled();
    }

    /** Predictions at up to 10 stops, optionally for one route. Empty when disabled or unavailable. */
    public List<Prediction> predictions(Collection<String> stopIds, String route) {
        if (!enabled() || stopIds.isEmpty()) {
            return List.of();
        }
        String stops = String.join(",", stopIds.stream().limit(10).toList());
        String key = stops + "|" + route;
        return cache.get(key, () -> {
            String url = properties.ctaBusUrl() + "/getpredictions?format=json&key="
                    + URLEncoder.encode(properties.ctaBusKey(), StandardCharsets.UTF_8)
                    + "&stpid=" + URLEncoder.encode(stops, StandardCharsets.UTF_8)
                    + (route == null ? "" : "&rt=" + URLEncoder.encode(route, StandardCharsets.UTF_8));
            try {
                return parse(Http.getString(url, Duration.ofSeconds(8)));
            } catch (IOException | RuntimeException e) {
                log.warn("Bus Tracker unavailable: {}", e.getMessage());
                return List.of();
            }
        });
    }

    static List<Prediction> parse(String json) {
        JsonNode response = JSON.readTree(json).path("bustime-response");
        List<Prediction> result = new ArrayList<>();
        for (JsonNode p : response.path("prd")) {
            result.add(new Prediction(p.path("rt").asString(), p.path("stpid").asString(),
                    LocalDateTime.parse(p.path("prdtm").asString(), TIME), p.path("dly").asBoolean(false),
                    p.path("des").asString(null), p.path("vid").asString(null)));
        }
        // "No arrival times" comes back as an error entry; anything else is worth logging
        for (JsonNode e : response.path("error")) {
            String msg = e.path("msg").asString("");
            if (!msg.toLowerCase().contains("no arrival") && !msg.toLowerCase().contains("no service")) {
                log.warn("Bus Tracker: {}", msg);
            }
        }
        return List.copyOf(result);
    }
}
