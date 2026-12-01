package com.chicagoland.commuter.places;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class GeocodingServiceTest {

    @Test
    void recognizesAddresses() {
        assertThat(GeocodingService.looksLikeAddress("1200 W Harrison St")).isTrue();
        assertThat(GeocodingService.looksLikeAddress("123 Main St, Elgin")).isTrue();
        assertThat(GeocodingService.looksLikeAddress("Bartlett")).isFalse();
        assertThat(GeocodingService.looksLikeAddress("95th")).isFalse();
    }

    @Test
    void readsCensusAnswerAndTidiesTheAddress() {
        String json = """
                {"result":{"addressMatches":[
                  {"coordinates":{"x":-87.657006559712,"y":41.874279023187},
                   "matchedAddress":"1200 W HARRISON ST, CHICAGO, IL, 60607"},
                  {"coordinates":{"x":-118.24,"y":34.05},"matchedAddress":"1200 W HARRISON ST, LOS ANGELES, CA, 90001"}
                ]}}""";

        var places = GeocodingService.parse(json);

        assertThat(places).hasSize(1);   // Los Angeles is outside the Chicago area
        assertThat(places.getFirst().label()).isEqualTo("1200 W Harrison St");
        assertThat(places.getFirst().detail()).isEqualTo("Address · Chicago, IL 60607");
        assertThat(places.getFirst().lat()).isEqualTo(41.874279023187);
        assertThat(places.getFirst().kind()).isEqualTo(Place.Kind.ADDRESS);
    }

    @Test
    void noMatchesGivesAnEmptyList() {
        assertThat(GeocodingService.parse("{\"result\":{\"addressMatches\":[]}}")).isEmpty();
    }

    @Test
    void assumesChicagoOnlyWhenNoTownIsTyped() {
        assertThat(GeocodingService.censusQuery("123 Main St Elgin")).isEqualTo("123 Main St Elgin, IL");
        assertThat(GeocodingService.censusQuery("123 Main St, Elgin")).isEqualTo("123 Main St, Elgin, IL");
        assertThat(GeocodingService.censusQuery("1200 W Harrison St")).isEqualTo("1200 W Harrison St, Chicago, IL");
        assertThat(GeocodingService.censusQuery("1200 W Harrison Street")).isEqualTo("1200 W Harrison Street, Chicago, IL");
        assertThat(GeocodingService.censusQuery("1200 W Harrison St Chicago IL")).isEqualTo("1200 W Harrison St Chicago IL");
    }
}
