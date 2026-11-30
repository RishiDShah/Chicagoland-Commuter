package com.chicagoland.commuter.commutes;

import com.vaadin.flow.server.VaadinRequest;
import com.vaadin.flow.server.VaadinResponse;
import com.vaadin.flow.server.VaadinService;
import jakarta.servlet.http.Cookie;
import java.util.Optional;
import java.util.UUID;

/**
 * Identifies this phone or browser with a random id in a long-lived cookie, so saved commutes work
 * without an account. Nothing personal is stored with it.
 */
public final class DeviceIdentity {

    static final String COOKIE = "commuter_device";
    private static final int TWO_YEARS = 60 * 60 * 24 * 365 * 2;

    private DeviceIdentity() {
    }

    /** The current device's id, creating and saving a new one on the first visit. */
    public static UUID current() {
        VaadinRequest request = VaadinService.getCurrentRequest();
        Optional<UUID> existing = Optional.ofNullable(request == null ? null : request.getCookies())
                .flatMap(cookies -> java.util.Arrays.stream(cookies)
                        .filter(c -> COOKIE.equals(c.getName()))
                        .map(Cookie::getValue)
                        .findFirst())
                .flatMap(DeviceIdentity::parse);
        if (existing.isPresent()) {
            return existing.get();
        }
        UUID id = UUID.randomUUID();
        VaadinResponse response = VaadinService.getCurrentResponse();
        if (response != null) {
            var cookie = new Cookie(COOKIE, id.toString());
            cookie.setMaxAge(TWO_YEARS);
            cookie.setPath("/");
            cookie.setHttpOnly(true);
            cookie.setAttribute("SameSite", "Lax");
            response.addCookie(cookie);
        }
        return id;
    }

    private static Optional<UUID> parse(String value) {
        try {
            return Optional.of(UUID.fromString(value));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
