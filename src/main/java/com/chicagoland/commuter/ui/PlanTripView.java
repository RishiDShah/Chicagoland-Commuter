package com.chicagoland.commuter.ui;

import com.chicagoland.commuter.commutes.DeviceIdentity;
import com.chicagoland.commuter.commutes.PushService;
import com.chicagoland.commuter.commutes.SavedCommute;
import com.chicagoland.commuter.commutes.SavedCommuteRepository;
import com.chicagoland.commuter.places.Place;
import com.chicagoland.commuter.places.PlaceSearchService;
import com.chicagoland.commuter.routing.TripOption;
import com.chicagoland.commuter.routing.TripPlanner;
import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.ClientCallable;
import com.vaadin.flow.component.DetachEvent;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.datepicker.DatePicker;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.data.renderer.LitRenderer;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H1;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.data.provider.CallbackDataProvider;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.shared.Registration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** Home screen: pick a start, a destination and a time, and compare the ways to get there. */
@Route("")
@PageTitle("Chicagoland Commuter")
public class PlanTripView extends VerticalLayout implements BeforeEnterObserver {

    private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");

    private final TripPlanner planner;
    private final SavedCommuteRepository savedCommutes;
    private final PushService push;
    private final UUID deviceId = DeviceIdentity.current();
    private final Div saved = new Div();
    private final Button saveTrip = new Button("Save this trip");
    private final ComboBox<Place> from;
    private final ComboBox<Place> to;
    private final DatePicker leaveDate = new DatePicker();
    private final TimeField leaveTime = new TimeField();
    private final Button leaveMode = new Button("Leave at");
    private final Button arriveMode = new Button("Arrive by");
    private final Paragraph leaveBy = new Paragraph();
    /** Plan to be there by the chosen time instead of leaving at it. */
    private boolean arriveBy;
    private final Button useNow = new Button("Use current time");
    private final Button useLocation = new Button("Use my location");
    private final Div chips = new Div();
    private final Div notices = new Div();
    private final Div results = new Div();
    /** True until the person picks a time themselves; while true, "Leave at" follows the clock. */
    private boolean followNow = true;
    /** Where the phone is, if it has already allowed location; used to rank search results by distance. */
    private Place here;
    private Registration pollRegistration;
    private List<TripOption> lastOptions = List.of();
    private TripOption.Kind filter;

    public PlanTripView(PlaceSearchService places, TripPlanner planner, SavedCommuteRepository savedCommutes,
                        PushService push) {
        this.planner = planner;
        this.savedCommutes = savedCommutes;
        this.push = push;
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

        // Results are measured from where you are (From box), or from the trip's start (To box)
        from = placePicker("From", "Search a place or address", places, () -> here);
        to = placePicker("To", "Search a place or address, e.g. UIC", places,
                () -> this.from.isEmpty() ? here : this.from.getValue());

        useLocation.addClassName("link-btn");
        useLocation.addClickListener(e -> requestLocation());

        leaveDate.addClassName("field");
        leaveDate.getElement().setAttribute("aria-label", "Date");
        leaveTime.addClassName("time-field");
        setLeaveAtToNow();
        leaveDate.addValueChangeListener(e -> pickedByHand(e.isFromClient()));
        leaveTime.addValueChangeListener(e -> pickedByHand(e.isFromClient()));
        // "Leave at" or "Arrive by": a two-way switch above the date and time
        leaveMode.addClassNames("mode-btn", "on");
        arriveMode.addClassName("mode-btn");
        leaveMode.getElement().setAttribute("aria-pressed", "true");
        arriveMode.getElement().setAttribute("aria-pressed", "false");
        leaveMode.addClickListener(e -> setArriveBy(false));
        arriveMode.addClickListener(e -> setArriveBy(true));
        var mode = new Div(leaveMode, arriveMode);
        mode.addClassName("mode-switch");
        mode.getElement().setAttribute("role", "group");
        mode.getElement().setAttribute("aria-label", "Leave at or arrive by");
        var leaveRow = new Div(leaveDate, leaveTime);
        leaveRow.addClassName("leave-row");
        var leaveAt = new Div(mode, leaveRow);
        leaveAt.addClassName("leave-at");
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

        saved.addClassName("saved");
        showSaved();

        saveTrip.addClassName("btn-secondary");
        saveTrip.setVisible(false);
        saveTrip.addClickListener(e -> openSaveDialog());

        leaveBy.addClassName("leave-by");
        leaveBy.setVisible(false);

        add(header, saved, from, useLocation, to, leaveAt, useNow, plan, notices, leaveBy, chips, results, saveTrip);
    }

    /** Opening "/?commute=12" (e.g. from a notification) fills in that saved trip and plans it. */
    @Override
    public void beforeEnter(BeforeEnterEvent event) {
        var ids = event.getLocation().getQueryParameters().getParameters().get("commute");
        if (ids == null || ids.isEmpty()) {
            return;
        }
        try {
            savedCommutes.find(Long.parseLong(ids.getFirst()), deviceId).ifPresent(this::open);
        } catch (NumberFormatException ignored) {
            // not a saved trip id; just show the empty screen
        }
    }

    /**
     * Saved trips as chips at the top: tap the name to plan it, the ring to turn its reminder on (filled) or
     * off (empty), and Edit to change or delete it. Long names are shortened so the buttons always fit.
     */
    private void showSaved() {
        saved.removeAll();
        for (SavedCommute c : savedCommutes.forDevice(deviceId)) {
            var open = new Button(c.name(), e -> open(c));
            open.addClassNames("chip-btn", "chip-name");
            open.getElement().setAttribute("title", c.name());

            var ring = new Span();
            ring.addClassName("reminder-ring");
            var toggle = new Button(ring, e -> toggleReminder(c));
            toggle.addClassName("chip-ring");
            if (c.alertEnabled()) {
                toggle.addClassName("on");
            }
            toggle.getElement().setAttribute("aria-label",
                    (c.alertEnabled() ? "Turn off the reminder for " : "Turn on a reminder for ") + c.name());
            toggle.getElement().setAttribute("aria-pressed", String.valueOf(c.alertEnabled()));

            var edit = new Button("Edit", e -> editSaved(c));
            edit.addClassName("chip-edit");
            edit.getElement().setAttribute("aria-label", "Edit or delete " + c.name());

            var chip = new Div(open, toggle, edit);
            chip.addClassName("saved-chip");
            saved.add(chip);
        }
    }

    /** The ring turns the reminder on or off; a trip that never had one set up opens Edit instead. */
    private void toggleReminder(SavedCommute c) {
        if (!c.alertEnabled() && c.usualDeparture() == null) {
            editSaved(c);
            return;
        }
        savedCommutes.update(new SavedCommute(c.id(), c.deviceId(), c.name(), c.from(), c.to(), !c.alertEnabled(),
                c.alertDays(), c.usualDeparture(), c.notifyMinutes(), c.lastNotifiedOn()));
        showSaved();
    }

    private void editSaved(SavedCommute c) {
        new SaveCommuteDialog(c, push, deviceId, changed -> {
            savedCommutes.update(changed);
            showSaved();
        }, () -> {
            savedCommutes.delete(c.id(), deviceId);
            showSaved();
        }).open();
    }

    private void open(SavedCommute c) {
        from.setValue(c.from());
        to.setValue(c.to());
        followNow = true;
        useNow.setVisible(false);
        plan();
    }

    private void openSaveDialog() {
        if (from.isEmpty() || to.isEmpty()) {
            return;
        }
        LocalTime usual = leaveTime.isEmpty() ? LocalTime.of(7, 0) : leaveTime.getValue();
        if (arriveBy) {
            // Reminders work from when you leave, so use the best option's departure
            usual = lastOptions.stream().filter(o -> o.kind() != TripOption.Kind.DRIVE).findFirst()
                    .map(o -> LocalTime.ofSecondOfDay(Math.floorMod(o.journey().leaveAt(), 86_400))).orElse(usual);
        }
        new SaveCommuteDialog(from.getValue(), to.getValue(), usual, push, deviceId, commute -> {
            savedCommutes.save(commute);
            showSaved();
        }).open();
    }

    private void plan() {
        saveTrip.setVisible(false);
        leaveBy.setVisible(false);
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
        if (leaveDate.isEmpty() || leaveTime.isEmpty()) {
            results.add(message(arriveBy ? "Choose when you need to be there." : "Choose a date and time to leave."));
            return;
        }
        var plan = planner.plan(from.getValue(), to.getValue(),
                LocalDateTime.of(leaveDate.getValue(), leaveTime.getValue()), arriveBy);
        plan.notices().forEach(n -> notices.add(message(n)));
        if (plan.options().isEmpty()) {
            results.add(message(plan.message()));
        }
        lastOptions = plan.options();
        saveTrip.setVisible(!lastOptions.isEmpty());
        // Arriving by a time, say up front when to leave for the best option
        leaveBy.setVisible(false);
        if (arriveBy) {
            lastOptions.stream().filter(o -> o.kind() != TripOption.Kind.DRIVE).findFirst().ifPresent(o -> {
                leaveBy.setText("Leave by " + JourneyCard.clock(o.journey().leaveAt()) + " to arrive by "
                        + JourneyCard.clock(leaveTime.getValue().toSecondOfDay()) + ".");
                leaveBy.setVisible(true);
            });
        }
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
        here = Place.currentLocation(lat, lon);
        from.setValue(here);
    }

    /** Location from a phone that had already allowed it, read without asking again. */
    @ClientCallable
    private void quietLocation(double lat, double lon) {
        here = Place.currentLocation(lat, lon);
    }

    @ClientCallable
    private void locationFailed(String reason) {
        useLocation.setText("Use my location");
        notices.removeAll();
        notices.add(message("Couldn't get your location: " + reason));
    }

    @Override
    protected void onAttach(AttachEvent event) {
        // If location was allowed before, read it (no prompt) so "Chipotle" finds the one nearest you
        getElement().executeJs("""
                const view = $0;
                if (navigator.permissions && navigator.geolocation) {
                  navigator.permissions.query({ name: 'geolocation' }).then(status => {
                    if (status.state === 'granted') {
                      navigator.geolocation.getCurrentPosition(
                        p => view.$server.quietLocation(p.coords.latitude, p.coords.longitude),
                        () => {}, { maximumAge: 300000, timeout: 10000 });
                    }
                  }).catch(() => {});
                }
                """, getElement());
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
        if (!now.toLocalDate().equals(leaveDate.getValue())) {
            leaveDate.setValue(now.toLocalDate());
        }
        if (!now.toLocalTime().equals(leaveTime.getValue())) {
            leaveTime.setValue(now.toLocalTime());
        }
    }

    /**
     * Switches between "Leave at" and "Arrive by". Arriving by a time starts an hour from now (rounded up to the
     * next quarter hour) and doesn't follow the clock; going back to "Leave at" follows the clock again.
     */
    private void setArriveBy(boolean value) {
        if (arriveBy == value) {
            return;
        }
        arriveBy = value;
        leaveMode.setClassName("on", !value);
        arriveMode.setClassName("on", value);
        leaveMode.getElement().setAttribute("aria-pressed", String.valueOf(!value));
        arriveMode.getElement().setAttribute("aria-pressed", String.valueOf(value));
        if (value) {
            followNow = false;
            useNow.setVisible(false);
            LocalDateTime inAnHour = LocalDateTime.now(CHICAGO).plusHours(1).withSecond(0).withNano(0);
            int roundUp = (15 - inAnHour.getMinute() % 15) % 15;
            LocalDateTime target = inAnHour.plusMinutes(roundUp);
            leaveDate.setValue(target.toLocalDate());
            leaveTime.setValue(target.toLocalTime());
        } else {
            followNow = true;
            useNow.setVisible(false);
            setLeaveAtToNow();
        }
        if (!lastOptions.isEmpty()) {
            plan();
        }
    }

    /** Picking a date or time yourself means planning ahead, so stop following the clock. */
    private void pickedByHand(boolean fromClient) {
        if (fromClient && !arriveBy) {
            followNow = false;
            useNow.setVisible(true);
        }
    }

    private static ComboBox<Place> placePicker(String label, String placeholder, PlaceSearchService places,
                                               Supplier<Place> near) {
        var box = new ComboBox<Place>(label);
        box.addClassName("field");
        box.setPlaceholder(placeholder);
        // The chosen place shows by name; the list shows the name with what and where it is underneath
        box.setItemLabelGenerator(Place::label);
        // Styles are inline because the list is drawn where the page stylesheet doesn't reach
        box.setRenderer(LitRenderer.<Place>of("""
                <div style="display:flex;flex-direction:column;gap:2px;padding:4px 0;line-height:1.3">
                  <div style="font-size:15px;font-weight:700;color:#111111">${item.name}</div>
                  <div style="font-size:13px;color:#555555" ?hidden=${!item.detail}>${item.detail}</div>
                </div>""")
                .withProperty("name", Place::label)
                .withProperty("detail", p -> p.detail() == null ? "" : p.detail()));
        // Loads matches as you type, a page at a time
        box.setItems((CallbackDataProvider.FetchCallback<Place, String>) query ->
                places.search(query.getFilter().orElse(""), query.getOffset(), query.getLimit(), near.get()).stream());
        return box;
    }

    private static Paragraph message(String text) {
        var p = new Paragraph(text);
        p.addClassName("message");
        return p;
    }
}
