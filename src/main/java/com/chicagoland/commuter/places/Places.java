package com.chicagoland.commuter.places;

import java.util.Map;

/** Small helpers for showing places. */
final class Places {

    private static final Map<String, String> STREET_WORDS = Map.ofEntries(
            Map.entry("north", "N"), Map.entry("south", "S"), Map.entry("east", "E"), Map.entry("west", "W"),
            Map.entry("street", "St"), Map.entry("avenue", "Ave"), Map.entry("boulevard", "Blvd"),
            Map.entry("road", "Rd"), Map.entry("drive", "Dr"), Map.entry("parkway", "Pkwy"),
            Map.entry("place", "Pl"), Map.entry("court", "Ct"), Map.entry("lane", "Ln"),
            Map.entry("highway", "Hwy"), Map.entry("terrace", "Ter"));

    private Places() {
    }

    /** "West Harrison Street" → "W Harrison St". Only the first and last words are shortened. */
    static String shortStreet(String street) {
        String[] words = street.trim().split("\\s+");
        if (words.length < 2) {
            return street;
        }
        words[0] = STREET_WORDS.getOrDefault(words[0].toLowerCase(), words[0]);
        int last = words.length - 1;
        words[last] = STREET_WORDS.getOrDefault(words[last].toLowerCase(), words[last]);
        if (words[0].length() == 1 && words.length == 2) {
            // "West Street" is a street called West, not a direction
            return street;
        }
        return String.join(" ", words);
    }

    static double meters(double lat1, double lon1, double lat2, double lon2) {
        double x = Math.toRadians(lon2 - lon1) * Math.cos(Math.toRadians((lat1 + lat2) / 2));
        double y = Math.toRadians(lat2 - lat1);
        return Math.sqrt(x * x + y * y) * 6_371_000;
    }
}
