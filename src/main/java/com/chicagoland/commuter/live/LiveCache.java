package com.chicagoland.commuter.live;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Keeps live answers for a short time so several trip options don't call the same API again and again. */
final class LiveCache<T> {

    private record Entry<T>(T value, Instant expires) {
    }

    private final Duration maxAge;
    private final Map<String, Entry<T>> entries = new ConcurrentHashMap<>();

    LiveCache(Duration maxAge) {
        this.maxAge = maxAge;
    }

    T get(String key, Supplier<T> load) {
        Entry<T> e = entries.get(key);
        if (e != null && Instant.now().isBefore(e.expires())) {
            return e.value();
        }
        T value = load.get();
        entries.put(key, new Entry<>(value, Instant.now().plus(maxAge)));
        if (entries.size() > 500) {
            entries.entrySet().removeIf(x -> Instant.now().isAfter(x.getValue().expires()));
        }
        return value;
    }
}
