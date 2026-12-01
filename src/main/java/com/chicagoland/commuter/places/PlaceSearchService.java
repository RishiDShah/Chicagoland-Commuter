package com.chicagoland.commuter.places;

import com.chicagoland.commuter.gtfs.StopSearchService;
import java.io.IOException;
import java.util.ArrayList;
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
        if (text == null || text.trim().length() < 2 || offset > 0) {
            return List.of();
        }
        int max = Math.min(limit, MAX_RESULTS);
        List<Place> result = new ArrayList<>();
        if (GeocodingService.looksLikeAddress(text)) {
            result.addAll(geocoder.geocode(text));
        }
        try {
            for (Place p : photon.search(text, max)) {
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
        return List.copyOf(result.subList(0, Math.min(max, result.size())));
    }

    /** The Census address and a Photon address for the same spot. */
    private static boolean sameAddress(Place a, Place b) {
        return a.kind() == Place.Kind.ADDRESS && b.kind() == Place.Kind.ADDRESS
                && Places.meters(a.lat(), a.lon(), b.lat(), b.lon()) < 60;
    }
}
