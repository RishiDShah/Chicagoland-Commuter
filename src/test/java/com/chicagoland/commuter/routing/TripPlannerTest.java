package com.chicagoland.commuter.routing;

import static org.assertj.core.api.Assertions.assertThat;

import com.chicagoland.commuter.TestcontainersConfiguration;
import com.chicagoland.commuter.gtfs.GtfsDownloader;
import com.chicagoland.commuter.gtfs.GtfsImporter;
import com.chicagoland.commuter.gtfs.GtfsProperties;
import com.chicagoland.commuter.places.Place;
import com.chicagoland.commuter.streets.StreetRouter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/** The Elgin → UIC commute on the sample feeds and the small test street map. */
@SpringBootTest(properties = {
        "commuter.streets.enabled=true",
        "commuter.streets.osm-file=src/test/resources/osm/test-area.osm",
        "commuter.streets.graph-dir=target/test-graph-${random.uuid}"})
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class TripPlannerTest {

    @Autowired
    GtfsImporter importer;
    @Autowired
    TripPlanner planner;
    @Autowired
    StreetRouter streets;
    @Autowired
    com.chicagoland.commuter.bike.BikeLaneService bikeLanes;
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

    static final Place BARTLETT = new Place("Bartlett", "Metra station", 41.9922222, -88.1838889, "metra:BARTLETT",
            Place.Kind.STATION);
    static final Place UIC = new Place("UIC-Halsted", "CTA 'L' station", 41.875474, -87.649707, "cta:40350",
            Place.Kind.STATION);
    static final Place RIVER_NORTH = new Place("400 N Canal St, Chicago", "Address", 41.8890, -87.6400, null,
            Place.Kind.ADDRESS);
    static final Place HOME = new Place("123 Main St, Elgin", "Address", 42.0370, -88.2810, null,
            Place.Kind.ADDRESS);

    @TempDir
    Path tmp;

    @BeforeEach
    void importSampleFeeds() throws Exception {
        importer.importAll(List.of(feed("metra", "Metra"), feed("cta", "CTA")));
        planner.onSchedulesImported(new com.chicagoland.commuter.gtfs.SchedulesImportedEvent());
        streets.load();
        jdbc.update("DELETE FROM dataset_refresh");
        bikeLanes.refreshIfOld();
    }

    @Test
    void bikeTheWholeWayShowsHowMuchIsOnBikeLanes() {
        var plan = planner.plan(RIVER_NORTH, UIC, LocalDateTime.of(2026, 11, 17, 9, 0));

        var bike = plan.options().stream().filter(o -> o.kind() == TripOption.Kind.BIKE).findFirst().orElseThrow();
        var leg = (Journey.Bike) bike.journey().legs().getFirst();
        assertThat(leg.meters()).isBetween(1_500.0, 4_000.0);
        assertThat(leg.bikeLaneShare()).isBetween(0.05, 0.9);
        assertThat(leg.protectedLaneShare()).isPositive();
        assertThat(bike.notes()).anyMatch(n -> n.contains("6 bikes (2 electric) at Canal St & Kinzie St"));
    }

    @Test
    void divvyToTheBlueLine() {
        var plan = planner.plan(RIVER_NORTH, UIC, LocalDateTime.of(2026, 11, 17, 9, 0));

        var option = plan.options().stream().filter(o -> o.kind() == TripOption.Kind.BIKE_AND_TRAIN)
                .findFirst().orElseThrow();
        assertThat(option.title()).isEqualTo("Divvy to Clinton (Forest Pk-bound)");
        var legs = option.journey().legs();
        assertThat(legs.get(0)).isInstanceOf(Journey.Walk.class);
        var bike = (Journey.Bike) legs.get(1);
        assertThat(bike.fromStop()).isEqualTo("Canal St & Kinzie St");
        assertThat(bike.toStop()).isEqualTo("Clinton St & Van Buren St");
        assertThat(bike.divvy()).contains("12 open docks");
        assertThat(legs.get(2)).isInstanceOf(Journey.Walk.class);
        var ride = (Journey.Ride) legs.get(3);
        assertThat(ride.route().displayName()).isEqualTo("Blue Line");
        assertThat(ride.start()).isEqualTo(9 * 3600 + 30 * 60);
        // Times line up: each step starts when the previous one ends (plus unlocking and docking)
        assertThat(legs.get(1).start()).isEqualTo(legs.get(0).end() + BikeOptions.UNLOCK_SECS);
        assertThat(legs.get(2).start()).isEqualTo(legs.get(1).end() + BikeOptions.DOCK_SECS);
    }

    @Test
    void bartlettToUicOnAWeekday() {
        // Tuesday, November 17, 2026
        var plan = planner.plan(BARTLETT, UIC, LocalDateTime.of(2026, 11, 17, 7, 0));

        var transit = plan.options().stream().filter(o -> o.kind() == TripOption.Kind.TRANSIT).toList();
        assertThat(transit).hasSize(1);
        Journey j = transit.getFirst().journey();
        assertThat(j.leaveAt()).isEqualTo(7 * 3600 + 28 * 60);
        List<String> summary = j.legs().stream().map(l -> switch (l) {
            case Journey.Ride r -> r.route().displayName() + ": " + r.fromStop() + " → " + r.toStop();
            case Journey.Walk w -> "Walk: " + w.fromStop() + " → " + w.toStop();
            case Journey.Drive d -> "Drive: " + d.toStop();
            case Journey.Bike b -> "Bike: " + b.toStop();
        }).toList();
        assertThat(summary).containsExactly(
                "Metra MD-W: Bartlett → Chicago Union Station",
                "Walk: Chicago Union Station → Canal & Jackson, \"Union Station\"",
                "Bus 157: Canal & Jackson, \"Union Station\" → Halsted & Polk",
                "Walk: Halsted & Polk → Destination");
        assertThat(((Journey.Ride) j.legs().get(2)).start()).isEqualTo(8 * 3600 + 21 * 60);
        assertThat(j.transfers()).isEqualTo(1);
    }

    @Test
    void noTrainsOnThanksgiving() {
        var plan = planner.plan(BARTLETT, UIC, LocalDateTime.of(2026, 11, 26, 7, 0));

        assertThat(plan.options()).noneMatch(o -> o.kind() == TripOption.Kind.TRANSIT);
    }

    @Test
    void tooLateForTheLastTrain() {
        var plan = planner.plan(BARTLETT, UIC, LocalDateTime.of(2026, 11, 17, 7, 30));

        assertThat(plan.options()).noneMatch(o -> o.kind() == TripOption.Kind.TRANSIT);
    }

    @Test
    void parkAndRideFromAnAddressInElgin() {
        var plan = planner.plan(HOME, UIC, LocalDateTime.of(2026, 11, 17, 6, 0));

        var parkAndRide = plan.options().stream().filter(o -> o.kind() == TripOption.Kind.PARK_AND_RIDE).toList();
        assertThat(parkAndRide).isNotEmpty();
        Journey j = parkAndRide.getFirst().journey();
        assertThat(j.legs().get(0)).isInstanceOf(Journey.Drive.class);
        assertThat(((Journey.Walk) j.legs().get(1)).fromStop()).isEqualTo("Parking");
        assertThat(j.legs()).anyMatch(l -> l instanceof Journey.Ride r && r.route().displayName().equals("Metra MD-W"));
        assertThat(j.legs()).anyMatch(l -> l instanceof Journey.Ride r && r.route().displayName().equals("Bus 157"));
        // Leave home just in time: drive, park, then the train
        Journey.Drive drive = (Journey.Drive) j.legs().get(0);
        Journey.Ride train = (Journey.Ride) j.legs().get(2);
        assertThat(drive.start() + (drive.end() - drive.start()) + TripPlanner.PARKING_SECS).isEqualTo(train.start());
    }

    @Test
    void comparesWithDrivingTheWholeWayIncludingCityTraffic() {
        var plan = planner.plan(HOME, UIC, LocalDateTime.of(2026, 11, 17, 6, 0));

        var drive = plan.options().stream().filter(o -> o.kind() == TripOption.Kind.DRIVE).findFirst().orElseThrow();
        assertThat(drive.notes()).contains("Includes typical city traffic for this time");
        assertThat(plan.options().getLast().kind()).isEqualTo(TripOption.Kind.DRIVE);
        var leg = (Journey.Drive) drive.journey().legs().getFirst();
        assertThat(leg.meters()).isGreaterThan(40_000);
    }

    @Test
    void noTransitOptionsFromAnAddressFarFromAnyStop() {
        var plan = planner.plan(HOME, UIC, LocalDateTime.of(2026, 11, 17, 6, 0));

        assertThat(plan.options()).noneMatch(o -> o.kind() == TripOption.Kind.TRANSIT);
    }

    private GtfsImporter.FeedFile feed(String id, String name) throws Exception {
        Path folder = Path.of("src/test/resources/gtfs", id);
        Path zip = tmp.resolve(id + ".zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(zip)); Stream<Path> files = Files.list(folder)) {
            for (Path file : files.toList()) {
                out.putNextEntry(new ZipEntry(file.getFileName().toString()));
                Files.copy(file, out);
                out.closeEntry();
            }
        }
        var feed = new GtfsProperties.Feed(id, name, "https://example.test/" + id + ".zip", null, null);
        return new GtfsImporter.FeedFile(feed, zip, GtfsDownloader.sha256(zip), feed.url());
    }

    @Test
    void arriveByLeavesAsLateAsPossible() {
        // Tuesday: be at UIC by 8:45. The 7:28 Metra and the 157 get there at 8:35.
        var plan = planner.plan(BARTLETT, UIC, LocalDateTime.of(2026, 11, 17, 8, 45), true);

        var transit = plan.options().stream().filter(o -> o.kind() == TripOption.Kind.TRANSIT).findFirst().orElseThrow();
        assertThat(transit.journey().leaveAt()).isEqualTo(7 * 3600 + 28 * 60);
        assertThat(transit.journey().arriveAt()).isLessThanOrEqualTo(8 * 3600 + 45 * 60);
    }

    @Test
    void arriveByTooEarlyFindsNoTransit() {
        var plan = planner.plan(BARTLETT, UIC, LocalDateTime.of(2026, 11, 17, 8, 30), true);

        assertThat(plan.options()).noneMatch(o -> o.kind() == TripOption.Kind.TRANSIT);
    }

    @Test
    void arriveByWorksForParkAndRideBikeDivvyAndDriving() {
        int nineFortyFive = 9 * 3600 + 45 * 60;
        var fromElgin = planner.plan(HOME, UIC, LocalDateTime.of(2026, 11, 17, 8, 45), true);
        var parkAndRide = fromElgin.options().stream().filter(o -> o.kind() == TripOption.Kind.PARK_AND_RIDE)
                .findFirst().orElseThrow();
        assertThat(parkAndRide.journey().arriveAt()).isLessThanOrEqualTo(8 * 3600 + 45 * 60);
        // Leave home just in time to drive, park and catch the train
        var drive = (Journey.Drive) parkAndRide.journey().legs().getFirst();
        var train = (Journey.Ride) parkAndRide.journey().legs().get(2);
        assertThat(drive.end() + TripPlanner.PARKING_SECS).isEqualTo(train.start());

        var fromRiverNorth = planner.plan(RIVER_NORTH, UIC, LocalDateTime.of(2026, 11, 17, 9, 45), true);
        var bike = fromRiverNorth.options().stream().filter(o -> o.kind() == TripOption.Kind.BIKE)
                .findFirst().orElseThrow();
        assertThat(bike.journey().arriveAt()).isEqualTo(nineFortyFive);   // bike so you get there right at 9:45
        var divvy = fromRiverNorth.options().stream().filter(o -> o.kind() == TripOption.Kind.BIKE_AND_TRAIN)
                .findFirst().orElseThrow();
        assertThat(divvy.journey().arriveAt()).isLessThanOrEqualTo(nineFortyFive);
        var driveAll = fromElgin.options().stream().filter(o -> o.kind() == TripOption.Kind.DRIVE)
                .findFirst().orElseThrow();
        assertThat(driveAll.journey().arriveAt()).isEqualTo(8 * 3600 + 45 * 60);
    }
}
