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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Search-as-you-type for places (buildings, businesses, schools, landmarks, streets, towns) using Photon,
 * a free geocoder built on OpenStreetMap. Results are limited to the Chicago area and favor places near the city.
 */
@Service
public class PhotonService {

    private static final Logger log = LoggerFactory.getLogger(PhotonService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Things that clutter search results: individual stops and platforms, construction sites, etc. */
    private static final Set<String> SKIP = Set.of(
            "highway:bus_stop", "highway:platform", "railway:platform", "railway:stop", "railway:halt",
            "railway:tram_stop", "railway:subway_entrance", "public_transport:platform",
            "public_transport:stop_position", "public_transport:station", "landuse:construction",
            "building:train_station", "amenity:parking_entrance", "amenity:bench", "amenity:waste_basket");

    /** Two results with the same name this close together are the same place. */
    static final double SAME_PLACE_METERS = 300;

    private final String url;
    private final Map<String, List<Place>> cache = new ConcurrentHashMap<>();

    public PhotonService(@Value("${commuter.places.photon-url}") String url) {
        this.url = url;
    }

    /** Places matching the text, best first. Throws IOException when Photon can't be reached. */
    public List<Place> search(String text, int limit) throws IOException {
        return search(text, limit, null);
    }

    /**
     * Same, but favoring places near {@code near} (e.g. where the trip starts), so a chain like Chipotle
     * returns its closest locations.
     */
    public List<Place> search(String text, int limit, Place near) throws IOException {
        String bias = near == null ? "&lat=41.88&lon=-87.75&zoom=10&location_bias_scale=0.3"
                : String.format(Locale.ROOT, "&lat=%.4f&lon=%.4f&zoom=13&location_bias_scale=0.1", near.lat(), near.lon());
        String key = text.trim().toLowerCase(Locale.ROOT) + "|" + limit + "|" + bias;
        List<Place> cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        // Ask for extra results because some are filtered out or merged
        String query = url + "?q=" + URLEncoder.encode(text.trim(), StandardCharsets.UTF_8)
                + "&limit=" + (limit * 2 + 4) + "&lang=en"
                + bias
                + "&bbox=" + GeocodingService.MIN_LON + "," + GeocodingService.MIN_LAT + ","
                + GeocodingService.MAX_LON + "," + GeocodingService.MAX_LAT;
        List<Place> places = parse(Http.getString(query, Duration.ofSeconds(6)), limit);
        if (cache.size() > 2_000) {
            cache.clear();
        }
        cache.put(key, places);
        return places;
    }

    /** Reads Photon's GeoJSON answer into places, skipping clutter and merging duplicates. */
    static List<Place> parse(String json, int limit) {
        List<Place> result = new ArrayList<>();
        for (JsonNode f : JSON.readTree(json).path("features")) {
            JsonNode p = f.path("properties");
            String osmKey = p.path("osm_key").asString("");
            String osmValue = p.path("osm_value").asString("");
            if (SKIP.contains(osmKey + ":" + osmValue)) {
                continue;
            }
            double lon = f.path("geometry").path("coordinates").path(0).asDouble();
            double lat = f.path("geometry").path("coordinates").path(1).asDouble();
            String name = p.path("name").asString(null);
            String address = address(p);
            if (name == null) {
                if (address == null) {
                    continue;
                }
                name = address;
                address = area(p);
            }
            String detail = join(" · ", kind(osmKey, osmValue, p.path("type").asString("")),
                    address != null ? address : area(p));
            Place place = new Place(name, detail, lat, lon, null,
                    "house".equals(p.path("type").asString("")) && p.has("housenumber") && !p.has("name")
                            ? Place.Kind.ADDRESS : Place.Kind.PLACE);
            if (result.stream().noneMatch(r -> samePlace(r, place))) {
                result.add(place);
            }
            if (result.size() == limit) {
                break;
            }
        }
        return List.copyOf(result);
    }

    static boolean samePlace(Place a, Place b) {
        return a.label().equalsIgnoreCase(b.label())
                && Places.meters(a.lat(), a.lon(), b.lat(), b.lon()) < SAME_PLACE_METERS;
    }

    /** "1200 West Harrison Street" + area → "1200 W Harrison St, Near West Side". */
    static String address(JsonNode p) {
        String street = p.path("street").asString(null);
        if (street == null) {
            return null;
        }
        String number = p.path("housenumber").asString(null);
        String line = (number == null ? "" : number + " ") + Places.shortStreet(street);
        String area = area(p);
        return area == null ? line : line + ", " + area;
    }

    /** Neighborhood in Chicago, otherwise the town. */
    static String area(JsonNode p) {
        String city = p.path("city").asString(null);
        String district = p.path("district").asString(null);
        if ("Chicago".equalsIgnoreCase(city) && district != null) {
            return district;
        }
        if (city != null && !city.toLowerCase(Locale.ROOT).contains("township")) {
            return city;
        }
        return district != null ? district : p.path("county").asString(null);
    }

    /** A readable kind: "University", "Fast food", "Train station", "Town". */
    static String kind(String osmKey, String osmValue, String type) {
        if ("place".equals(osmKey)) {
            return switch (osmValue) {
                case "city" -> "City";
                case "town", "village", "hamlet" -> "Town";
                case "suburb", "neighbourhood", "quarter" -> "Neighborhood";
                case "house" -> null;
                default -> null;
            };
        }
        if ("railway".equals(osmKey) && "station".equals(osmValue)) {
            return "Train station";
        }
        if ("highway".equals(osmKey)) {
            return "street".equals(type) ? "Street" : null;
        }
        if ("building".equals(osmKey) && ("yes".equals(osmValue) || "house".equals(osmValue))) {
            return "Building";
        }
        String words = osmValue.replace('_', ' ');
        return words.isEmpty() ? null : Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    private static String join(String sep, String a, String b) {
        if (a == null) {
            return b;
        }
        return b == null ? a : a + sep + b;
    }
}
