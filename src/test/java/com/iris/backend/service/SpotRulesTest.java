package com.iris.backend.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.*;

/** Distanzen und Preise. */
class SpotRulesTest {

    @ParameterizedTest
    @CsvSource({
            "46.948, 7.4474, 46.948, 7.4474, 0",
            "46.9480, 7.4474, 47.3769, 8.5417, 95500", // Bern - Zürich
            "46.9480, 7.4474, 40.7580, -73.9855, 6230000", // Bern - New York
            "0, 179.9995, 0, -179.9995, 111", // Datumsgrenze
            "90, 0, 90, 180, 0", // Nordpol
            "90, 0, -90, 0, 20015087", // Pol zu Pol
            "0, 0, 0, 180, 20015087" // gegenüber
    })
    void distances(double lat1, double lon1, double lat2, double lon2, double expected) {
        assertThat(SpotAccessService.distanceMeters(lat1, lon1, lat2, lon2)).isCloseTo(expected, within(Math.max(1, expected * 0.01)));
        assertThat(SpotAccessService.distanceMeters(lat2, lon2, lat1, lon1)).isCloseTo(expected, within(Math.max(1, expected * 0.01)));
    }

    @Test
    void circlesOverlapUpToRadiusPlus50() {
        assertThatCode(() -> SpotAccessService.requireOnSite(at(0), 100, at(149))).doesNotThrowAnyException();
        assertThatThrownBy(() -> SpotAccessService.requireOnSite(at(0), 100, at(151))).isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
    }

    @ParameterizedTest
    @CsvSource({"10, 1, false, 299", "100, 1, false, 299", "101, 1, false, 499", "250, 1, false, 499", "251, 1, false, 799", "500, 1, false, 799",
            "501, 1, false, 1199", "1000, 1, false, 1199", "5000, 1, false, 1199", "100, 3, false, 897", "100, 1, true, 499", "1000, 3, true, 4197"})
    void prices(int radius, int days, boolean boost, int rappen) {
        assertThat(SpotPricing.price(radius, days, boost)).isEqualTo(rappen);
    }

    @Test
    void hashedKeysAreSaltedAndNotReadable() {
        assertThat(SpotAccessService.hash("geheim")).doesNotContain("geheim").isNotEqualTo(SpotAccessService.hash("geheim"));
    }

    private static Point at(double meters) {
        return new GeometryFactory().createPoint(new Coordinate(7, meters / 111_195));
    }
}
