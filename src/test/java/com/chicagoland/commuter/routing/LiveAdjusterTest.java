package com.chicagoland.commuter.routing;

import static org.assertj.core.api.Assertions.assertThat;

import com.chicagoland.commuter.live.CtaBusTracker;
import com.chicagoland.commuter.live.CtaTrainTracker;
import com.chicagoland.commuter.live.LiveProperties;
import com.chicagoland.commuter.live.MetraRealtime;
import com.chicagoland.commuter.live.Prediction;
import com.chicagoland.commuter.places.Place;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

/**
 * Live data on a small network: Metra from Bartlett to Union Station, then the 157, 7 or 60 bus to UIC.
 * Live services are replaced with stand-ins that return set predictions.
 */
class LiveAdjusterTest {

    static final LocalDate DAY = LocalDate.of(2026, 11, 30);
    static final LiveProperties NO_KEYS = new LiveProperties(null, null, null, "", "", "");
    static final RouteInfo METRA = new RouteInfo("metra:MD-W", "metra", "MD-W", "Milwaukee District West", 2, null);
    static final RouteInfo BUS_157 = new RouteInfo("cta:157", "cta", "157", "Streeterville/Taylor", 3, null);
    static final RouteInfo BUS_7 = new RouteInfo("cta:7", "cta", "7", "Harrison", 3, null);
    static final RouteInfo BUS_60 = new RouteInfo("cta:60", "cta", "60", "Blue Island/26th", 3, null);
    static final Place BARTLETT = new Place("Bartlett", "Metra station", 41.9922, -88.1839, "metra:BARTLETT",
            Place.Kind.STATION);
    static final Place UIC = new Place("UIC-Halsted", "CTA 'L' station", 41.875474, -87.649707, "cta:40350",
            Place.Kind.STATION);

    final Timetable tt;

    LiveAdjusterTest() {
        var b = new Timetable.Builder();
        int bartlett = b.addStop("metra:BARTLETT", "Bartlett", 41.9922, -88.1839);
        int cus = b.addStop("metra:CUS", "Chicago Union Station", 41.8789, -87.6389);
        int canal = b.addStop("cta:15993", "Canal & Jackson", 41.87814, -87.63954);
        int clinton = b.addStop("cta:1100", "Clinton & Jackson", 41.8781, -87.6410);
        int polk = b.addStop("cta:1281", "Halsted & Polk", 41.87196, -87.64693);
        int harrison = b.addStop("cta:1300", "Harrison & Halsted", 41.8742, -87.6470);
        trip(b, "metra:MW2208", METRA, new int[] {bartlett, cus}, t(7, 28), t(8, 15));
        trip(b, "cta:157a", BUS_157, new int[] {canal, polk}, t(8, 21), t(8, 34));
        trip(b, "cta:157b", BUS_157, new int[] {canal, polk}, t(8, 41), t(8, 54));
        trip(b, "cta:7a", BUS_7, new int[] {canal, harrison}, t(8, 25), t(8, 38));
        trip(b, "cta:7b", BUS_7, new int[] {canal, harrison}, t(8, 35), t(8, 47));
        trip(b, "cta:60a", BUS_60, new int[] {clinton, harrison}, t(8, 29), t(8, 41));
        tt = b.build(500);
    }

    static int t(int h, int m) {
        return h * 3600 + m * 60;
    }

    static void trip(Timetable.Builder b, String id, RouteInfo route, int[] stops, int... times) {
        boolean[] yes = new boolean[stops.length];
        Arrays.fill(yes, true);
        b.addTrip(id, route, stops, times, times, yes, yes);
    }

    /** Plans Bartlett → UIC at 7:00 and runs the live step with the given clock and live services. */
    TripOption plan(LocalDateTime now, CtaBusTracker buses, MetraRealtime metra) {
        LocalDateTime when = DAY.atTime(7, 0);
        var walkAccess = tt.stopsNear(BARTLETT.lat(), BARTLETT.lon(), 800);
        var egress = tt.stopsNear(UIC.lat(), UIC.lon(), 800);
        Journey j = TripPlanner.pickBest(new Raptor(tt).search(walkAccess, when.toLocalTime().toSecondOfDay(), egress));
        List<TripOption> options = new ArrayList<>(List.of(new TripOption(TripOption.Kind.TRANSIT, "test", j, List.of())));
        var context = new TripPlanner.PlanContext(BARTLETT, UIC, when, tt, walkAccess, egress, options, new ArrayList<>());
        var clock = Clock.fixed(now.atZone(ZoneId.of("America/Chicago")).toInstant(), ZoneId.of("America/Chicago"));
        new LiveAdjuster(buses, new CtaTrainTracker(NO_KEYS), metra, clock).apply(context);
        return options.getFirst();
    }

    static CtaBusTracker busesSaying(Map<String, List<LocalDateTime>> byRoute) {
        return new CtaBusTracker(NO_KEYS) {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public List<Prediction> predictions(Collection<String> stopIds, String route) {
                return byRoute.getOrDefault(route, List.of()).stream()
                        .map(time -> new Prediction(route, stopIds.iterator().next(), time, false, null, null)).toList();
            }
        };
    }

    static MetraRealtime metraLateBy(int secs) {
        return new MetraRealtime(NO_KEYS) {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public OptionalInt delayAt(String tripId, String stopId) {
                return OptionalInt.of(secs);
            }
        };
    }

    @Test
    void withoutKeysTheBusChoiceUsesScheduledTimes() {
        var option = plan(DAY.atTime(6, 50), new CtaBusTracker(NO_KEYS), new MetraRealtime(NO_KEYS));

        var choice = option.busChoice();
        assertThat(choice.live()).isFalse();
        assertThat(choice.atStop()).isEqualTo("Canal & Jackson");
        assertThat(choice.buses()).extracting(b -> b.route().shortName()).containsExactly("157", "7", "60");
        assertThat(choice.buses().getFirst().departs()).isEqualTo(t(8, 21));
    }

    @Test
    void liveBusTimesUpdateTheRideAndTheChoice() {
        var buses = busesSaying(Map.of(
                "157", List.of(DAY.atTime(8, 30)),          // running 9 minutes late
                "7", List.of(DAY.atTime(8, 22)),
                "60", List.of(DAY.atTime(8, 27))));

        var option = plan(DAY.atTime(7, 0), buses, new MetraRealtime(NO_KEYS));

        var bus = (Journey.Ride) option.journey().legs().stream()
                .filter(l -> l instanceof Journey.Ride r && r.route().shortName().equals("157")).findFirst().orElseThrow();
        assertThat(bus.liveNote()).isEqualTo("Live: 8:30 AM · 9 min late");
        var choice = option.busChoice();
        assertThat(choice.live()).isTrue();
        // With the 157 late, the 7 now gets there first
        assertThat(choice.buses().getFirst().route().shortName()).isEqualTo("7");
        assertThat(choice.buses().getFirst().departs()).isEqualTo(t(8, 22));
    }

    @Test
    void lateMetraTrainReplansTheRestOfTheTrip() {
        var option = plan(DAY.atTime(6, 55), new CtaBusTracker(NO_KEYS), metraLateBy(10 * 60));

        var legs = option.journey().legs();
        var train = (Journey.Ride) legs.getFirst();
        assertThat(train.liveNote()).isEqualTo("Live: running 10 min late");
        assertThat(train.end()).isEqualTo(t(8, 25));
        // The walk to the bus starts when the late train arrives, and a later bus is chosen
        assertThat(legs.get(1).start()).isEqualTo(t(8, 25));
        var bus = (Journey.Ride) legs.stream().skip(2).filter(l -> l instanceof Journey.Ride).findFirst().orElseThrow();
        assertThat(bus.start()).isGreaterThanOrEqualTo(t(8, 29));
        assertThat(option.journey().arriveAt()).isGreaterThan(t(8, 42));
    }

    @Test
    void slightlyLateTrainKeepsThePlan() {
        var option = plan(DAY.atTime(6, 55), new CtaBusTracker(NO_KEYS), metraLateBy(60));

        var train = (Journey.Ride) option.journey().legs().getFirst();
        assertThat(train.liveNote()).isEqualTo("Live: on time");
        assertThat(train.end()).isEqualTo(t(8, 15));
    }

    @Test
    void tripsFarInTheFutureAreLeftAlone() {
        var option = plan(DAY.atTime(4, 0), busesSaying(Map.of("157", List.of(DAY.atTime(8, 30)))), metraLateBy(600));

        assertThat(option.busChoice()).isNull();
        assertThat(option.journey().legs()).noneMatch(l -> l instanceof Journey.Ride r && r.liveNote() != null);
    }
}
