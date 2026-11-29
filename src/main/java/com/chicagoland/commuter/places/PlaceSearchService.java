package com.chicagoland.commuter.places;

import com.chicagoland.commuter.gtfs.StopSearchService;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/** Search for the From and To boxes: an address match first (when the text looks like one), then stations. */
@Service
public class PlaceSearchService {

    private final StopSearchService stops;
    private final GeocodingService geocoder;

    public PlaceSearchService(StopSearchService stops, GeocodingService geocoder) {
        this.stops = stops;
        this.geocoder = geocoder;
    }

    public List<Place> search(String text, int offset, int limit) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<Place> addresses = GeocodingService.looksLikeAddress(text) ? geocoder.geocode(text) : List.of();
        List<Place> result = new ArrayList<>();
        if (offset < addresses.size()) {
            result.addAll(addresses.subList(offset, Math.min(addresses.size(), offset + limit)));
        }
        int stopOffset = Math.max(0, offset - addresses.size());
        int stopLimit = limit - result.size();
        if (stopLimit > 0) {
            for (var s : stops.search(text, stopOffset, stopLimit)) {
                result.add(new Place(s.name(), s.kind(), s.lat(), s.lon(), s.stopId(), Place.Kind.STATION));
            }
        }
        return result;
    }
}
