package com.chicagoland.commuter.routing;

import com.chicagoland.commuter.live.CtaBusTracker;
import com.chicagoland.commuter.live.CtaTrainTracker;
import com.chicagoland.commuter.live.MetraRealtime;
import com.chicagoland.commuter.live.Prediction;
import com.chicagoland.commuter.routing.Timetable.Pattern;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Brings live data into trips that leave soon (within 90 minutes):
 * <ol>
 *   <li>If a Metra train is running late, everything after it is planned again from the late arrival.</li>
 *   <li>CTA bus and 'L' rides get their live arrival time from Bus Tracker / Train Tracker.</li>
 *   <li>When a trip ends with a CTA bus, every bus route from that spot to the destination is compared,
 *       using live times when available, so you can take whichever gets there first.</li>
 * </ol>
 * Without API keys, steps 1 and 2 are skipped and the bus choice uses scheduled times.
 */
@Component
@Order(100)
public class LiveAdjuster implements TripPlanner.PlanStep {

    /** Live data only matters for trips leaving between 15 minutes ago and 90 minutes from now. */
    static final Duration LIVE_WINDOW = Duration.ofMinutes(90);
    /** A Metra train this late re-plans the rest of the trip. */
    static final int REPLAN_DELAY_SECS = 2 * 60;
    /** Buses within this distance of the transfer stop count as alternatives. */
    static final double BUS_CHOICE_RADIUS_METERS = 400;

    private final CtaBusTracker buses;
    private final CtaTrainTracker trains;
    private final MetraRealtime metra;
    private final Clock clock;

    public LiveAdjuster(CtaBusTracker buses, CtaTrainTracker trains, MetraRealtime metra, Clock clock) {
        this.buses = buses;
        this.trains = trains;
        this.metra = metra;
        this.clock = clock;
    }

    @Override
    public void apply(TripPlanner.PlanContext c) {
        LocalDateTime now = LocalDateTime.now(clock.withZone(TripPlanner.CHICAGO));
        Duration ahead = Duration.between(now, c.when());
        if (ahead.compareTo(Duration.ofMinutes(-15)) < 0 || ahead.compareTo(LIVE_WINDOW) > 0) {
            return;
        }
        List<TripOption> options = c.options();
        for (int i = 0; i < options.size(); i++) {
            TripOption o = options.get(i);
            if (o.journey().legs().stream().noneMatch(l -> l instanceof Journey.Ride)) {
                continue;
            }
            Journey j = metraDelays(c, o.journey());
            j = ctaLive(c, j);
            options.set(i, o.with(j, busChoice(c, j).orElse(null)));
        }
    }

    /** Re-plans after the first Metra ride that's running late; marks Metra rides with their status. */
    Journey metraDelays(TripPlanner.PlanContext c, Journey j) {
        if (!metra.enabled()) {
            return j;
        }
        List<Journey.Leg> legs = new ArrayList<>(j.legs());
        for (int i = 0; i < legs.size(); i++) {
            if (!(legs.get(i) instanceof Journey.Ride ride) || !"metra".equals(ride.route().feedId())
                    || ride.toStopId() == null) {
                continue;
            }
            OptionalInt delay = metra.delayAt(unprefix(ride.tripId()), unprefix(ride.toStopId()));
            if (delay.isEmpty()) {
                continue;
            }
            int d = delay.getAsInt();
            if (d < REPLAN_DELAY_SECS) {
                legs.set(i, ride.withLive(ride.end(), "Live: " + lateness(d)));
                continue;
            }
            Journey.Ride late = ride.withLive(ride.end() + d, "Live: running " + Math.round(d / 60.0) + " min late");
            List<Journey.Leg> before = new ArrayList<>(legs.subList(0, i));
            before.add(late);
            return replanFrom(c, j, before, ride.toStopId(), late.end()).orElseGet(() -> {
                // No way to continue found: keep the original plan, shifted by the delay
                List<Journey.Leg> shifted = new ArrayList<>(before);
                for (Journey.Leg rest : j.legs().subList(before.size(), j.legs().size())) {
                    shifted.add(shift(rest, d));
                }
                return new Journey(j.leaveAt(), j.arriveAt() + d, List.copyOf(shifted), j.accessStopId(),
                        j.egressStopId());
            });
        }
        return new Journey(j.leaveAt(), j.arriveAt(), List.copyOf(legs), j.accessStopId(), j.egressStopId());
    }

    /** Plans from a stop at a given time (including walking to nearby stops) and joins it onto {@code before}. */
    private Optional<Journey> replanFrom(TripPlanner.PlanContext c, Journey original, List<Journey.Leg> before,
                                         String stopId, int arrivedAt) {
        Timetable tt = c.timetable();
        Integer stop = tt.stopIndex(stopId);
        if (stop == null) {
            return Optional.empty();
        }
        if (c.egress().containsKey(stop)) {
            // The late train was the last ride: just walk to the destination from here
            int walk = c.egress().get(stop);
            List<Journey.Leg> legs = new ArrayList<>(before);
            if (walk > 0) {
                legs.add(new Journey.Walk(tt.stopNames[stop], "Destination", arrivedAt, arrivedAt + walk));
            }
            return Optional.of(new Journey(original.leaveAt(), arrivedAt + walk, List.copyOf(legs),
                    original.accessStopId(), stopId));
        }
        Map<Integer, Integer> access = new HashMap<>();
        access.put(stop, 0);
        for (int w = tt.walkStart[stop]; w < tt.walkStart[stop + 1]; w++) {
            access.merge(tt.walkTo[w], tt.walkSecs[w], Math::min);
        }
        List<Journey> found = new Raptor(tt).search(access, arrivedAt + Raptor.TRANSFER_BUFFER_SECS, c.egress(), false);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        Journey rest = TripPlanner.pickBest(found);
        List<Journey.Leg> legs = new ArrayList<>(before);
        for (Journey.Leg leg : rest.legs()) {
            if (leg instanceof Journey.Walk w && "Start".equals(w.fromStop())) {
                // The walk from the late train to the next stop starts when the train arrives
                legs.add(new Journey.Walk(tt.stopNames[stop], w.toStop(), arrivedAt, arrivedAt + (w.end() - w.start())));
            } else {
                legs.add(leg);
            }
        }
        return Optional.of(new Journey(original.leaveAt(), rest.arriveAt(), List.copyOf(legs),
                original.accessStopId(), rest.egressStopId()));
    }

    /** Adds live arrival times to CTA rides leaving within the hour. */
    Journey ctaLive(TripPlanner.PlanContext c, Journey j) {
        if (!buses.enabled() && !trains.enabled()) {
            return j;
        }
        LocalDate day = c.when().toLocalDate();
        List<Journey.Leg> legs = new ArrayList<>();
        for (Journey.Leg leg : j.legs()) {
            if (leg instanceof Journey.Ride ride && "cta".equals(ride.route().feedId()) && ride.fromStopId() != null
                    && ride.liveNote() == null) {
                List<Prediction> predictions = ride.route().routeType() == 3
                        ? buses.predictions(List.of(unprefix(ride.fromStopId())), ride.route().shortName())
                        : trains.arrivals(unprefix(ride.fromStopId())).stream()
                                .filter(p -> p.route().equalsIgnoreCase(unprefix(ride.route().routeId()))).toList();
                Optional<Integer> next = predictions.stream()
                        .map(p -> secondsInto(day, p.arrival()))
                        .filter(t -> t >= ride.start() - 3 * 60)
                        .min(Comparator.naturalOrder());
                if (next.isPresent()) {
                    int diff = next.get() - ride.start();
                    leg = ride.withLive(ride.end(), "Live: " + clock(next.get()) + " · " + lateness(diff));
                }
            }
            legs.add(leg);
        }
        return new Journey(j.leaveAt(), j.arriveAt(), List.copyOf(legs), j.accessStopId(), j.egressStopId());
    }

    /**
     * For a trip whose last ride is a CTA bus: every bus route that runs from near that stop to the destination,
     * with when it leaves (live if possible) and when you'd arrive.
     */
    Optional<TripOption.BusChoice> busChoice(TripPlanner.PlanContext c, Journey j) {
        List<Journey.Leg> legs = j.legs();
        int last = -1;
        for (int i = legs.size() - 1; i >= 0; i--) {
            if (legs.get(i) instanceof Journey.Ride) {
                last = i;
                break;
            }
        }
        if (last < 0 || !(legs.get(last) instanceof Journey.Ride bus) || bus.route().routeType() != 3
                || !"cta".equals(bus.route().feedId()) || bus.fromStopId() == null) {
            return Optional.empty();
        }
        Timetable tt = c.timetable();
        Integer board = tt.stopIndex(bus.fromStopId());
        if (board == null) {
            return Optional.empty();
        }
        // You can be at the bus stop once the step before the bus is done
        int readyAt = last == 0 ? j.leaveAt() : legs.get(last - 1).end();

        Map<String, Option> bestPerRoute = new HashMap<>();
        for (int s = 0; s < tt.stopCount(); s++) {
            double d = tt.meters(board, s);
            if (d > BUS_CHOICE_RADIUS_METERS) {
                continue;
            }
            int walk = s == board ? 0 : Timetable.walkSeconds(d);
            for (int k = 0; k < tt.stopPatterns[s].length; k++) {
                Pattern p = tt.patterns[tt.stopPatterns[s][k]];
                if (p.route.routeType() != 3 || !"cta".equals(p.route.feedId())) {
                    continue;
                }
                int boardPos = tt.stopPatternPositions[s][k];
                for (int pos = boardPos + 1; pos < p.stops.length; pos++) {
                    Integer egress = c.egress().get(p.stops[pos]);
                    if (egress == null || p.tripCount() == 0) {
                        continue;
                    }
                    Option candidate = new Option(p, s, boardPos, pos, walk, egress);
                    Option current = bestPerRoute.get(p.route.routeId());
                    if (current == null || candidate.cost() < current.cost()) {
                        bestPerRoute.put(p.route.routeId(), candidate);
                    }
                    break;
                }
            }
        }
        if (bestPerRoute.size() < 2) {
            return Optional.empty();
        }
        LocalDate day = c.when().toLocalDate();
        boolean anyLive = false;
        List<TripOption.Bus> result = new ArrayList<>();
        for (Option o : bestPerRoute.values()) {
            int earliest = readyAt + o.walkToBoard() + (o.boardStop() == board ? 0 : Raptor.TRANSFER_BUFFER_SECS);
            int rideSecs = o.pattern().arrival(0, o.alightPos()) - o.pattern().departure(0, o.boardPos());
            Integer departs = null;
            if (buses.enabled()) {
                departs = buses.predictions(List.of(unprefix(tt.stopIds[o.boardStop()])), o.pattern().route.shortName())
                        .stream().map(p -> secondsInto(day, p.arrival())).filter(t -> t >= earliest)
                        .min(Comparator.naturalOrder()).orElse(null);
                anyLive |= departs != null;
            }
            if (departs == null) {
                int trip = o.pattern().earliestTrip(o.boardPos(), earliest);
                if (trip < 0) {
                    continue;
                }
                departs = o.pattern().departure(trip, o.boardPos());
                rideSecs = o.pattern().arrival(trip, o.alightPos()) - departs;
            }
            result.add(new TripOption.Bus(o.pattern().route, tt.stopNames[o.boardStop()], departs,
                    departs + rideSecs + o.egress()));
        }
        if (result.size() < 2) {
            return Optional.empty();
        }
        result.sort(Comparator.comparingInt(TripOption.Bus::arrives));
        return Optional.of(new TripOption.BusChoice(tt.stopNames[board], anyLive,
                List.copyOf(result.subList(0, Math.min(4, result.size())))));
    }

    /** One way to ride a bus route from near the transfer stop to near the destination. */
    private record Option(Pattern pattern, int boardStop, int boardPos, int alightPos, int walkToBoard, int egress) {
        /** Walking plus scheduled riding time, using the pattern's first trip. */
        int cost() {
            return walkToBoard + pattern.arrival(0, alightPos) - pattern.departure(0, boardPos) + egress;
        }
    }

    private static Journey.Leg shift(Journey.Leg leg, int secs) {
        return switch (leg) {
            case Journey.Ride r -> new Journey.Ride(r.route(), r.toward(), r.fromStop(), r.toStop(), r.start() + secs,
                    r.end() + secs, r.stopsTraveled(), r.tripId(), r.fromStopId(), r.toStopId(), r.liveNote());
            case Journey.Walk w -> new Journey.Walk(w.fromStop(), w.toStop(), w.start() + secs, w.end() + secs);
            case Journey.Drive d -> d;
            case Journey.Bike b -> b;
        };
    }

    static int secondsInto(LocalDate day, LocalDateTime time) {
        return (int) Duration.between(day.atStartOfDay(), time).getSeconds();
    }

    static String lateness(int diffSecs) {
        int min = (int) Math.round(diffSecs / 60.0);
        return min >= 2 ? min + " min late" : min <= -2 ? -min + " min early" : "on time";
    }

    private static String clock(int secs) {
        int s = Math.floorMod(secs, 86_400);
        int h = s / 3600;
        int m = s % 3600 / 60;
        return (h % 12 == 0 ? 12 : h % 12) + ":" + (m < 10 ? "0" : "") + m + (h < 12 ? " AM" : " PM");
    }

    private static String unprefix(String id) {
        int i = id.indexOf(':');
        return i < 0 ? id : id.substring(i + 1);
    }
}
