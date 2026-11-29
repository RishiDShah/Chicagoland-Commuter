package com.chicagoland.commuter.streets;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class TrafficModelTest {

    final TrafficModel traffic = new TrafficModel();
    // Downtown Lakefront region, on a Tuesday
    final LocalDateTime rushHour = LocalDateTime.of(2026, 12, 1, 17, 0);
    final LocalDateTime night = LocalDateTime.of(2026, 12, 1, 3, 0);

    @Test
    void cityTrafficIsSlowerAtRushHourThanAtNight() {
        double rush = traffic.slowdown(41.89, -87.61, rushHour);
        double late = traffic.slowdown(41.89, -87.61, night);
        assertThat(rush).isGreaterThan(1.5);
        assertThat(late).isLessThan(1.2);
        assertThat(rush).isLessThanOrEqualTo(TrafficModel.MAX_SLOWDOWN);
    }

    @Test
    void suburbsAreNotAdjusted() {
        assertThat(traffic.slowdown(41.99, -88.18, rushHour)).isEqualTo(1.0);   // Bartlett
    }

    @Test
    void adjustsOnlyTheCityPartOfARoute() {
        var suburbanRoute = new StreetRouter.Route(600, 9_000, List.of(new double[] {42.03, -88.28},
                new double[] {41.99, -88.18}));
        var cityRoute = new StreetRouter.Route(600, 5_000, List.of(new double[] {41.89, -87.61},
                new double[] {41.88, -87.62}));

        assertThat(traffic.adjust(suburbanRoute, rushHour)).isEqualTo(new TrafficModel.Adjusted(600, false));
        var city = traffic.adjust(cityRoute, rushHour);
        assertThat(city.seconds()).isGreaterThan(900);
        assertThat(city.usedCityTraffic()).isTrue();
    }
}
