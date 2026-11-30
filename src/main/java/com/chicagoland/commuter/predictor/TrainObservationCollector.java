package com.chicagoland.commuter.predictor;

import com.chicagoland.commuter.live.LiveProperties;
import com.chicagoland.commuter.web.Http;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every 2 minutes, records where every 'L' train is and its countdown to the next station, using one call to
 * the Train Tracker locations API. Only runs with a Train Tracker key and {@code commuter.predictor.collect=true}.
 * Observations older than {@code commuter.predictor.keep-days} are deleted.
 */
@Service
public class TrainObservationCollector {

    private static final Logger log = LoggerFactory.getLogger(TrainObservationCollector.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
    static final String ROUTES = "red,blue,brn,g,org,p,pink,y";

    /** One train right now. Times are Chicago local time. */
    record Observation(LocalDateTime observedAt, String route, String run, String destination, String nextStationId,
                       String nextStopId, LocalDateTime predictedArrival, boolean approaching, boolean delayed,
                       Double lat, Double lon) {
    }

    private final LiveProperties live;
    private final JdbcTemplate jdbc;
    private final boolean collect;
    private final int keepDays;

    public TrainObservationCollector(LiveProperties live, JdbcTemplate jdbc,
                                     @Value("${commuter.predictor.collect:false}") boolean collect,
                                     @Value("${commuter.predictor.keep-days:120}") int keepDays) {
        this.live = live;
        this.jdbc = jdbc;
        this.collect = collect;
        this.keepDays = keepDays;
    }

    @Scheduled(fixedDelay = 120_000, initialDelay = 90_000)
    public void collect() {
        if (!collect || !live.trainEnabled()) {
            return;
        }
        try {
            String url = live.ctaTrainUrl() + "/ttpositions.aspx?outputType=JSON&rt=" + ROUTES + "&key="
                    + URLEncoder.encode(live.ctaTrainKey(), StandardCharsets.UTF_8);
            List<Observation> observations = parse(Http.getString(url, Duration.ofSeconds(15)));
            save(observations);
        } catch (IOException | RuntimeException e) {
            log.warn("Train position collection failed: {}", e.getMessage());
        }
    }

    @Scheduled(cron = "0 15 3 * * *", zone = "America/Chicago")
    public void deleteOld() {
        jdbc.update("DELETE FROM cta_train_observation WHERE observed_at < now() - make_interval(days => ?)", keepDays);
    }

    void save(List<Observation> observations) {
        jdbc.batchUpdate("""
                INSERT INTO cta_train_observation (observed_at, route, run, destination, next_station_id, next_stop_id,
                    predicted_arrival, is_approaching, is_delayed, lat, lon)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, observations, 500, (ps, o) -> {
            ps.setTimestamp(1, Timestamp.from(o.observedAt().atZone(CHICAGO).toInstant()));
            ps.setString(2, o.route());
            ps.setString(3, o.run());
            ps.setString(4, o.destination());
            ps.setString(5, o.nextStationId());
            ps.setString(6, o.nextStopId());
            ps.setTimestamp(7, Timestamp.from(o.predictedArrival().atZone(CHICAGO).toInstant()));
            ps.setBoolean(8, o.approaching());
            ps.setBoolean(9, o.delayed());
            ps.setObject(10, o.lat());
            ps.setObject(11, o.lon());
        });
    }

    /** Reads the locations API answer. A route with a single train has an object instead of a list. */
    static List<Observation> parse(String json) {
        JsonNode root = JSON.readTree(json).path("ctatt");
        if (!"0".equals(root.path("errCd").asString("0"))) {
            log.warn("Train Tracker error {}: {}", root.path("errCd").asString(), root.path("errNm").asString(""));
            return List.of();
        }
        LocalDateTime observedAt = LocalDateTime.parse(root.path("tmst").asString());
        List<Observation> result = new ArrayList<>();
        for (JsonNode route : asList(root.path("route"))) {
            String name = route.path("@name").asString();
            for (JsonNode t : asList(route.path("train"))) {
                if (t.path("nextStaId").asString("").isEmpty() || t.path("arrT").asString("").isEmpty()) {
                    continue;
                }
                result.add(new Observation(observedAt, name, t.path("rn").asString(), t.path("destNm").asString(null),
                        t.path("nextStaId").asString(), t.path("nextStpId").asString(null),
                        LocalDateTime.parse(t.path("arrT").asString()), "1".equals(t.path("isApp").asString()),
                        "1".equals(t.path("isDly").asString()), number(t.path("lat")), number(t.path("lon"))));
            }
        }
        return result;
    }

    private static List<JsonNode> asList(JsonNode node) {
        if (node.isMissingNode() || node.isNull()) {
            return List.of();
        }
        if (node.isArray()) {
            List<JsonNode> list = new ArrayList<>();
            node.forEach(list::add);
            return list;
        }
        return List.of(node);
    }

    private static Double number(JsonNode node) {
        String s = node.asString("");
        return s.isEmpty() ? null : Double.valueOf(s);
    }
}
