package com.chicagoland.commuter.places;

import com.chicagoland.commuter.web.Http;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns a street address into coordinates using the free U.S. Census Bureau geocoder (no key needed).
 * Only addresses in the Chicago area are returned.
 */
@Service
public class GeocodingService {

    private static final Logger log = LoggerFactory.getLogger(GeocodingService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** Looks like an address when it has a house number followed by a street name. */
    private static final Pattern ADDRESS_LIKE = Pattern.compile("^\\s*\\d+[a-zA-Z]?\\s+[A-Za-z].{2,}");

    /** Roughly the six-county Chicago area plus a margin. */
    static final double MIN_LAT = 41.40;
    static final double MAX_LAT = 42.60;
    static final double MIN_LON = -88.90;
    static final double MAX_LON = -87.30;

    private final String baseUrl;
    private final Map<String, List<Place>> cache = new ConcurrentHashMap<>();

    public GeocodingService(@Value("${commuter.geocoder.url}") String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public static boolean looksLikeAddress(String text) {
        return text != null && ADDRESS_LIKE.matcher(text).matches();
    }

    public List<Place> geocode(String text) {
        if (!looksLikeAddress(text)) {
            return List.of();
        }
        String query = text.trim();
        // Assume Illinois if no city or state was typed, so "1200 W Harrison St" still works
        if (!query.toLowerCase(Locale.ROOT).matches(".*\\b(il|illinois|chicago)\\b.*") && !query.contains(",")) {
            query = query + ", Chicago, IL";
        }
        String key = query.toLowerCase(Locale.ROOT);
        List<Place> cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        try {
            String url = baseUrl + "?benchmark=Public_AR_Current&format=json&address="
                    + URLEncoder.encode(query, StandardCharsets.UTF_8);
            List<Place> places = parse(Http.getString(url, Duration.ofSeconds(8)));
            cache.put(key, places);
            return places;
        } catch (IOException | RuntimeException e) {
            log.warn("Address lookup failed for '{}': {}", text, e.getMessage());
            return List.of();
        }
    }

    /** Reads the Census geocoder's JSON answer. */
    static List<Place> parse(String json) {
        List<Place> places = new ArrayList<>();
        for (JsonNode match : JSON.readTree(json).path("result").path("addressMatches")) {
            double lon = match.path("coordinates").path("x").asDouble();
            double lat = match.path("coordinates").path("y").asDouble();
            if (lat < MIN_LAT || lat > MAX_LAT || lon < MIN_LON || lon > MAX_LON) {
                continue;
            }
            places.add(new Place(prettyAddress(match.path("matchedAddress").asString()), "Address", lat, lon, null,
                    Place.Kind.ADDRESS));
        }
        return places;
    }

    /** "1200 W HARRISON ST, CHICAGO, IL, 60607" → "1200 W Harrison St, Chicago, IL 60607". */
    static String prettyAddress(String upper) {
        String[] parts = upper.split(",\\s*");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (i == parts.length - 1 && part.matches("\\d{5}")) {
                out.append(' ').append(part);
                continue;
            }
            if (i > 0) {
                out.append(", ");
            }
            out.append(part.length() <= 2 ? part : titleCase(part));
        }
        return out.toString();
    }

    private static String titleCase(String s) {
        StringBuilder out = new StringBuilder();
        for (String word : s.toLowerCase(Locale.ROOT).split(" ")) {
            if (!out.isEmpty()) {
                out.append(' ');
            }
            boolean direction = word.matches("[nsew]|ne|nw|se|sw");
            out.append(direction ? word.toUpperCase(Locale.ROOT)
                    : word.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1));
        }
        return out.toString();
    }
}
