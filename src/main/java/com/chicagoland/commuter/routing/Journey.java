package com.chicagoland.commuter.routing;

import java.util.List;

/**
 * One way to make the trip. Times are seconds after midnight of the travel day.
 *
 * @param leaveAt when to start walking from the starting point
 * @param arriveAt when you reach the destination
 */
public record Journey(int leaveAt, int arriveAt, List<Leg> legs, String accessStopId, String egressStopId) {

    public Journey(int leaveAt, int arriveAt, List<Leg> legs) {
        this(leaveAt, arriveAt, legs, null, null);
    }

    public int transfers() {
        return Math.max(0, (int) legs.stream().filter(l -> l instanceof Ride).count() - 1);
    }

    public int durationSecs() {
        return arriveAt - leaveAt;
    }

    public sealed interface Leg permits Ride, Walk, Drive, Bike {
        int start();

        int end();
    }

    /**
     * Riding one vehicle from where you board to where you get off.
     *
     * @param liveNote live status shown under the ride, e.g. "Live: 8:23 · 2 min late", or null
     */
    public record Ride(RouteInfo route, String toward, String fromStop, String toStop, int start, int end,
                       int stopsTraveled, String tripId, String fromStopId, String toStopId, String liveNote)
            implements Leg {

        public Ride(RouteInfo route, String toward, String fromStop, String toStop, int start, int end,
                    int stopsTraveled, String tripId) {
            this(route, toward, fromStop, toStop, start, end, stopsTraveled, tripId, null, null, null);
        }

        public Ride withLive(int newEnd, String note) {
            return new Ride(route, toward, fromStop, toStop, start, newEnd, stopsTraveled, tripId, fromStopId,
                    toStopId, note);
        }
    }

    /**
     * Driving, e.g. from home to a Metra station's parking lot.
     *
     * @param typicalTraffic the time includes typical city traffic for that hour
     */
    public record Drive(String fromStop, String toStop, int start, int end, double meters, boolean typicalTraffic)
            implements Leg {
        public int minutes() {
            return Math.max(1, (int) Math.round((end - start) / 60.0));
        }
    }

    /**
     * Biking, on your own bike or a Divvy.
     *
     * @param bikeLaneShare      share of the distance on a city bike lane or path (0-1), or null if unknown
     * @param protectedLaneShare share on protected or buffered lanes and off-street paths (0-1), or null
     * @param divvy              Divvy details, e.g. "6 bikes at Canal St &amp; Adams St", or null for your own bike
     */
    public record Bike(String fromStop, String toStop, int start, int end, double meters, Double bikeLaneShare,
                       Double protectedLaneShare, String divvy) implements Leg {
        public int minutes() {
            return Math.max(1, (int) Math.round((end - start) / 60.0));
        }
    }

    /** Walking between stops, or to/from the start and destination. */
    public record Walk(String fromStop, String toStop, int start, int end) implements Leg {
        public int minutes() {
            return Math.max(1, (int) Math.round((end - start) / 60.0));
        }
    }
}
