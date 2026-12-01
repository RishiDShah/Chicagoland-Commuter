package com.chicagoland.commuter.ui;

import com.vaadin.flow.component.AbstractSinglePropertyField;
import com.vaadin.flow.component.HasStyle;
import com.vaadin.flow.component.Tag;
import java.time.LocalTime;

/**
 * The browser's own time box ({@code <input type="time">}). Phones show their native time wheel and
 * desktop browsers a clock dropdown, and any minute can be chosen.
 */
@Tag("input")
public class TimeField extends AbstractSinglePropertyField<TimeField, LocalTime> implements HasStyle {

    public TimeField() {
        super("value", null, String.class,
                text -> text == null || text.isBlank() ? null : LocalTime.parse(text),
                time -> time == null ? "" : time.withSecond(0).withNano(0).toString());
        getElement().setAttribute("type", "time");
        getElement().setAttribute("step", "60");
        getElement().setAttribute("aria-label", "Time");
        setSynchronizedEvent("change");
    }
}
