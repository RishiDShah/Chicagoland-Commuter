package com.chicagoland.commuter.routing;

import com.chicagoland.commuter.bike.BikeLaneService;
import com.chicagoland.commuter.bike.DivvyService;
import com.chicagoland.commuter.streets.StreetRouter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Adds bike options to a plan:
 * <ul>
 *   <li><b>Bike</b> the whole way, preferring bike lanes, with how much of it is on a lane</li>
 *   <li><b>Divvy + train</b>: walk to a Divvy station with a bike, ride to one next to an 'L' or Metra
 *       station, dock it, then take the train</li>
 * </ul>
 */
@Component
@Order(10)
public class BikeOptions implements TripPlanner.PlanStep {

    /** Longest bike ride offered for the whole trip. */
    static final double MAX_BIKE_TRIP_METERS = 20_000;
    /** Divvy + train looks at train stations this far from the start (closer ones you'd just walk to). */
    static final double MIN_DIVVY_TO_TRAIN_METERS = 1_200;
    static final double MAX_DIVVY_TO_TRAIN_METERS = 6_000;
    static final double MAX_WALK_TO_DIVVY_METERS = 500;
    static final double MAX_DOCK_TO_STATION_METERS = 300;
    /** Unlocking a bike, and docking it. */
    static final int UNLOCK_SECS = 60;
    static final int DOCK_SECS = 60;

    private final StreetRouter streets;
    private final BikeLaneService lanes;
    private final DivvyService divvy;

    public BikeOptions(StreetRouter streets, BikeLaneService lanes, DivvyService divvy) {
        this.streets = streets;
        this.lanes = lanes;
        this.divvy = divvy;
    }

    @Override
    public void apply(TripPlanner.PlanContext c) {
        if (!streets.ready()) {
            return;
        }
        bikeWholeWay(c);
        divvyAndTrain(c);
    }

    private void bikeWholeWay(TripPlanner.PlanContext c) {
        double straight = Timetable.meters(c.from().lat(), c.from().lon(), c.to().lat(), c.to().lon());
        if (straight < 500 || straight > MAX_BIKE_TRIP_METERS) {
            return;
        }
        streets.route(c.from().lat(), c.from().lon(), c.to().lat(), c.to().lon(), StreetRouter.Mode.BIKE)
                .ifPresent(route -> {
                    var coverage = lanes.coverage(route.points());
                    int start = c.departSecs();
                    var leg = new Journey.Bike(c.from().label(), c.to().label(), start, start + route.seconds(),
                            route.meters(), coverage == null ? null : coverage.lane(),
                            coverage == null ? null : coverage.protectedLane(), null);
                    List<String> notes = new ArrayList<>();
                    divvy.nearestWithBike(c.from().lat(), c.from().lon(), MAX_WALK_TO_DIVVY_METERS)
                            .ifPresent(s -> notes.add("Divvy: " + bikes(s) + " at " + s.name()));
                    c.options().add(new TripOption(TripOption.Kind.BIKE, "Bike the whole way",
                            new Journey(start, start + route.seconds(), List.of(leg)), List.copyOf(notes)));
                });
    }

    /** A train station you could bike to, with the Divvy dock next to it. */
    private record Candidate(int stop, DivvyService.Station dock, int dockToStopSecs) {
    }

    private void divvyAndTrain(TripPlanner.PlanContext c) {
        if (c.egress().isEmpty()) {
            return;
        }
        var startDock = divvy.nearestWithBike(c.from().lat(), c.from().lon(), MAX_WALK_TO_DIVVY_METERS);
        if (startDock.isEmpty()) {
            return;
        }
        var dock = startDock.get();
        Timetable tt = c.timetable();

        // Train stations ('L' and Metra) a bike ride away, the six closest station names
        Map<String, List<Integer>> byName = new LinkedHashMap<>();
        List<Integer> nearby = new ArrayList<>();
        for (int s = 0; s < tt.stopCount(); s++) {
            if (!isTrainStop(tt, s)) {
                continue;
            }
            double d = Timetable.meters(c.from().lat(), c.from().lon(), tt.lat[s], tt.lon[s]);
            if (d >= MIN_DIVVY_TO_TRAIN_METERS && d <= MAX_DIVVY_TO_TRAIN_METERS) {
                nearby.add(s);
            }
        }
        nearby.sort(Comparator.comparingDouble(s -> Timetable.meters(c.from().lat(), c.from().lon(), tt.lat[s], tt.lon[s])));
        for (int s : nearby) {
            if (byName.size() < 6 || byName.containsKey(tt.stopNames[s])) {
                byName.computeIfAbsent(tt.stopNames[s], k -> new ArrayList<>()).add(s);
            }
        }

        List<Candidate> candidates = new ArrayList<>();
        Map<String, DivvyService.Station> endDocks = new HashMap<>();
        for (List<Integer> stops : byName.values()) {
            for (int s : stops) {
                divvy.nearestWithDock(tt.lat[s], tt.lon[s], MAX_DOCK_TO_STATION_METERS).ifPresent(end -> {
                    endDocks.put(end.id(), end);
                    candidates.add(new Candidate(s, end,
                            Timetable.walkSeconds(Timetable.meters(end.lat(), end.lon(), tt.lat[s], tt.lon[s]))));
                });
            }
        }
        if (candidates.isEmpty()) {
            return;
        }
        Map<String, Integer> bikeTimes = streets.timesTo(dock.lat(), dock.lon(),
                endDocks.values().stream().map(d -> new StreetRouter.Target(d.id(), d.lat(), d.lon())).toList(),
                StreetRouter.Mode.BIKE, 40 * 60);

        int walkToDock = Timetable.walkSeconds(Timetable.meters(c.from().lat(), c.from().lon(), dock.lat(), dock.lon()));
        Map<Integer, Integer> access = new HashMap<>();
        Map<Integer, Candidate> chosenFor = new HashMap<>();
        for (Candidate cand : candidates) {
            Integer bike = bikeTimes.get(cand.dock().id());
            if (bike == null) {
                continue;
            }
            int secs = walkToDock + UNLOCK_SECS + bike + DOCK_SECS + cand.dockToStopSecs();
            if (secs < access.getOrDefault(cand.stop(), Integer.MAX_VALUE)) {
                access.put(cand.stop(), secs);
                chosenFor.put(cand.stop(), cand);
            }
        }
        if (access.isEmpty()) {
            return;
        }
        List<Journey> found = new Raptor(tt).search(access, c.departSecs(), c.egress(), false);
        if (found.isEmpty()) {
            return;
        }
        Journey best = TripPlanner.pickBest(found);
        Integer stop = tt.stopIndex(best.accessStopId());
        Candidate cand = stop == null ? null : chosenFor.get(stop);
        if (cand == null || !(best.legs().getFirst() instanceof Journey.Walk opening)) {
            return;
        }
        int bikeSecs = bikeTimes.get(cand.dock().id());
        var route = streets.route(dock.lat(), dock.lon(), cand.dock().lat(), cand.dock().lon(), StreetRouter.Mode.BIKE);
        var coverage = route.map(r -> lanes.coverage(r.points())).orElse(null);

        int t = opening.start();
        List<Journey.Leg> legs = new ArrayList<>();
        legs.add(new Journey.Walk("Start", dock.name() + " (Divvy)", t, t + walkToDock));
        t += walkToDock + UNLOCK_SECS;
        legs.add(new Journey.Bike(dock.name(), cand.dock().name(), t, t + bikeSecs,
                route.map(StreetRouter.Route::meters).orElse(0.0),
                coverage == null ? null : coverage.lane(), coverage == null ? null : coverage.protectedLane(),
                bikes(dock) + " at " + dock.name() + " · " + docks(cand.dock()) + " at " + cand.dock().name()));
        t += bikeSecs + DOCK_SECS;
        legs.add(new Journey.Walk(cand.dock().name(), tt.stopNames[cand.stop()], t, opening.end()));
        legs.addAll(best.legs().subList(1, best.legs().size()));
        var journey = new Journey(best.leaveAt(), best.arriveAt(), List.copyOf(legs), best.accessStopId(),
                best.egressStopId());
        c.options().add(new TripOption(TripOption.Kind.BIKE_AND_TRAIN, "Divvy to " + tt.stopNames[cand.stop()],
                journey, List.of("Bike and dock counts are live and can change before you get there")));
    }

    /** Served by an 'L' line (route type 1) or Metra (route type 2). */
    private static boolean isTrainStop(Timetable tt, int s) {
        for (int p : tt.stopPatterns[s]) {
            int type = tt.patterns[p].route.routeType();
            if (type == 1 || type == 2) {
                return true;
            }
        }
        return false;
    }

    private static String bikes(DivvyService.Station s) {
        String n = s.bikes() == 1 ? "1 bike" : s.bikes() + " bikes";
        return s.ebikes() > 0 ? n + " (" + s.ebikes() + " electric)" : n;
    }

    private static String docks(DivvyService.Station s) {
        return s.docks() == 1 ? "1 open dock" : s.docks() + " open docks";
    }
}
