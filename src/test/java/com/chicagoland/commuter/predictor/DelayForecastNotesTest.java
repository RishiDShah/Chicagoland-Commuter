package com.chicagoland.commuter.predictor;

import static org.assertj.core.api.Assertions.assertThat;

import com.chicagoland.commuter.TestcontainersConfiguration;
import com.chicagoland.commuter.places.Place;
import com.chicagoland.commuter.routing.Journey;
import com.chicagoland.commuter.routing.RouteInfo;
import com.chicagoland.commuter.routing.TripOption;
import com.chicagoland.commuter.routing.TripPlanner;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class DelayForecastNotesTest {

    static final RouteInfo BLUE = new RouteInfo("cta:Blue", "cta", null, "Blue Line", 1, "00a1de");
    static final Place A = new Place("A", null, 41.88, -87.64, null, Place.Kind.ADDRESS);
    static final Place B = new Place("B", null, 41.87, -87.65, null, Place.Kind.ADDRESS);

    @Autowired
    DelayForecastNotes notes;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void forecasts() {
        jdbc.update("DELETE FROM cta_delay_forecast");
        // Tuesday 8 AM at Clinton: trains usually 2.4 min behind; at 9 AM only 0.5 (not worth saying)
        jdbc.update("INSERT INTO cta_delay_forecast VALUES ('blue', '30084', 8, 2, 2.4, 120, now())");
        jdbc.update("INSERT INTO cta_delay_forecast VALUES ('blue', '30084', 9, 2, 0.5, 120, now())");
        jdbc.update("INSERT INTO cta_delay_forecast VALUES ('blue', '30069', 8, 2, 3.0, 5, now())");
    }

    List<String> notesFor(int startSecs, String fromStopId) {
        var ride = new Journey.Ride(BLUE, "Forest Park", "Clinton", "UIC-Halsted", startSecs, startSecs + 120, 1,
                "cta:trip", fromStopId, "cta:30069", null);
        List<TripOption> options = new ArrayList<>(List.of(new TripOption(TripOption.Kind.TRANSIT, "Blue Line",
                new Journey(startSecs, startSecs + 120, List.of(ride)), List.of())));
        notes.apply(new TripPlanner.PlanContext(A, B, LocalDateTime.of(2026, 12, 1, 8, 0), null, Map.of(), Map.of(),
                options, new ArrayList<>()));
        return options.getFirst().notes();
    }

    @Test
    void mentionsAUsualLagWorthKnowing() {
        assertThat(notesFor(8 * 3600 + 15 * 60, "cta:30084"))
                .containsExactly("Blue Line at Clinton: usually ~2 min later than the countdown at this hour");
    }

    @Test
    void staysQuietForSmallLagsOrTooLittleData() {
        assertThat(notesFor(9 * 3600 + 15 * 60, "cta:30084")).isEmpty();   // 0.5 min
        assertThat(notesFor(8 * 3600 + 15 * 60, "cta:30069")).isEmpty();   // only 5 samples
    }
}
