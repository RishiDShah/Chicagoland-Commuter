package com.chicagoland.commuter.commutes;

import com.chicagoland.commuter.routing.Journey;
import com.chicagoland.commuter.routing.TripOption;
import com.chicagoland.commuter.routing.TripPlanner;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Sends "time to leave" notifications. Every minute it looks at saved commutes with reminders on.
 * Around the usual departure time it plans the trip with the latest data (live delays, traffic) and,
 * once it's within the reminder window before the best option's leave time, sends one notification.
 */
@Service
public class LeaveAlertService {

    private static final Logger log = LoggerFactory.getLogger(LeaveAlertService.class);
    private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.US);
    /** Start checking this long before the usual departure, and stop this long after. */
    static final Duration WINDOW_BEFORE = Duration.ofMinutes(60);
    static final Duration WINDOW_AFTER = Duration.ofMinutes(45);
    /** Consider trips leaving from this long before the usual departure. */
    static final Duration EARLIEST_OPTION = Duration.ofMinutes(15);

    /** A notification that's due. */
    public record Alert(SavedCommute commute, String title, String body) {
    }

    private final SavedCommuteRepository commutes;
    private final TripPlanner planner;
    private final PushService push;
    private final Clock clock;

    public LeaveAlertService(SavedCommuteRepository commutes, TripPlanner planner, PushService push, Clock clock) {
        this.commutes = commutes;
        this.planner = planner;
        this.push = push;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void sendDueAlerts() {
        LocalDateTime now = LocalDateTime.now(clock.withZone(CHICAGO));
        for (Alert alert : alertsDue(now)) {
            int sent = push.send(alert.commute().deviceId(), alert.title(), alert.body(),
                    "/?commute=" + alert.commute().id());
            if (sent > 0) {
                commutes.markNotified(alert.commute().id(), now.toLocalDate());
            }
        }
    }

    /** The notifications that should go out at {@code now}. */
    public List<Alert> alertsDue(LocalDateTime now) {
        List<Alert> due = new ArrayList<>();
        for (SavedCommute c : commutes.withAlerts()) {
            if (!c.alertDays().contains(now.getDayOfWeek()) || now.toLocalDate().equals(c.lastNotifiedOn())) {
                continue;
            }
            LocalDateTime usual = now.toLocalDate().atTime(c.usualDeparture());
            if (now.isBefore(usual.minus(WINDOW_BEFORE)) || now.isAfter(usual.plus(WINDOW_AFTER))) {
                continue;
            }
            try {
                LocalDateTime from = usual.minus(EARLIEST_OPTION);
                if (now.isAfter(from)) {
                    from = now;
                }
                bestOption(c, from).ifPresent(option -> {
                    LocalDateTime leaveAt = now.toLocalDate().atStartOfDay().plusSeconds(option.journey().leaveAt());
                    if (!now.isBefore(leaveAt.minusMinutes(c.notifyMinutes()))) {
                        due.add(new Alert(c, "Leave by " + leaveAt.format(CLOCK) + " · " + c.name(), describe(option)));
                    }
                });
            } catch (RuntimeException e) {
                log.warn("Could not plan saved commute {}", c.id(), e);
            }
        }
        return due;
    }

    /** The best trip that isn't driving the whole way (that's only shown for comparison). */
    private Optional<TripOption> bestOption(SavedCommute c, LocalDateTime from) {
        return planner.plan(c.from(), c.to(), from).options().stream()
                .filter(o -> o.kind() != TripOption.Kind.DRIVE)
                .findFirst();
    }

    /** e.g. "7:28 AM Metra MD-W from Bartlett · arrive 8:34 AM". */
    static String describe(TripOption option) {
        Journey j = option.journey();
        String first = j.legs().stream().filter(l -> l instanceof Journey.Ride).findFirst()
                .map(l -> {
                    var r = (Journey.Ride) l;
                    return clock(r.start()) + " " + r.route().displayName() + " from " + r.fromStop()
                            + (r.liveNote() != null ? " (" + r.liveNote().replace("Live: ", "") + ")" : "");
                })
                .orElse(option.title());
        return first + " · arrive " + clock(j.arriveAt());
    }

    private static String clock(int secs) {
        return LocalTime.ofSecondOfDay(Math.floorMod(secs, 86_400)).format(CLOCK);
    }
}
