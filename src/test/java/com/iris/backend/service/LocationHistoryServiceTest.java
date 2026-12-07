package com.iris.backend.service;

import com.iris.backend.dto.HistoricalPointDTO;
import com.iris.backend.model.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocationHistoryServiceTest {

    private final LocationHistoryService service = new LocationHistoryService(new RateLimiter());
    private final User user = new User();
    private final OffsetDateTime now = OffsetDateTime.now();

    @BeforeEach
    void setUp() {
        user.setId(UUID.randomUUID());
    }

    @Test
    void nothingInNothingOut() {
        assertThat(service.check(null, user)).isEmpty();
        assertThat(service.check(List.of(), user)).isEmpty();
    }

    @Test
    void keepsTheLast7Days() {
        assertThat(service.check(List.of(p(0, 0, now.minusDays(7).plusMinutes(1))), user)).hasSize(1);
        assertThat(service.check(List.of(p(0, 0, now.minusDays(7).minusMinutes(1))), user)).isEmpty();
    }

    @Test
    void toleratesSmallClockErrors() {
        assertThat(service.check(List.of(p(0, 0, now.plusMinutes(4))), user)).hasSize(1);
        assertThatThrownBy(() -> service.check(List.of(p(0, 0, now.plusMinutes(6))), user)).hasMessageContaining("400");
        assertThatThrownBy(() -> service.check(List.of(p(0, 0, OffsetDateTime.MAX)), user)).hasMessageContaining("400");
        assertThat(service.check(List.of(p(0, 0, OffsetDateTime.MIN)), user)).isEmpty();
    }

    @Test
    void sortsByRealTimeAcrossTimeZones() {
        HistoricalPointDTO first = p(0, 0, now.minusHours(2).withOffsetSameInstant(ZoneOffset.ofHours(12)));
        HistoricalPointDTO second = p(0, 0, now.minusHours(1).withOffsetSameInstant(ZoneOffset.ofHours(-12)));
        assertThat(service.check(List.of(second, first), user)).containsExactly(first, second);
    }

    /** Grenze: 1200 km/h und mindestens 10 Sekunden Abstand. */
    @ParameterizedTest
    @CsvSource({"3600, 1190, true", "3600, 1210, false", "60, 19.9, true", "60, 20.1, false", "10, 0, true", "9, 0, false", "0, 0, false"})
    void speedLimit(long seconds, double km, boolean plausible) {
        HistoricalPointDTO a = p(0, 0, now.minusHours(3)), b = p(km / 111.195, 0, now.minusHours(3).plusSeconds(seconds));
        assertThat(service.check(List.of(a, b), user)).hasSize(plausible ? 2 : 1);
    }

    @Test
    void crossingTheDateLineIsNoJump() {
        assertThat(service.check(List.of(p(0, 179.99, now.minusMinutes(5)), p(0, -179.99, now)), user)).hasSize(2);
    }

    @Test
    void comparesWithTheLastPlausiblePointNotTheGlitch() {
        HistoricalPointDTO a = p(47, 7, now.minusMinutes(30)), glitch1 = p(0, 0, now.minusMinutes(20)), glitch2 = p(0.01, 0, now.minusMinutes(10)), b = p(47, 7, now);
        assertThat(service.check(List.of(a, glitch1, glitch2, b), user)).containsExactly(a, b);
    }

    @Test
    void limits60PerMinuteAndUser() {
        for (int i = 0; i < 60; i++) service.check(null, user);
        assertThatThrownBy(() -> service.check(null, user)).hasMessageContaining("429");
        User other = new User();
        other.setId(UUID.randomUUID());
        service.check(null, other);
    }

    private static HistoricalPointDTO p(double lat, double lon, OffsetDateTime at) {
        return new HistoricalPointDTO(lat, lon, at);
    }
}
