package com.iris.backend.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// ponytail: zählt pro Server-Instanz; für ein globales Limit bräuchte es Redis o.ä.
@Component
public class RateLimiter {

    private static final long WINDOW_MILLIS = 60_000;

    private record Window(long start, int count) {}

    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    long now() {
        return System.currentTimeMillis();
    }

    /** Wirft 429, wenn key mehr als maxPerMinute Mal pro Minute vorkommt. */
    public void check(String key, int maxPerMinute) {
        if (!tryAcquire(key, maxPerMinute)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many requests. Try again in a minute.");
        }
    }

    public boolean tryAcquire(String key, int maxPerMinute) {
        long now = now();
        if (windows.size() > 10_000) {
            windows.values().removeIf(w -> now - w.start() >= WINDOW_MILLIS);
        }
        Window window = windows.compute(key, (k, w) -> w == null || now - w.start() >= WINDOW_MILLIS
                ? new Window(now, 1) : new Window(w.start(), w.count() + 1));
        return window.count() <= maxPerMinute;
    }
}
