package com.iris.backend.service;

import com.iris.backend.dto.HistoricalPointDTO;
import com.iris.backend.model.User;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Die App schickt ihren Standortverlauf selbst. Hier wird aussortiert, was nicht stimmen kann,
 * damit niemand mit erfundenen Koordinaten massenhaft Fotos abgreift.
 */
@Service
public class LocationHistoryService {

    private static final Duration MAX_AGE = Duration.ofDays(7); // danach sind alle Fotos abgelaufen
    private static final Duration CLOCK_TOLERANCE = Duration.ofMinutes(5);
    private static final long MIN_SECONDS_BETWEEN_POINTS = 10;
    private static final double MAX_METERS_PER_SECOND = 1200 / 3.6; // schneller als ein Linienflug
    private static final int MAX_REQUESTS_PER_MINUTE = 60;

    private final RateLimiter rateLimiter;

    public LocationHistoryService(RateLimiter rateLimiter) {
        this.rateLimiter = rateLimiter;
    }

    /** Gibt die glaubwürdigen Punkte zurück, nach Zeit sortiert. */
    public List<HistoricalPointDTO> check(List<HistoricalPointDTO> history, User user) {
        rateLimiter.check("history:" + user.getId(), MAX_REQUESTS_PER_MINUTE);
        if (history == null) {
            return List.of();
        }
        OffsetDateTime now = OffsetDateTime.now();
        List<HistoricalPointDTO> sorted = history.stream()
                .filter(p -> p.timestamp().isAfter(now.minus(MAX_AGE)))
                .sorted(Comparator.comparing(p -> p.timestamp().toInstant()))
                .toList();
        if (!sorted.isEmpty() && sorted.get(sorted.size() - 1).timestamp().isAfter(now.plus(CLOCK_TOLERANCE))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "timestamp must not be in the future.");
        }

        // Unerreichbare Punkte fallen weg statt den ganzen Request abzulehnen: ein einzelner
        // GPS-Aussetzer würde sonst den Feed eine Woche lang blockieren.
        List<HistoricalPointDTO> plausible = new ArrayList<>();
        HistoricalPointDTO last = null;
        for (HistoricalPointDTO p : sorted) {
            if (last == null || isReachable(last, p)) {
                plausible.add(p);
                last = p;
            }
        }
        return plausible;
    }

    private static boolean isReachable(HistoricalPointDTO from, HistoricalPointDTO to) {
        long seconds = Duration.between(from.timestamp(), to.timestamp()).toSeconds();
        return seconds >= MIN_SECONDS_BETWEEN_POINTS
                && SpotAccessService.distanceMeters(from.latitude(), from.longitude(), to.latitude(), to.longitude())
                <= seconds * MAX_METERS_PER_SECOND;
    }
}
