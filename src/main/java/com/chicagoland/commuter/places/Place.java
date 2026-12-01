package com.chicagoland.commuter.places;

/**
 * A start or destination: a place (building, business, landmark), a street address, a station,
 * or the phone's current location.
 *
 * @param stopId the GTFS stop for a station, otherwise null
 */
public record Place(String label, String detail, double lat, double lon, String stopId, Kind kind) {

    public enum Kind { PLACE, STATION, ADDRESS, CURRENT_LOCATION }

    public static Place currentLocation(double lat, double lon) {
        return new Place("Current location", null, lat, lon, null, Kind.CURRENT_LOCATION);
    }

    /** What the search box shows, e.g. "Bartlett · Metra station" or "1200 W Harrison St, Chicago". */
    public String display() {
        return detail == null ? label : label + " · " + detail;
    }

    public boolean isStation() {
        return kind == Kind.STATION;
    }
}
