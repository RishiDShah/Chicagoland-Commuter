package com.chicagoland.commuter.places;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class PlaceSearchServiceTest {

    static final Place LOOP = Place.currentLocation(41.8781, -87.6298);

    static Place place(String name, String detail, double lat, double lon) {
        return new Place(name, detail, lat, lon, null, Place.Kind.PLACE);
    }

    @Test
    void chainLocationsAreSortedNearestFirstWithDistances() {
        var schaumburg = place("Chipotle", "Fast food · 2558 Schaumburg Rd, Schaumburg", 42.0280, -88.0790);
        var jackson = place("Chipotle", "Fast food · 10 E Jackson Blvd, The Loop", 41.8782, -87.6276);
        var wacker = place("Chipotle", "Fast food · 311 S Wacker Dr, The Loop", 41.8775, -87.6365);

        var sorted = PlaceSearchService.nearestFirst(List.of(schaumburg, wacker, jackson), LOOP);

        assertThat(sorted).extracting(Place::detail).containsExactly(
                "0.1 mi · Fast food · 10 E Jackson Blvd, The Loop",
                "0.3 mi · Fast food · 311 S Wacker Dr, The Loop",
                "25 mi · Fast food · 2558 Schaumburg Rd, Schaumburg");
    }

    @Test
    void differentPlacesKeepTheSearchOrder() {
        var university = place("University of Illinois Chicago", "University", 41.8749, -87.652);
        var station = place("UIC-Halsted", "Train station", 41.8755, -87.6497);

        var sorted = PlaceSearchService.nearestFirst(List.of(university, station), LOOP);

        // The station is closer, but it's a different place: the best match stays first
        assertThat(sorted).extracting(Place::label).containsExactly("University of Illinois Chicago", "UIC-Halsted");
        assertThat(sorted.getFirst().detail()).isEqualTo("1.2 mi · University");
    }

    @Test
    void formatsMiles() {
        assertThat(PlaceSearchService.miles(160)).isEqualTo("0.1 mi");
        assertThat(PlaceSearchService.miles(3_900)).isEqualTo("2.4 mi");
        assertThat(PlaceSearchService.miles(29_000)).isEqualTo("18 mi");
    }
}
