package com.chicagoland.commuter.streets;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** GraphHopper on a tiny hand-made street map (src/test/resources/osm/test-area.osm). */
class StreetRouterTest {

    @TempDir
    static Path graphDir;

    static StreetRouter router;

    @BeforeAll
    static void buildGraph() {
        router = new StreetRouter(new StreetProperties(true, "unused",
                Path.of("src/test/resources/osm/test-area.osm"), graphDir.resolve("graph")));
        router.load();
    }

    @Test
    void graphIsReady() {
        assertThat(router.state()).isEqualTo(StreetRouter.State.READY);
    }

    @Test
    void drivesFromHomeToBartlett() {
        var route = router.route(42.0370, -88.2810, 41.9925, -88.1840, StreetRouter.Mode.CAR).orElseThrow();
        assertThat(route.meters()).isBetween(8_000.0, 12_000.0);
        assertThat(route.seconds()).isBetween(300, 1_200);
        assertThat(route.points()).hasSizeGreaterThanOrEqualTo(2);
    }

    @Test
    void drivingTimesToSeveralStationsInOneSearch() {
        var times = router.timesTo(42.0370, -88.2810, List.of(
                new StreetRouter.Target("bartlett", 41.9925, -88.1840),
                new StreetRouter.Target("bigtimber", 42.0580, -88.3270),
                new StreetRouter.Target("cus", 41.8789, -87.6392)), StreetRouter.Mode.CAR, 45 * 60);
        assertThat(times).containsKeys("bartlett", "bigtimber", "cus");
        assertThat(times.get("bigtimber")).isLessThan(times.get("bartlett"));
        assertThat(times.get("cus")).isGreaterThan(times.get("bartlett"));
    }

    @Test
    void leavesOutStationsBeyondTheTimeLimit() {
        var times = router.timesTo(42.0370, -88.2810, List.of(
                new StreetRouter.Target("cus", 41.8789, -87.6392)), StreetRouter.Mode.CAR, 5 * 60);
        assertThat(times).isEmpty();
    }

    @Test
    void bikesCanUseTheBikePathButNotTheExpressway() {
        var bike = router.route(41.8789, -87.6392, 41.8745, -87.6500, StreetRouter.Mode.BIKE).orElseThrow();
        assertThat(bike.seconds()).isPositive();
        // No bike route from the suburbs to downtown here: the only link is an expressway
        assertThat(router.route(41.9925, -88.1840, 41.8789, -87.6392, StreetRouter.Mode.BIKE)).isEmpty();
    }
}
