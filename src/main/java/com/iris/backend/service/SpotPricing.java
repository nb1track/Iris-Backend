package com.iris.backend.service;

import java.util.Map;
import java.util.TreeMap;

/** Preise für selbst erstellte Spots, in Rappen: (Radius-Stufe + Boost) x Tage. Challenges sind gratis. */
public final class SpotPricing {

    public static final int MIN_RADIUS = 10, MAX_RADIUS = 1000, MAX_DAYS = 3;

    // Vorläufige Preise: Radius bis ... Meter -> Rappen pro Tag
    private static final TreeMap<Integer, Integer> RADIUS_TIERS = new TreeMap<>(Map.of(
            100, 299,
            250, 499,
            500, 799,
            MAX_RADIUS, 1199));
    private static final int BOOST_PER_DAY = 200;

    private SpotPricing() {}

    public static int price(int radiusMeters, int days, boolean trendingBoost) {
        return (radiusPrice(radiusMeters) + (trendingBoost ? BOOST_PER_DAY : 0)) * days;
    }

    /** Alte Spots über MAX_RADIUS zählen zur höchsten Stufe. */
    static int radiusPrice(int radiusMeters) {
        return RADIUS_TIERS.ceilingEntry(Math.min(radiusMeters, MAX_RADIUS)).getValue();
    }
}
