package com.chicagoland.commuter.ui;

import com.chicagoland.commuter.commutes.PushService;
import com.chicagoland.commuter.commutes.SavedCommute;
import com.chicagoland.commuter.places.Place;
import com.vaadin.flow.component.ClientCallable;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.checkbox.CheckboxGroup;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.component.timepicker.TimePicker;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalTime;
import java.time.format.TextStyle;
import java.util.EnumSet;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/** "Save this trip": a name, and optionally a reminder of when to leave on chosen days. */
class SaveCommuteDialog extends Dialog {

    private final PushService push;
    private final UUID deviceId;
    private final Paragraph pushStatus = new Paragraph();
    private final Button enablePush = new Button("Turn on notifications on this phone");

    SaveCommuteDialog(Place from, Place to, LocalTime usual, PushService push, UUID deviceId,
                      Consumer<SavedCommute> onSave) {
        this.push = push;
        this.deviceId = deviceId;
        addClassName("save-dialog");
        setHeaderTitle("Save this trip");

        var name = new TextField("Name");
        name.addClassName("field");
        name.setValue(shortName(from) + " → " + shortName(to));
        name.setWidthFull();

        var remind = new Checkbox("Remind me when to leave");

        var days = new CheckboxGroup<DayOfWeek>("Days");
        days.addClassName("field");
        days.setItems(DayOfWeek.values());
        days.setItemLabelGenerator(d -> d.getDisplayName(TextStyle.SHORT, Locale.US));
        days.setValue(SavedCommute.WEEKDAYS);

        var leaveAround = new TimePicker("I usually leave around");
        leaveAround.addClassName("field");
        leaveAround.setStep(Duration.ofMinutes(5));
        leaveAround.setValue(usual.withSecond(0).withNano(0));

        var notify = new Select<Integer>();
        notify.setLabel("Remind me");
        notify.addClassName("field");
        notify.setItems(5, 10, 15, 20, 30);
        notify.setItemLabelGenerator(m -> m + " minutes before I need to leave");
        notify.setValue(10);

        enablePush.addClassName("btn-secondary");
        pushStatus.addClassName("message");
        var hint = new Paragraph("On iPhone, add this app to your Home Screen first (Share → Add to Home Screen), "
                + "then turn on notifications from there.");
        hint.addClassNames("message", "xs");

        var reminder = new Div(days, leaveAround, notify, enablePush, pushStatus, hint);
        reminder.addClassName("reminder");
        reminder.setVisible(false);
        remind.addValueChangeListener(e -> reminder.setVisible(e.getValue()));
        updatePushState();

        add(new Div(name, remind, reminder));
        getElement().getClassList().add("stack");

        var save = new Button("Save", e -> {
            var commute = new SavedCommute(null, deviceId, name.getValue().isBlank() ? name.getPlaceholder() : name.getValue(),
                    from, to, remind.getValue(), days.getValue().isEmpty() ? EnumSet.copyOf(SavedCommute.WEEKDAYS)
                    : EnumSet.copyOf(days.getValue()), leaveAround.getValue(), notify.getValue(), null);
            onSave.accept(commute);
            close();
        });
        save.addClassName("btn-primary");
        var cancel = new Button("Cancel", e -> close());
        cancel.addClassName("link-btn");
        getFooter().add(cancel, save);

        // Asking for notification permission has to happen right in the tap, so it's wired up in the browser
        enablePush.addAttachListener(e -> enablePush.getElement().executeJs("""
                const dialog = $0, publicKey = $1;
                this.addEventListener('click', async () => {
                  try {
                    if (!('serviceWorker' in navigator) || !('PushManager' in window) || !('Notification' in window)) {
                      dialog.$server.pushFailed("This browser can't receive notifications. On iPhone, open the app from your Home Screen.");
                      return;
                    }
                    const permission = await Notification.requestPermission();
                    if (permission !== 'granted') {
                      dialog.$server.pushFailed('Notifications are turned off for this site in your browser settings.');
                      return;
                    }
                    const reg = await navigator.serviceWorker.register('/push-sw.js', { scope: '/push/' });
                    const worker = reg.installing || reg.waiting || reg.active;
                    if (worker && worker.state !== 'activated') {
                      await new Promise(done => worker.addEventListener('statechange', () => worker.state === 'activated' && done()));
                    }
                    const raw = atob(publicKey.replace(/-/g, '+').replace(/_/g, '/'));
                    const key = Uint8Array.from(raw, c => c.charCodeAt(0));
                    const sub = (await reg.pushManager.getSubscription())
                      || await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: key });
                    const json = sub.toJSON();
                    dialog.$server.pushSubscribed(json.endpoint, json.keys.p256dh, json.keys.auth);
                  } catch (err) {
                    dialog.$server.pushFailed(String(err && err.message || err));
                  }
                });
                """, getElement(), push.publicKey()));
    }

    private void updatePushState() {
        boolean on = push.hasSubscription(deviceId);
        enablePush.setVisible(!on);
        pushStatus.setText(on ? "Notifications are on for this phone."
                : "Turn on notifications so the reminder can reach you.");
    }

    @ClientCallable
    private void pushSubscribed(String endpoint, String p256dh, String auth) {
        push.subscribe(deviceId, new PushService.Subscription(endpoint, p256dh, auth));
        updatePushState();
    }

    @ClientCallable
    private void pushFailed(String reason) {
        pushStatus.setText("Couldn't turn on notifications: " + reason);
    }

    private static String shortName(Place p) {
        String label = p.label();
        int comma = label.indexOf(',');
        return comma > 0 ? label.substring(0, comma) : label;
    }
}
