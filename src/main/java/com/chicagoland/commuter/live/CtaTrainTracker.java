package com.chicagoland.commuter.live;

import com.chicagoland.commuter.web.Http;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Live 'L' train arrivals from the CTA Train Tracker API. */
@Service
public class CtaTrainTracker {

    private static final Logger log = LoggerFactory.getLogger(CtaTrainTracker.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final LiveProperties properties;
    private final LiveCache<List<Prediction>> cache = new LiveCache<>(Duration.ofSeconds(30));

    public CtaTrainTracker(LiveProperties properties) {
        this.properties = properties;
    }

    public boolean enabled() {
        return properties.trainEnabled();
    }

    /** Arrivals at one platform (GTFS stop id without the prefix, e.g. "30069"). */
    public List<Prediction> arrivals(String platformId) {
        if (!enabled()) {
            return List.of();
        }
        return cache.get(platformId, () -> {
            String url = properties.ctaTrainUrl() + "/ttarrivals.aspx?outputType=JSON&key="
                    + URLEncoder.encode(properties.ctaTrainKey(), StandardCharsets.UTF_8)
                    + "&stpid=" + URLEncoder.encode(platformId, StandardCharsets.UTF_8);
            try {
                return parse(Http.getString(url, Duration.ofSeconds(8)));
            } catch (IOException | RuntimeException e) {
                log.warn("Train Tracker unavailable: {}", e.getMessage());
                return List.of();
            }
        });
    }

    static List<Prediction> parse(String json) {
        JsonNode root = JSON.readTree(json).path("ctatt");
        String errCd = root.path("errCd").asString("0");
        if (!"0".equals(errCd)) {
            log.warn("Train Tracker error {}: {}", errCd, root.path("errNm").asString(""));
            return List.of();
        }
        List<Prediction> result = new ArrayList<>();
        for (JsonNode eta : root.path("eta")) {
            result.add(new Prediction(eta.path("rt").asString(), eta.path("stpId").asString(),
                    LocalDateTime.parse(eta.path("arrT").asString()), "1".equals(eta.path("isDly").asString()),
                    eta.path("destNm").asString(null), eta.path("rn").asString(null)));
        }
        return List.copyOf(result);
    }
}
