package com.chicagoland.commuter.routing;

import java.util.List;

/**
 * One way to make the trip, labelled with how you get there.
 *
 * @param notes short remarks shown on the card, e.g. "Includes typical traffic for this time"
 */
public record TripOption(Kind kind, String title, Journey journey, List<String> notes, BusChoice busChoice) {

    public TripOption(Kind kind, String title, Journey journey, List<String> notes) {
        this(kind, title, journey, notes, null);
    }

    public TripOption with(Journey newJourney, BusChoice choice) {
        return new TripOption(kind, title, newJourney, notes, choice);
    }

    /**
     * The buses you could take from the transfer point to the destination, soonest arrival first.
     *
     * @param live the times come from Bus Tracker (otherwise they're scheduled times)
     */
    public record BusChoice(String atStop, boolean live, List<Bus> buses) {
    }

    /** Times are seconds after midnight of the travel day. */
    public record Bus(RouteInfo route, String boardStop, int departs, int arrives) {
    }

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
