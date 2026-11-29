package com.chicagoland.commuter.ui;

import com.chicagoland.commuter.routing.Journey;
import com.chicagoland.commuter.routing.TripOption;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** One trip option: how you travel, leave and arrive times, then each step. */
class JourneyCard extends Div {

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("h:mm a", Locale.US);

    JourneyCard(TripOption option, boolean best) {
        addClassName("journey");
        Journey journey = option.journey();

        var kind = new Span(option.kind().label);
        kind.addClassNames("tag", "tag-kind");
        var titleRow = new Div(kind);
        titleRow.addClassName("journey-kind");
        if (best) {
            var tag = new Span("Best");
            tag.addClassNames("tag", "tag-best");
            titleRow.add(tag);
        }

        var times = new Div(clock(journey.leaveAt()) + " → " + clock(journey.arriveAt()));
        times.addClassName("journey-times");
        var meta = new Div(summary(option));
        meta.addClassName("muted");
        var head = new Div(titleRow, times, meta);
        head.addClassName("journey-head-stack");

        var legs = new Div();
        legs.addClassName("legs");
        for (Journey.Leg leg : journey.legs()) {
            legs.add(switch (leg) {
                case Journey.Ride ride -> rideRow(ride);
                case Journey.Walk walk -> walkRow(walk);
                case Journey.Drive drive -> driveRow(drive);
                case Journey.Bike bike -> bikeRow(bike);
            });
        }
        add(head, legs);

        if (option.busChoice() != null) {
            add(busChoice(option.busChoice()));
        }

        if (!option.notes().isEmpty()) {
            var notes = new Div();
            notes.addClassName("notes");
            option.notes().forEach(n -> notes.add(new Div(n)));
            add(notes);
        }
    }

    private static String summary(TripOption option) {
        Journey j = option.journey();
        String duration = duration(j.durationSecs());
        if (option.kind() == TripOption.Kind.DRIVE || option.kind() == TripOption.Kind.BIKE) {
            return duration;
        }
        int transfers = j.transfers();
        return duration + " · "
                + (transfers == 0 ? "no transfers" : transfers == 1 ? "1 transfer" : transfers + " transfers");
    }

    private static Div rideRow(Journey.Ride ride) {
        String color = ride.route().color() == null || ride.route().color().isBlank()
                ? "565A5C" : ride.route().color();

        var line = new Span(ride.route().displayName());
        line.addClassName("line-tag");
        line.getStyle().set("background", "#" + color).set("color", textColorFor(color));
        var toward = new Span("toward " + ride.toward());
        toward.addClassName("toward");
        var head = new Div(line, toward);
        head.addClassName("ride-head");

        var count = new Span(" · " + ride.stopsTraveled() + (ride.stopsTraveled() == 1 ? " stop" : " stops"));
        count.addClassName("count");
        var body = new Div(stopRow(ride.start(), new Span(ride.fromStop())),
                stopRow(ride.end(), new Span(new Span(ride.toStop()), count)));
        body.addClassName("ride-body");
        body.getStyle().set("--line-color", "#" + color);

        var row = new Div(head, body);
        row.addClassName("ride");
        if (ride.liveNote() != null) {
            var live = new Div(ride.liveNote());
            live.addClassName("live-note");
            row.add(live);
        }
        return row;
    }

    /** "Bus choice at Clinton & Jackson (live)": each route with when it leaves and arrives. */
    private static Div busChoice(TripOption.BusChoice choice) {
        var box = new Div();
        box.addClassName("bus-choice");
        var title = new Div("Bus choice at " + choice.atStop() + (choice.live() ? " · live" : " · scheduled"));
        title.addClassName("bus-choice-title");
        box.add(title);
        for (TripOption.Bus bus : choice.buses()) {
            String color = bus.route().color() == null || bus.route().color().isBlank() ? "565A5C" : bus.route().color();
            var tag = new Span(bus.route().displayName());
            tag.addClassName("line-tag");
            tag.getStyle().set("background", "#" + color).set("color", textColorFor(color));
            var times = new Span(clock(bus.departs()) + " → arrive " + clock(bus.arrives()));
            var row = new Div(tag, times);
            row.addClassName("bus-choice-row");
            box.add(row);
        }
        return box;
    }

    private static Div stopRow(int time, Span stop) {
        var t = new Span(clock(time));
        t.addClassName("time");
        var row = new Div(t, stop);
        row.addClassName("stop-row");
        return row;
    }

    private static Div walkRow(Journey.Walk walk) {
        String text;
        if ("Parking".equals(walk.fromStop())) {
            text = "Park and walk to the platform · " + walk.minutes() + " min";
        } else if ("Destination".equals(walk.toStop())) {
            text = "Walk " + walk.minutes() + " min to your destination";
        } else {
            text = "Walk " + walk.minutes() + " min to " + walk.toStop();
        }
        var row = new Div(text);
        row.addClassName("walk");
        return row;
    }

    private static Div driveRow(Journey.Drive drive) {
        String distance = drive.meters() > 0 ? " · " + miles(drive.meters()) : "";
        var row = new Div(new Span(clock(drive.start()) + "  Drive " + drive.minutes() + " min to " + drive.toStop()
                + distance));
        row.addClassNames("step", "step-drive");
        return row;
    }

    private static Div bikeRow(Journey.Bike bike) {
        var row = new Div();
        row.addClassNames("step", "step-bike");
        String what = bike.divvy() != null ? "Divvy" : "Bike";
        row.add(new Div(clock(bike.start()) + "  " + what + " " + bike.minutes() + " min to " + bike.toStop()
                + " · " + miles(bike.meters())));
        if (bike.bikeLaneShare() != null) {
            var lanes = new Div(percent(bike.bikeLaneShare()) + " on bike lanes"
                    + (bike.protectedLaneShare() != null && bike.protectedLaneShare() > 0
                    ? " (" + percent(bike.protectedLaneShare()) + " protected or off-street)" : ""));
            lanes.addClassName("step-detail");
            row.add(lanes);
        }
        if (bike.divvy() != null) {
            var divvy = new Div(bike.divvy());
            divvy.addClassName("step-detail");
            row.add(divvy);
        }
        return row;
    }

    /** Seconds after midnight → "7:28 AM" (trips after midnight wrap around). */
    static String clock(int secs) {
        return LocalTime.ofSecondOfDay(Math.floorMod(secs, 86_400)).format(CLOCK);
    }

    static String duration(int secs) {
        int minutes = (int) Math.round(secs / 60.0);
        return minutes < 60 ? minutes + " min" : minutes / 60 + " h " + minutes % 60 + " min";
    }

    private static String miles(double meters) {
        double mi = meters / 1609.344;
        return mi < 10 ? String.format(Locale.US, "%.1f mi", mi) : Math.round(mi) + " mi";
    }

    private static String percent(double share) {
        return Math.round(share * 100) + "%";
    }

    /** Black or white text, whichever reads better on the line's color. */
    private static String textColorFor(String hex) {
        int rgb = Integer.parseInt(hex, 16);
        double luminance = (0.299 * (rgb >> 16 & 255) + 0.587 * (rgb >> 8 & 255) + 0.114 * (rgb & 255)) / 255;
        return luminance > 0.6 ? "#000" : "#fff";
    }
}
