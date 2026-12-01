package com.chicagoland.commuter.commutes;

import static org.assertj.core.api.Assertions.assertThat;

import com.chicagoland.commuter.SampleFeeds;
import com.chicagoland.commuter.TestcontainersConfiguration;
import com.chicagoland.commuter.gtfs.GtfsImporter;
import com.chicagoland.commuter.gtfs.SchedulesImportedEvent;
import com.chicagoland.commuter.places.Place;
import com.chicagoland.commuter.routing.TripPlanner;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.EnumSet;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/** Saving trips and working out when to send "time to leave" reminders, on the sample schedules. */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class SavedCommutesTest {

    static final Place BARTLETT = new Place("Bartlett", "Metra station", 41.9922222, -88.1838889, "metra:BARTLETT",
            Place.Kind.STATION);
    static final Place UIC = new Place("UIC-Halsted", "CTA 'L' station", 41.875474, -87.649707, "cta:40350",
            Place.Kind.STATION);
    /** Tuesday */
    static final LocalDate DAY = LocalDate.of(2026, 11, 17);

    @Autowired
    SavedCommuteRepository commutes;
    @Autowired
    LeaveAlertService alerts;
    @Autowired
    PushService push;
    @Autowired
    GtfsImporter importer;
    @Autowired
    TripPlanner planner;
    @Autowired
    JdbcTemplate jdbc;

    @TempDir
    Path tmp;

    UUID device;

    @BeforeEach
    void setUp() throws Exception {
        SampleFeeds.importAll(importer, tmp);
        planner.onSchedulesImported(new SchedulesImportedEvent());
        jdbc.update("DELETE FROM device");
        device = UUID.randomUUID();
    }

    long saveWithReminder(EnumSet<DayOfWeek> days) {
        return commutes.save(new SavedCommute(null, device, "Bartlett → UIC", BARTLETT, UIC, true, days,
                LocalTime.of(7, 15), 10, null));
    }

    void allowNotifications() {
        push.subscribe(device, new PushService.Subscription("https://push.example.test/abc", "key", "auth"));
    }

    @Test
    void savesAndListsTripsPerDevice() {
        long id = saveWithReminder(EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.FRIDAY));

        var saved = commutes.forDevice(device);
        assertThat(saved).hasSize(1);
        var c = saved.getFirst();
        assertThat(c.id()).isEqualTo(id);
        assertThat(c.from()).isEqualTo(BARTLETT);
        assertThat(c.to()).isEqualTo(UIC);
        assertThat(c.alertDays()).containsExactly(DayOfWeek.MONDAY, DayOfWeek.FRIDAY);
        assertThat(commutes.forDevice(UUID.randomUUID())).isEmpty();
        assertThat(commutes.find(id, UUID.randomUUID())).isEmpty();   // another phone can't open it

        commutes.delete(id, device);
        assertThat(commutes.forDevice(device)).isEmpty();
    }

    @Test
    void remindsTenMinutesBeforeTheBestTrainLeaves() {
        saveWithReminder(EnumSet.copyOf(SavedCommute.WEEKDAYS));
        allowNotifications();

        // The 7:28 train from Bartlett is the best option, so the reminder is due from 7:18
        assertThat(alerts.alertsDue(DAY.atTime(7, 5))).isEmpty();
        var due = alerts.alertsDue(DAY.atTime(7, 18));
        assertThat(due).hasSize(1);
        assertThat(due.getFirst().title()).isEqualTo("Leave by 7:28 AM · Bartlett → UIC");
        assertThat(due.getFirst().body()).isEqualTo("7:28 AM Metra MD-W from Bartlett · arrive 8:35 AM");
    }

    @Test
    void sendsOnlyOncePerDay() {
        long id = saveWithReminder(EnumSet.copyOf(SavedCommute.WEEKDAYS));
        allowNotifications();
        commutes.markNotified(id, DAY);

        assertThat(alerts.alertsDue(DAY.atTime(7, 20))).isEmpty();
        assertThat(alerts.alertsDue(DAY.plusDays(1).atTime(6, 0))).isEmpty();   // too early on Wednesday
    }

    @Test
    void noReminderOnOtherDaysOrWithoutNotificationsAllowed() {
        saveWithReminder(EnumSet.of(DayOfWeek.MONDAY));
        allowNotifications();
        assertThat(alerts.alertsDue(DAY.atTime(7, 20))).isEmpty();   // DAY is a Tuesday

        jdbc.update("DELETE FROM push_subscription");
        jdbc.update("UPDATE saved_commute SET alert_days = 127");
        assertThat(alerts.alertsDue(DAY.atTime(7, 20))).isEmpty();
    }

    @Test
    void signingKeysSurviveARestart() {
        String first = push.publicKey();
        var restarted = new PushService(jdbc, "mailto:alerts@example.com");
        assertThat(restarted.publicKey()).isEqualTo(first);
    }

    @Test
    void editingCanTurnTheReminderOffAndChangeIt() {
        long id = saveWithReminder(EnumSet.copyOf(SavedCommute.WEEKDAYS));
        allowNotifications();
        var saved = commutes.find(id, device).orElseThrow();

        commutes.update(new SavedCommute(id, device, "Morning commute", BARTLETT, UIC, false, saved.alertDays(),
                saved.usualDeparture(), saved.notifyMinutes(), null));

        var off = commutes.find(id, device).orElseThrow();
        assertThat(off.name()).isEqualTo("Morning commute");
        assertThat(off.alertEnabled()).isFalse();
        assertThat(alerts.alertsDue(DAY.atTime(7, 20))).isEmpty();

        commutes.update(new SavedCommute(id, device, "Morning commute", BARTLETT, UIC, true,
                EnumSet.of(DayOfWeek.TUESDAY), LocalTime.of(7, 15), 15, null));
        var on = commutes.find(id, device).orElseThrow();
        assertThat(on.alertDays()).containsExactly(DayOfWeek.TUESDAY);
        assertThat(on.notifyMinutes()).isEqualTo(15);
        // 15 minutes before the 7:28 train
        assertThat(alerts.alertsDue(DAY.atTime(7, 13))).hasSize(1);
    }

    @Test
    void anotherPhoneCannotEditSomeoneElsesTrip() {
        long id = saveWithReminder(EnumSet.copyOf(SavedCommute.WEEKDAYS));

        commutes.update(new SavedCommute(id, UUID.randomUUID(), "Hijacked", BARTLETT, UIC, false,
                SavedCommute.WEEKDAYS, LocalTime.of(7, 0), 10, null));

        assertThat(commutes.find(id, device).orElseThrow().name()).isEqualTo("Bartlett → UIC");
    }
}
