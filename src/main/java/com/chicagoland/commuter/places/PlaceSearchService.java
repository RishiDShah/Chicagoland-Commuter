package com.chicagoland.commuter.places;

import com.chicagoland.commuter.gtfs.StopSearchService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Search for the From and To boxes, like a maps app: places and addresses, not individual stops.
 * The trip planner finds the stations and stops near whatever place is chosen.
 *
 * <p>When the text looks like a street address, the U.S. Census match comes first because it handles
 * house numbers best. If the place search can't be reached, train and bus stations are offered instead.
 */
@Service
public class PlaceSearchService {

    private static final Logger log = LoggerFactory.getLogger(PlaceSearchService.class);
    static final int MAX_RESULTS = 8;

    private final PhotonService photon;
    private final GeocodingService geocoder;
    private final StopSearchService stops;

    public PlaceSearchService(PhotonService photon, GeocodingService geocoder, StopSearchService stops) {
        this.photon = photon;
        this.geocoder = geocoder;
        this.stops = stops;
    }

    public List<Place> search(String text, int offset, int limit) {
        return search(text, offset, limit, null);
    }

    /**
     * Same, measured from {@code near} (the trip's start, or where you are): each result shows how far away it is,
     * and when several share a name, like a chain's locations, the closest comes first.
     */
    public List<Place> search(String text, int offset, int limit, Place near) {
        if (text == null || text.trim().length() < 2 || offset > 0) {
            return List.of();
        }
        int max = Math.min(limit, MAX_RESULTS);
        List<Place> result = new ArrayList<>();
        if (GeocodingService.looksLikeAddress(text)) {
            result.addAll(geocoder.geocode(text));
        }
        try {
            for (Place p : photon.search(text, max, near)) {
                if (result.size() >= max) {
                    break;
                }
                if (result.stream().noneMatch(r -> PhotonService.samePlace(r, p) || sameAddress(r, p))) {
                    result.add(p);
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("Place search unavailable ({}); offering stations instead", e.getMessage());
            for (var s : stops.search(text, 0, max - result.size())) {
                result.add(new Place(s.name(), s.kind(), s.lat(), s.lon(), s.stopId(), Place.Kind.STATION));
            }
        }
        List<Place> found = result.subList(0, Math.min(max, result.size()));
        return near == null ? List.copyOf(found) : nearestFirst(found, near);
    }

    /**
     * Puts each group of same-named places (a chain's locations) in order of distance, keeping groups where the
     * search ranked their first member, and adds the distance to every result.
     */
    static List<Place> nearestFirst(List<Place> places, Place near) {
        Map<String, List<Place>> groups = new LinkedHashMap<>();
        for (Place p : places) {
            groups.computeIfAbsent(p.label().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(p);
        }
        List<Place> result = new ArrayList<>();
        for (List<Place> group : groups.values()) {
            group.sort(Comparator.comparingDouble(p -> distance(near, p)));
            for (Place p : group) {
                String miles = miles(distance(near, p));
                result.add(new Place(p.label(), p.detail() == null ? miles : miles + " · " + p.detail(), p.lat(),
                        p.lon(), p.stopId(), p.kind()));
            }
        }
        return List.copyOf(result);
    }

    private static double distance(Place a, Place b) {
        return Places.meters(a.lat(), a.lon(), b.lat(), b.lon());
    }

    /** "0.3 mi", "2.4 mi", "18 mi". */
    static String miles(double meters) {
        double mi = meters / 1609.344;
        return mi < 10 ? String.format(Locale.US, "%.1f mi", mi) : Math.round(mi) + " mi";
    }

    /** The Census address and a Photon address for the same spot. */
    private static boolean sameAddress(Place a, Place b) {
        return a.kind() == Place.Kind.ADDRESS && b.kind() == Place.Kind.ADDRESS
                && Places.meters(a.lat(), a.lon(), b.lat(), b.lon()) < 60;
    }
}
