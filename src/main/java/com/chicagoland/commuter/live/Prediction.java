package com.chicagoland.commuter.live;

import java.time.LocalDateTime;

/**
 * A live arrival prediction for a CTA bus or train at a stop.
 *
 * @param route   CTA route, e.g. "157" or "Blue"
 * @param stopId  CTA stop id (the GTFS stop id without the "cta:" prefix)
 * @param arrival predicted time, Chicago time
 * @param delayed the vehicle is flagged as delayed
 */
public record Prediction(String route, String stopId, LocalDateTime arrival, boolean delayed, String destination,
                         String vehicle) {
}
