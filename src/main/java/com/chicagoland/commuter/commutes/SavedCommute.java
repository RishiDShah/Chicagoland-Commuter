package com.chicagoland.commuter.commutes;

import com.chicagoland.commuter.places.Place;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

/**
 * A saved trip, with an optional reminder of when to leave.
 *
 * @param alertDays      days the reminder is sent
 * @param usualDeparture roughly when you leave ("I usually leave around 7:00")
 * @param notifyMinutes  send the reminder this many minutes before you need to leave
 */
public record SavedCommute(Long id, UUID deviceId, String name, Place from, Place to, boolean alertEnabled,
                           Set<DayOfWeek> alertDays, LocalTime usualDeparture, int notifyMinutes,
                           LocalDate lastNotifiedOn) {

    public static final Set<DayOfWeek> WEEKDAYS = EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY);

    /** Days as a bit mask: bit 0 = Monday ... bit 6 = Sunday. */
    static int toMask(Set<DayOfWeek> days) {
        int mask = 0;
        for (DayOfWeek d : days) {
            mask |= 1 << (d.getValue() - 1);
        }
        return mask;
    }

    static Set<DayOfWeek> fromMask(int mask) {
        Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        for (DayOfWeek d : DayOfWeek.values()) {
            if ((mask & 1 << (d.getValue() - 1)) != 0) {
                days.add(d);
            }
        }
        return days;
    }
}
