package com.chicagoland.commuter.ui;

import com.chicagoland.commuter.places.Place;
import com.chicagoland.commuter.places.PlaceSearchService;
import com.chicagoland.commuter.routing.TripOption;
import com.chicagoland.commuter.routing.TripPlanner;
import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.ClientCallable;
import com.vaadin.flow.component.DetachEvent;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.datetimepicker.DateTimePicker;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H1;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.data.provider.CallbackDataProvider;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.shared.Registration;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Home screen: pick a start, a destination and a time, and compare the ways to get there. */
@Route("")
@PageTitle("Chicagoland Commuter")
public class PlanTripView extends VerticalLayout {

    private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");

    private final TripPlanner planner;
    private final ComboBox<Place> from;
    private final ComboBox<Place> to;
    private final DateTimePicker leaveAt = new DateTimePicker("Leave at");
    private final Button useNow = new Button("Use current time");
    private final Button useLocation = new Button("Use my location");
    private final Div chips = new Div();
    private final Div notices = new Div();
    private final Div results = new Div();
    /** True until the person picks a time themselves; while true, "Leave at" follows the clock. */
    private boolean followNow = true;
    private Registration pollRegistration;
    private List<TripOption> lastOptions = List.of();
    private TripOption.Kind filter;

    public PlanTripView(PlaceSearchService places, TripPlanner planner) {
        this.planner = planner;
        addClassName("screen");
        setPadding(false);
        setSpacing(false);
        setDefaultHorizontalComponentAlignment(FlexComponent.Alignment.STRETCH);

        var title = new H1("Chicagoland Commuter");
        title.addClassName("title");
        var subtitle = new Paragraph("Compare Metra, CTA, Pace, biking and driving.");
        subtitle.addClassName("muted");
        subtitle.getStyle().set("margin", "0");
        var header = new Div(title, subtitle);
        header.addClassName("header");

        from = placePicker("From", "Address or station, e.g. Bartlett", places);
        to = placePicker("To", "Address or station, e.g. UIC-Halsted", places);

        useLocation.addClassName("link-btn");
        useLocation.addClickListener(e -> requestLocation());

        leaveAt.addClassName("field");
        leaveAt.setStep(Duration.ofMinutes(1));
        setLeaveAtToNow();
        leaveAt.addValueChangeListener(e -> {
            if (e.isFromClient()) {
                followNow = false;   // planning ahead: stop following the clock
                useNow.setVisible(true);
            }
        });
        useNow.addClassName("link-btn");
        useNow.setVisible(false);
        useNow.addClickListener(e -> {
            followNow = true;
            useNow.setVisible(false);
            setLeaveAtToNow();
        });

        chips.addClassName("chips");
        notices.addClassName("notices");
        results.addClassName("results");

        var plan = new Button("Plan trip", e -> plan());
        plan.addClassName("btn-primary");
        plan.setDisableOnClick(true);
        plan.addClickListener(e -> plan.setEnabled(true));

        add(header, from, useLocation, to, leaveAt, useNow, plan, notices, chips, results);
    }

    private void plan() {
        results.removeAll();
        notices.removeAll();
        chips.removeAll();
        if (followNow) {
            setLeaveAtToNow();
        }
        if (from.isEmpty() || to.isEmpty()) {
            results.add(message("Choose a start and a destination."));
            return;
        }
        if (leaveAt.isEmpty()) {
            results.add(message("Choose a date and time to leave."));
            return;
        }
        var plan = planner.plan(from.getValue(), to.getValue(), leaveAt.getValue());
        plan.notices().forEach(n -> notices.add(message(n)));
        if (plan.options().isEmpty()) {
            results.add(message(plan.message()));
        }
        lastOptions = plan.options();
        filter = null;
        showChips();
        showResults();
    }

    /** "All · Transit · Park & ride · Bike · Drive", only for kinds that have an option. */
    private void showChips() {
        chips.removeAll();
        Set<TripOption.Kind> kinds = new LinkedHashSet<>();
        lastOptions.forEach(o -> kinds.add(o.kind()));
        if (kinds.size() < 2) {
            return;
        }
        chips.add(chip("All", null));
        for (TripOption.Kind kind : TripOption.Kind.values()) {
            if (kinds.contains(kind)) {
                chips.add(chip(kind.label, kind));
            }
        }
    }

    private Button chip(String label, TripOption.Kind kind) {
        var chip = new Button(label, e -> {
            filter = kind;
            showChips();
            showResults();
        });
        chip.addClassName("chip-btn");
        if (filter == kind) {
            chip.addClassName("on");
        }
        return chip;
    }

    private void showResults() {
        results.removeAll();
        List<TripOption> shown = new ArrayList<>();
        for (TripOption o : lastOptions) {
            if (filter == null || o.kind() == filter) {
                shown.add(o);
            }
        }
        boolean first = true;
        for (TripOption o : shown) {
            boolean best = first && o.kind() != TripOption.Kind.DRIVE;
            results.add(new JourneyCard(o, best));
            first = false;
        }
    }

    /** Asks the browser for the phone's location; the answer comes back to locationFound/locationFailed. */
    private void requestLocation() {
        useLocation.setText("Finding you…");
        getElement().executeJs("""
                const view = $0;
                if (!navigator.geolocation) { view.$server.locationFailed('This browser cannot share its location.'); return; }
                navigator.geolocation.getCurrentPosition(
                  p => view.$server.locationFound(p.coords.latitude, p.coords.longitude),
                  e => view.$server.locationFailed(e.message),
                  { enableHighAccuracy: true, timeout: 15000, maximumAge: 60000 });
                """, getElement());
    }

    @ClientCallable
    private void locationFound(double lat, double lon) {
        useLocation.setText("Use my location");
        from.setValue(Place.currentLocation(lat, lon));
    }

    @ClientCallable
    private void locationFailed(String reason) {
        useLocation.setText("Use my location");
        notices.removeAll();
        notices.add(message("Couldn't get your location: " + reason));
    }

    @Override
    protected void onAttach(AttachEvent event) {
        // Check back every 15 seconds to keep "Leave at" on the current time
        event.getUI().setPollInterval(15_000);
        pollRegistration = event.getUI().addPollListener(e -> {
            if (followNow) {
                setLeaveAtToNow();
            }
        });
    }

    @Override
    protected void onDetach(DetachEvent event) {
        if (pollRegistration != null) {
            pollRegistration.remove();
            pollRegistration = null;
        }
        event.getUI().setPollInterval(-1);
    }

    private void setLeaveAtToNow() {
        var now = LocalDateTime.now(CHICAGO).withSecond(0).withNano(0);
        if (!now.equals(leaveAt.getValue())) {
            leaveAt.setValue(now);
        }
    }

    private static ComboBox<Place> placePicker(String label, String placeholder, PlaceSearchService places) {
        var box = new ComboBox<Place>(label);
        box.addClassName("field");
        box.setPlaceholder(placeholder);
        box.setItemLabelGenerator(Place::display);
        // Loads matches as you type, a page at a time
        box.setItems((CallbackDataProvider.FetchCallback<Place, String>) query ->
                places.search(query.getFilter().orElse(""), query.getOffset(), query.getLimit()).stream());
        return box;
    }

    private static Paragraph message(String text) {
        var p = new Paragraph(text);
        p.addClassName("message");
        return p;
    }
}
