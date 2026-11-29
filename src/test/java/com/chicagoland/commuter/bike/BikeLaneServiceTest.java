package com.chicagoland.commuter.bike;

import static org.assertj.core.api.Assertions.assertThat;

import com.chicagoland.commuter.TestcontainersConfiguration;
import java.util.List;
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
class BikeLaneServiceTest {

    @Autowired
    BikeLaneService lanes;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void load() throws Exception {
        jdbc.update("DELETE FROM dataset_refresh");
        lanes.refreshIfOld();
    }

    @Test
    void loadsSegmentsAndSortsTheirTypes() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bike_lane", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT is_protected FROM bike_lane WHERE kind = 'Protected Bike Lane'",
                Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT is_lane FROM bike_lane WHERE kind = 'Marked Shared Lane'",
                Boolean.class)).isFalse();
    }

    @Test
    void routeAlongAProtectedLaneIsFullyCovered() {
        var coverage = lanes.coverage(List.of(new double[] {41.8770, -87.6420}, new double[] {41.8755, -87.6470}));
        assertThat(coverage.lane()).isGreaterThan(0.95);
        assertThat(coverage.protectedLane()).isGreaterThan(0.95);
    }

    @Test
    void sharedLaneMarkingsDontCount() {
        var coverage = lanes.coverage(List.of(new double[] {41.8755, -87.6470}, new double[] {41.8745, -87.6500}));
        assertThat(coverage.lane()).isLessThan(0.2);
    }

    @Test
    void routeFarFromAnyLaneHasNone() {
        var coverage = lanes.coverage(List.of(new double[] {41.95, -87.70}, new double[] {41.96, -87.70}));
        assertThat(coverage).isEqualTo(new BikeLaneService.Coverage(0, 0));
    }

    @Test
    void doesNotReloadWhenRecent() throws Exception {
        jdbc.update("DELETE FROM bike_lane WHERE kind = 'Marked Shared Lane'");
        lanes.refreshIfOld();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bike_lane", Integer.class)).isEqualTo(1);
    }
}
