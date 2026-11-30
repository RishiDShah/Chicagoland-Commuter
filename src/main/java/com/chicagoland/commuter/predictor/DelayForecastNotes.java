package com.chicagoland.commuter.predictor;

import com.chicagoland.commuter.routing.Journey;
import com.chicagoland.commuter.routing.TripOption;
import com.chicagoland.commuter.routing.TripPlanner;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Adds a note to trips that board an 'L' train where the delay model expects trains to run noticeably behind
 * (or ahead of) their countdown at that hour, e.g. "Blue Line at Clinton: usually ~2 min later than the
 * countdown at this hour". Only uses forecasts backed by enough observations.
 */
@Component
@Order(110)
public class DelayForecastNotes implements TripPlanner.PlanStep {

    /** Differences smaller than this aren't worth mentioning. */
    static final double MIN_MINUTES = 1.5;
    static final int MIN_SAMPLES = 30;

    private final JdbcTemplate jdbc;

    public DelayForecastNotes(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void apply(TripPlanner.PlanContext c) {
        List<TripOption> options = c.options();
        for (int i = 0; i < options.size(); i++) {
            TripOption o = options.get(i);
            List<String> notes = new ArrayList<>(o.notes());
            for (Journey.Leg leg : o.journey().legs()) {
                if (leg instanceof Journey.Ride r && "cta".equals(r.route().feedId()) && r.route().routeType() == 1
                        && r.fromStopId() != null) {
                    int hour = Math.floorMod(r.start(), 86_400) / 3600;
                    forecast(r.route().routeId(), r.fromStopId(), hour, c.when().getDayOfWeek().getValue())
                            .ifPresent(minutes -> notes.add(r.route().displayName() + " at " + r.fromStop() + ": usually ~"
                                    + String.format(Locale.US, "%.0f", Math.abs(minutes)) + " min "
                                    + (minutes > 0 ? "later" : "earlier") + " than the countdown at this hour"));
                }
            }
            if (notes.size() != o.notes().size()) {
                options.set(i, new TripOption(o.kind(), o.title(), o.journey(), List.copyOf(notes), o.busChoice()));
            }
        }
    }

    /** Expected extra minutes for a GTFS route ("cta:Blue") and platform ("cta:30084"), if it's worth saying. */
    Optional<Double> forecast(String routeId, String stopId, int hour, int dayOfWeek) {
        String route = trainTrackerRoute(routeId);
        String stop = stopId.substring(stopId.indexOf(':') + 1);
        return jdbc.query("""
                SELECT expected_extra_minutes FROM cta_delay_forecast
                WHERE route = ? AND stop_id = ? AND hour = ? AND day_of_week = ? AND samples >= ?
                """, (rs, n) -> rs.getDouble(1), route, stop, hour, dayOfWeek, MIN_SAMPLES)
                .stream().filter(m -> Math.abs(m) >= MIN_MINUTES).findFirst();
    }

    /** GTFS route ids ("cta:Blue", "cta:Brn") to Train Tracker names ("blue", "brn"). */
    static String trainTrackerRoute(String routeId) {
        return routeId.substring(routeId.indexOf(':') + 1).toLowerCase(Locale.ROOT);
    }
}
