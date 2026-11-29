package com.chicagoland.commuter.bike;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DivvyServiceTest {

    final DivvyService divvy = new DivvyService("classpath:/bike/station_information.json",
            "classpath:/bike/station_status.json");

    @Test
    void readsStationsAndSkipsRemovedOnes() {
        assertThat(divvy.stations()).extracting(DivvyService.Station::name)
                .containsExactlyInAnyOrder("Canal St & Kinzie St", "Clinton St & Van Buren St");
        var canal = divvy.stations().stream().filter(s -> s.id().equals("1")).findFirst().orElseThrow();
        assertThat(canal.bikes()).isEqualTo(6);
        assertThat(canal.ebikes()).isEqualTo(2);
        assertThat(canal.docks()).isEqualTo(9);
    }

    @Test
    void findsNearestStationWithABikeOrADock() {
        // Clinton & Van Buren has no bikes, so it's never offered for renting
        assertThat(divvy.nearestWithBike(41.8757, -87.6412, 300)).isEmpty();
        assertThat(divvy.nearestWithDock(41.8757, -87.6412, 300)).get()
                .extracting(DivvyService.Station::name).isEqualTo("Clinton St & Van Buren St");
        assertThat(divvy.nearestWithBike(41.8890, -87.6400, 300)).get()
                .extracting(DivvyService.Station::name).isEqualTo("Canal St & Kinzie St");
    }
}
