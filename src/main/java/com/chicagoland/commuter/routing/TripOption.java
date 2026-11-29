package com.chicagoland.commuter.routing;

import java.util.List;

/**
 * One way to make the trip, labelled with how you get there.
 *
 * @param notes short remarks shown on the card, e.g. "Includes typical traffic for this time"
 */
public record TripOption(Kind kind, String title, Journey journey, List<String> notes) {

    public enum Kind {
        TRANSIT("Transit"), PARK_AND_RIDE("Park & ride"), BIKE_AND_TRAIN("Divvy + train"), BIKE("Bike"),
        DRIVE("Drive");

        public final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    /** Lower is better: arrival time, with each transfer counted as 10 extra minutes. */
    public int score() {
        return journey.arriveAt() + TripPlanner.TRANSFER_PENALTY_SECS * journey.transfers();
    }
}
