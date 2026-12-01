package com.chicagoland.commuter.routing;

import com.chicagoland.commuter.gtfs.SchedulesImportedEvent;
import com.chicagoland.commuter.places.Place;
import com.chicagoland.commuter.streets.StreetRouter;
import com.chicagoland.commuter.streets.TrafficModel;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Plans a trip between two places and returns several ways to make it:
 * <ul>
 *   <li><b>Transit</b>: walk to nearby stops, then trains and buses (RAPTOR)</li>
 *   <li><b>Park &amp; ride</b>: drive to one of several Metra stations, park, then ride</li>
 *   <li><b>Bike</b> and <b>Divvy + train</b>: added by {@link BikeOptions}</li>
 *   <li><b>Drive</b> the whole way, for comparison</li>
 * </ul>
 */
@Service
public class TripPlanner {

    private static final Logger log = LoggerFactory.getLogger(TripPlanner.class);
    static final ZoneId CHICAGO = ZoneId.of("America/Chicago");

    /** How far you're willing to walk from the start, or to the destination. */
    static final double MAX_ACCESS_WALK_METERS = 800;
    /** Each transfer counts as this many extra seconds when choosing the best option. */
    static final int TRANSFER_PENALTY_SECS = 10 * 60;
    /** Time to park and walk from the lot to the platform. */
    static final int PARKING_SECS = 5 * 60;
    /** Longest drive to a park-and-ride station. */
    static final int MAX_PARK_AND_RIDE_DRIVE_SECS = 40 * 60;
    /** Park & ride is offered when the start is at least this far from the Loop. */
    static final double PARK_AND_RIDE_MIN_LOOP_METERS = 12_000;
    /** Stations closer than this to the Loop have no commuter parking. */
    static final double PARKING_MIN_LOOP_METERS = 8_000;
    static final double LOOP_LAT = 41.8781;
    static final double LOOP_LON = -87.6298;

    public record Plan(List<TripOption> options, String message, List<String> notices) {
    }

    /** "Arrive by" looks at departures up to this long before the arrival time. */
    static final int ARRIVE_BY_WINDOW_SECS = 3 * 3600;

    private final TimetableLoader loader;
    private final StreetRouter streets;
    private final TrafficModel traffic;
    private final List<PlanStep> extraSteps;
    private final Map<LocalDate, Timetable> cache = new LinkedHashMap<>();

    /** Extra kinds of options (bike, Divvy) or live adjustments plugged in by other parts of the app. */
    public interface PlanStep {
        void apply(PlanContext context);
    }

    /**
     * Everything a planning step needs, and the options found so far.
     *
     * @param when     the time to leave, or with {@code arriveBy} the time to be there
     * @param arriveBy plan to arrive by {@code when} (leaving as late as possible) instead of leaving at it
     */
    public record PlanContext(Place from, Place to, LocalDateTime when, boolean arriveBy, Timetable timetable,
                              Map<Integer, Integer> walkAccess, Map<Integer, Integer> egress,
                              List<TripOption> options, List<String> notices) {

        public PlanContext(Place from, Place to, LocalDateTime when, Timetable timetable,
                           Map<Integer, Integer> walkAccess, Map<Integer, Integer> egress,
                           List<TripOption> options, List<String> notices) {
            this(from, to, when, false, timetable, walkAccess, egress, options, notices);
        }

        /** The chosen time as seconds after midnight: departure, or arrival with {@code arriveBy}. */
        public int timeSecs() {
            return when.toLocalTime().toSecondOfDay();
        }

        /** The departure time (only meaningful when not planning to arrive by a time). */
        public int departSecs() {
            return timeSecs();
        }

        /** When a trip of fixed length (biking, driving) should start. */
        public int startFor(int durationSecs) {
            return arriveBy ? timeSecs() - durationSecs : timeSecs();
        }

        /**
         * The best way to ride from these starting stops: the soonest arrival when leaving at the time, or
         * the latest departure that still arrives on time.
         */
        public Optional<Journey> bestJourney(Raptor raptor, Map<Integer, Integer> access, boolean allowNoRide) {
            if (arriveBy) {
                return latestArrivingBy(raptor, access, egress, timeSecs(), allowNoRide);
            }
            List<Journey> found = raptor.search(access, departSecs(), egress, allowNoRide);
            return found.isEmpty() ? Optional.empty() : Optional.of(pickBest(found));
        }
    }

    public TripPlanner(TimetableLoader loader, StreetRouter streets, TrafficModel traffic, List<PlanStep> extraSteps) {
        this.loader = loader;
        this.streets = streets;
        this.traffic = traffic;
        this.extraSteps = extraSteps;
    }

    public Plan plan(Place from, Place to, LocalDateTime when) {
        return plan(from, to, when, false);
    }

    /** With {@code arriveBy}, {@code time} is when to be at the destination; options leave as late as they can. */
    public Plan plan(Place from, Place to, LocalDateTime time, boolean arriveBy) {
        LocalDateTime when = time;
        if (Timetable.meters(from.lat(), from.lon(), to.lat(), to.lon()) < 50) {
            return new Plan(List.of(), "Start and destination are the same place.", List.of());
        }
        Timetable tt = timetable(when.toLocalDate());
        List<String> notices = new ArrayList<>();
        List<TripOption> options = new ArrayList<>();
        Map<Integer, Integer> walkAccess = tt.stopsNear(from.lat(), from.lon(), MAX_ACCESS_WALK_METERS);
        Map<Integer, Integer> egress = tt.stopsNear(to.lat(), to.lon(), MAX_ACCESS_WALK_METERS);
        var context = new PlanContext(from, to, when, arriveBy, tt, walkAccess, egress, options, notices);

        if (!egress.isEmpty()) {
            transitOptions(context);
            parkAndRideOptions(context);
        }
        driveOption(context);
        for (PlanStep step : extraSteps) {
            try {
                step.apply(context);
            } catch (RuntimeException e) {
                log.warn("Planning step {} failed", step.getClass().getSimpleName(), e);
            }
        }
        if (!streets.ready() && streets.state() == StreetRouter.State.LOADING) {
            notices.add("The street map is still loading, so driving and biking options will appear in a few minutes.");
        }

        List<TripOption> sorted = new ArrayList<>(options);
        // Best first; driving the whole way is shown last, as a comparison. Arriving by a time, "best" means
        // leaving as late as possible (each transfer counts like leaving 10 minutes earlier).
        Comparator<TripOption> best = arriveBy
                ? Comparator.comparingInt(o -> -o.journey().leaveAt() + TRANSFER_PENALTY_SECS * o.journey().transfers())
                : Comparator.comparingInt(TripOption::score);
        sorted.sort(Comparator.comparing((TripOption o) -> o.kind() == TripOption.Kind.DRIVE).thenComparing(best));
        String message = sorted.isEmpty()
                ? egress.isEmpty() && walkAccess.isEmpty()
                    ? "No transit near either place on " + when.toLocalDate() + "."
                    : arriveBy ? "No trips get there by that time." : "No trips found for the rest of that day."
                : null;
        return new Plan(List.copyOf(sorted), message, List.copyOf(notices));
    }

    /**
     * Up to 3 departures, walking to nearby stops. A departure that only means waiting longer for the same
     * connection (a later one arrives just as soon) is left out.
     */
    private void transitOptions(PlanContext c) {
        if (c.walkAccess().isEmpty()) {
            return;
        }
        var raptor = new Raptor(c.timetable());
        if (c.arriveBy()) {
            arriveByTransitOptions(c, raptor);
            return;
        }
        int depart = c.departSecs();
        List<Journey> found = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            List<Journey> journeys = raptor.search(c.walkAccess(), depart, c.egress());
            if (journeys.isEmpty()) {
                break;
            }
            Journey best = pickBest(journeys);
            found.add(best);
            if (best.legs().stream().noneMatch(l -> l instanceof Journey.Ride)) {
                break; // walking is the answer; no point searching later departures
            }
            if (withoutDominated(found).size() >= 3 && found.size() >= 3) {
                break;
            }
            depart = best.leaveAt() + 60;
        }
        for (Journey j : withoutDominated(found).stream().limit(3).toList()) {
            boolean walkOnly = j.legs().stream().noneMatch(l -> l instanceof Journey.Ride);
            c.options().add(new TripOption(TripOption.Kind.TRANSIT, walkOnly ? "Walk" : titleFor(j), j, List.of()));
        }
    }

    /**
     * Arriving by a time: the latest departure that makes it, then the connection before that, and so on
     * (up to 3), latest first.
     */
    private void arriveByTransitOptions(PlanContext c, Raptor raptor) {
        List<Journey> found = new ArrayList<>();
        int deadline = c.timeSecs();
        for (int i = 0; i < 3; i++) {
            Optional<Journey> j = latestArrivingBy(raptor, c.walkAccess(), c.egress(), deadline, true);
            if (j.isEmpty()) {
                break;
            }
            found.add(j.get());
            if (j.get().legs().stream().noneMatch(l -> l instanceof Journey.Ride)) {
                break;
            }
            deadline = j.get().arriveAt() - 60;   // an earlier connection for the next option
        }
        for (Journey j : withoutDominated(found)) {
            boolean walkOnly = j.legs().stream().noneMatch(l -> l instanceof Journey.Ride);
            c.options().add(new TripOption(TripOption.Kind.TRANSIT, walkOnly ? "Walk" : titleFor(j), j, List.of()));
        }
    }

    /**
     * The journey that leaves latest and still arrives by {@code deadline}. Arrival time only grows as the
     * departure gets later, so the latest departure is found by halving the search window (about 8 searches).
     */
    static Optional<Journey> latestArrivingBy(Raptor raptor, Map<Integer, Integer> access, Map<Integer, Integer> egress,
                                              int deadline, boolean allowNoRide) {
        int lo = Math.max(0, deadline - ARRIVE_BY_WINDOW_SECS);
        Journey best = onTime(raptor.search(access, lo, egress, allowNoRide), deadline);
        if (best == null) {
            return Optional.empty();   // even leaving at the start of the window is too late
        }
        lo = Math.max(lo, best.leaveAt());
        int hi = deadline;
        while (hi - lo > 60) {
            int mid = (lo + hi) >>> 1;
            Journey j = onTime(raptor.search(access, mid, egress, allowNoRide), deadline);
            if (j != null) {
                best = j;
                lo = Math.max(mid, j.leaveAt());
            } else {
                hi = mid;
            }
        }
        return Optional.of(best);
    }

    /** The best of the journeys that arrive by the deadline, or null. */
    private static Journey onTime(List<Journey> found, int deadline) {
        List<Journey> inTime = found.stream().filter(j -> j.arriveAt() <= deadline).toList();
        return inTime.isEmpty() ? null : pickBest(inTime);
    }

    /** Drops journeys where a later one (leaving later) arrives at the same time or sooner. */
    static List<Journey> withoutDominated(List<Journey> journeys) {
        List<Journey> kept = new ArrayList<>();
        for (Journey j : journeys) {
            boolean dominated = journeys.stream().anyMatch(o -> o != j && o.leaveAt() > j.leaveAt()
                    && o.arriveAt() <= j.arriveAt());
            if (!dominated) {
                kept.add(j);
            }
        }
        return kept;
    }

    /** Drives to each of the nearest Metra stations with parking and rides from there; keeps the 3 best. */
    private void parkAndRideOptions(PlanContext c) {
        if (!streets.ready() || c.from().isStation()
                || Timetable.meters(c.from().lat(), c.from().lon(), LOOP_LAT, LOOP_LON) < PARK_AND_RIDE_MIN_LOOP_METERS) {
            return;
        }
        Timetable tt = c.timetable();
        List<StreetRouter.Target> stations = new ArrayList<>();
        for (int s = 0; s < tt.stopCount(); s++) {
            if (tt.stopIds[s].startsWith("metra:") && tt.stopPatterns[s].length > 0
                    && Timetable.meters(tt.lat[s], tt.lon[s], LOOP_LAT, LOOP_LON) >= PARKING_MIN_LOOP_METERS
                    && Timetable.meters(tt.lat[s], tt.lon[s], c.from().lat(), c.from().lon()) <= 45_000) {
                stations.add(new StreetRouter.Target(tt.stopIds[s], tt.lat[s], tt.lon[s]));
            }
        }
        Map<String, Integer> driveTimes = streets.timesTo(c.from().lat(), c.from().lon(), stations,
                StreetRouter.Mode.CAR, MAX_PARK_AND_RIDE_DRIVE_SECS);
        var raptor = new Raptor(tt);
        List<TripOption> found = new ArrayList<>();
        driveTimes.entrySet().stream()
                .sorted(Map.Entry.comparingByValue())
                .limit(6)
                .forEach(e -> {
                    int stop = tt.stopIndex(e.getKey());
                    int driveSecs = e.getValue();
                    Optional<Journey> journey = c.bestJourney(raptor, Map.of(stop, driveSecs + PARKING_SECS), false);
                    if (journey.isEmpty()) {
                        return;
                    }
                    Journey j = withDriveStart(journey.get(), c.from(), tt.stopNames[stop], driveSecs);
                    found.add(new TripOption(TripOption.Kind.PARK_AND_RIDE, "Park & ride at " + tt.stopNames[stop],
                            j, List.of("Includes " + PARKING_SECS / 60 + " min to park and get to the platform")));
                });
        found.sort(c.arriveBy()
                ? Comparator.comparingInt(o -> -o.journey().leaveAt() + TRANSFER_PENALTY_SECS * o.journey().transfers())
                : Comparator.comparingInt(TripOption::score));
        Set<String> seenTrips = new HashSet<>();
        int kept = 0;
        for (TripOption o : found) {
            String firstTrip = o.journey().legs().stream().filter(l -> l instanceof Journey.Ride)
                    .map(l -> ((Journey.Ride) l).tripId()).findFirst().orElse("");
            // Two stations on the same train usually give the same trip; keep the better one
            if (kept < 3 && seenTrips.add(firstTrip)) {
                c.options().add(o);
                kept++;
            }
        }
    }

    /** Replaces the opening "walk to the station" with the drive plus parking. */
    private static Journey withDriveStart(Journey j, Place from, String stationName, int driveSecs) {
        List<Journey.Leg> legs = new ArrayList<>(j.legs());
        Journey.Leg first = legs.removeFirst();
        int start = first.start();
        legs.addFirst(new Journey.Walk("Parking", stationName, start + driveSecs, first.end()));
        legs.addFirst(new Journey.Drive(from.label(), stationName, start, start + driveSecs, 0, false));
        return new Journey(j.leaveAt(), j.arriveAt(), List.copyOf(legs), j.accessStopId(), j.egressStopId());
    }

    /** Driving the whole way, with typical city traffic for that hour. */
    private void driveOption(PlanContext c) {
        if (!streets.ready()
                || Timetable.meters(c.from().lat(), c.from().lon(), c.to().lat(), c.to().lon()) < 2_000) {
            return;
        }
        streets.route(c.from().lat(), c.from().lon(), c.to().lat(), c.to().lon(), StreetRouter.Mode.CAR)
                .ifPresent(route -> {
                    var adjusted = traffic.adjust(route, c.when());
                    int start = c.startFor(adjusted.seconds());
                    int end = start + adjusted.seconds();
                    var leg = new Journey.Drive(c.from().label(), c.to().label(), start, end, route.meters(),
                            adjusted.usedCityTraffic());
                    List<String> notes = new ArrayList<>();
                    if (adjusted.usedCityTraffic()) {
                        notes.add("Includes typical city traffic for this time");
                    }
                    notes.add("Plus time to find parking");
                    c.options().add(new TripOption(TripOption.Kind.DRIVE, "Drive the whole way",
                            new Journey(start, end, List.of(leg)), List.copyOf(notes)));
                });
    }

    static Journey pickBest(List<Journey> found) {
        return found.stream()
                .min(Comparator.comparingInt((Journey j) -> j.arriveAt() + TRANSFER_PENALTY_SECS * j.transfers()))
                .orElseThrow();
    }

    /** e.g. "Metra MD-W + Bus 126". */
    static String titleFor(Journey j) {
        List<String> names = j.legs().stream().filter(l -> l instanceof Journey.Ride)
                .map(l -> ((Journey.Ride) l).route().displayName()).distinct().toList();
        return String.join(" + ", names);
    }

    /** One day's timetable, built once and reused. Keeps the two most recent days. */
    public synchronized Timetable timetable(LocalDate date) {
        Timetable tt = cache.get(date);
        if (tt == null) {
            tt = loader.load(date);
            cache.put(date, tt);
            while (cache.size() > 2) {
                cache.remove(cache.keySet().iterator().next());
            }
        }
        return tt;
    }

    /** New schedules were imported: forget old timetables and get today's ready in the background. */
    @EventListener
    public void onSchedulesImported(SchedulesImportedEvent event) {
        synchronized (this) {
            cache.clear();
        }
        Thread.ofVirtual().name("timetable-preload").start(() -> {
            try {
                timetable(LocalDate.now(CHICAGO));
            } catch (RuntimeException e) {
                log.warn("Could not prepare today's timetable", e);
            }
        });
    }
}
