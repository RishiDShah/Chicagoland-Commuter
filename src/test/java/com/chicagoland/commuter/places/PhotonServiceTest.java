package com.chicagoland.commuter.places;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PhotonServiceTest {

    static String feature(String name, String key, String value, String type, String number, String street,
                          String district, String city, double lat, double lon) {
        StringBuilder p = new StringBuilder("{\"osm_key\":\"" + key + "\",\"osm_value\":\"" + value + "\",\"type\":\"" + type + "\"");
        if (name != null) p.append(",\"name\":\"").append(name).append('"');
        if (number != null) p.append(",\"housenumber\":\"").append(number).append('"');
        if (street != null) p.append(",\"street\":\"").append(street).append('"');
        if (district != null) p.append(",\"district\":\"").append(district).append('"');
        if (city != null) p.append(",\"city\":\"").append(city).append('"');
        p.append('}');
        return "{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[" + lon + "," + lat + "]},"
                + "\"properties\":" + p + "}";
    }

    static String collection(String... features) {
        return "{\"type\":\"FeatureCollection\",\"features\":[" + String.join(",", features) + "]}";
    }

    @Test
    void uicFindsTheUniversityFirstWithWhatAndWhere() {
        String json = collection(
                feature("University of Illinois Chicago", "amenity", "university", "house", "1200",
                        "West Harrison Street", "Near West Side", "Chicago", 41.8749, -87.652),
                feature("UIC-Halsted", "railway", "station", "house", "430", "South Halsted Street",
                        "Near West Side", "Chicago", 41.8755, -87.6497),
                feature("900 W Taylor", "highway", "bus_stop", "house", null, null, "Near West Side", "Chicago",
                        41.8695, -87.6483));

        var places = PhotonService.parse(json, 8);

        assertThat(places).extracting(Place::label).containsExactly("University of Illinois Chicago", "UIC-Halsted");
        assertThat(places.getFirst().detail()).isEqualTo("University · 1200 W Harrison St, Near West Side");
        assertThat(places.get(1).detail()).isEqualTo("Train station · 430 S Halsted St, Near West Side");
        assertThat(places.getFirst().kind()).isEqualTo(Place.Kind.PLACE);
    }

    @Test
    void mergesTheSamePlaceListedSeveralTimes() {
        String json = collection(
                feature("Bartlett", "place", "town", "city", null, null, null, null, 41.9908, -88.185),
                feature("Bartlett", "railway", "station", "house", null, "East Railroad Avenue", null, "Bartlett",
                        41.9921, -88.1838),
                feature("Bartlett", "railway", "stop", "house", null, "East Railroad Avenue", null, "Bartlett",
                        41.9919, -88.1817),
                feature("Bartlett", "building", "train_station", "house", null, "East Railroad Avenue", null,
                        "Bartlett", 41.9921, -88.1838),
                feature("Bartlett High School", "amenity", "school", "house", "701", "West Schick Road", null,
                        "Bartlett", 41.9478, -88.1918));

        var places = PhotonService.parse(json, 8);

        // The town and the station are 160 m apart with the same name: shown once
        assertThat(places).extracting(Place::label).containsExactly("Bartlett", "Bartlett High School");
        assertThat(places.getFirst().detail()).isEqualTo("Town");
        assertThat(places.get(1).detail()).isEqualTo("School · 701 W Schick Rd, Bartlett");
    }

    @Test
    void sameNameFarApartIsListedTwice() {
        String json = collection(
                feature("Portillo's", "amenity", "fast_food", "house", "100", "West Ontario Street",
                        "Near North Side", "Chicago", 41.8935, -87.6315),
                feature("Portillo's", "amenity", "fast_food", "house", "155", "South Route 83", null, "Elmhurst",
                        41.8955, -87.9625));

        assertThat(PhotonService.parse(json, 8)).extracting(Place::detail)
                .containsExactly("Fast food · 100 W Ontario St, Near North Side", "Fast food · 155 S Route 83, Elmhurst");
    }

    @Test
    void anAddressWithoutANameUsesTheAddress() {
        String json = collection(feature(null, "place", "house", "house", "123", "South Main Street", null,
                "Algonquin", 42.1656, -88.2921));

        var place = PhotonService.parse(json, 8).getFirst();

        assertThat(place.label()).isEqualTo("123 S Main St, Algonquin");
        assertThat(place.kind()).isEqualTo(Place.Kind.ADDRESS);
    }

    @Test
    void stopsAtTheLimit() {
        String json = collection(
                feature("A", "amenity", "cafe", "house", null, null, null, "Chicago", 41.80, -87.60),
                feature("B", "amenity", "cafe", "house", null, null, null, "Chicago", 41.81, -87.60),
                feature("C", "amenity", "cafe", "house", null, null, null, "Chicago", 41.82, -87.60));

        assertThat(PhotonService.parse(json, 2)).hasSize(2);
    }

    @Test
    void shortensStreetNames() {
        assertThat(Places.shortStreet("West Harrison Street")).isEqualTo("W Harrison St");
        assertThat(Places.shortStreet("North Michigan Avenue")).isEqualTo("N Michigan Ave");
        assertThat(Places.shortStreet("South Lake Shore Drive")).isEqualTo("S Lake Shore Dr");
        assertThat(Places.shortStreet("West Street")).isEqualTo("West Street");
        assertThat(Places.shortStreet("Broadway")).isEqualTo("Broadway");
    }
}
