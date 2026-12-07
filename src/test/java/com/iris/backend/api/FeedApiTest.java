package com.iris.backend.api;

import com.iris.backend.model.CustomPlace;
import com.iris.backend.model.GooglePlace;
import com.iris.backend.model.Photo;
import com.iris.backend.model.User;
import com.iris.backend.model.enums.PhotoVisibility;
import com.iris.backend.repository.GooglePlaceRepository;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** POST /api/v1/feed/historical und die Prüfung des Standortverlaufs. */
class FeedApiTest extends AbstractApiTest {

    private static final double NY_LAT = 40.7580, NY_LON = -73.9855;

    @Autowired GooglePlaceRepository googlePlaces;

    private final OffsetDateTime now = OffsetDateTime.now();

    // --- Inhalt des Feeds ---

    @Test
    void showsVisitedGooglePlacesAndSpots() throws Exception {
        GooglePlace cafe = google("Café", LAT, LON);
        CustomPlace spot = place(anna);
        photoAt(cafe, now.minusHours(2));
        photoAt(cafe, now.minusHours(3));
        photoAt(spot, now.minusHours(1));
        feed(ben, pt(LAT, LON, now)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name", contains("Spot", "Café"))) // neuestes Foto zuerst
                .andExpect(jsonPath("$[0].placeType").value("IRIS_SPOT"))
                .andExpect(jsonPath("$[0].customPlaceId").value(spot.getId().toString()))
                .andExpect(jsonPath("$[0].coverImageUrl").value("signed:iris-photos-prod/cover.jpg"))
                .andExpect(jsonPath("$[0].owner.profileImageUrl").value("signed:iris-profile-images-prod/anna.jpg"))
                .andExpect(jsonPath("$[1].placeType").value("GOOGLE_POI"))
                .andExpect(jsonPath("$[1].googlePlaceId").value(cafe.getId()))
                .andExpect(jsonPath("$[1].photoCount").value(2))
                .andExpect(jsonPath("$[1].participantCount").value(1))
                .andExpect(jsonPath("$[1].coverImageUrl").value("signed:iris-photos-prod/photo.jpg"));
    }

    @Test
    void onlyPhotosFromUpTo5HoursBeforeTheVisit() throws Exception {
        CustomPlace spot = place(anna);
        photoAt(spot, now.minusHours(10));
        photoAt(spot, now.minusHours(4));
        photoAt(spot, now.minusMinutes(30)); // nach dem Besuch
        feed(ben, pt(LAT, LON, now.minusHours(1))).andExpect(jsonPath("$[0].photoCount").value(1));
    }

    @Test
    void photoSeenFromSeveralPointsCountsOnce() throws Exception {
        photoAt(place(anna), now.minusHours(2));
        feed(ben, pt(LAT, LON, now.minusHours(1)), pt(LAT, LON, now.minusMinutes(30)), pt(LAT, LON, now))
                .andExpect(jsonPath("$[0].photoCount").value(1));
    }

    @Test
    void hidesExpiredAndFriendsOnlyPhotosAndPlacesOutOfReach() throws Exception {
        Photo expired = photoAt(place(anna), now.minusHours(1));
        jdbc.update("UPDATE photos SET expires_at = now() - interval '1 minute' WHERE id = ?", expired.getId());
        photo(cleo, place(anna), PhotoVisibility.FRIENDS);
        photoAt(google("zu weit", LAT + 0.01, LON), now.minusHours(1)); // 1.1 km, Radius 100 m
        feed(ben, pt(LAT, LON, now)).andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void expiredSpotStaysWhilePhotosLiveButOfflineSpotIsHidden() throws Exception {
        photoAt(place(anna, x -> { x.setName("abgelaufen"); x.setExpiresAt(now.minusMinutes(1)); }), now.minusHours(1));
        photoAt(place(anna, x -> { x.setName("offline"); x.setLive(false); }), now.minusHours(1));
        feed(ben, pt(LAT, LON, now)).andExpect(jsonPath("$[*].name", contains("abgelaufen")));
    }

    @Test
    void emptyOrMissingHistoryGivesEmptyFeed() throws Exception {
        feed(ben).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        raw(ben, "{}").andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
    }

    // --- Prüfung des Verlaufs ---

    @Test
    void requiresLogin() throws Exception {
        mvc.perform(post("/api/v1/feed/historical").contentType("application/json").content("{}")).andExpect(status().isForbidden());
    }

    @Test
    void rejectsInvalidPoints() throws Exception {
        for (String bad : new String[]{pt(91, LON, now), pt(LAT, 181, now), pt(LAT, LON, now.plusHours(1)),
                "{\"latitude\":1,\"longitude\":1}", "{\"longitude\":1,\"timestamp\":\"" + now + "\"}", "null"}) {
            assertThat(feed(ben, bad).andReturn().getResponse().getStatus()).as(bad).isEqualTo(400);
        }
        assertThat(feed(ben, points(10_081)).andReturn().getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    void ignoresVisitsOlderThan7Days() throws Exception {
        photoAt(place(anna), now.minusDays(8).minusHours(1));
        feed(ben, pt(LAT, LON, now.minusDays(8))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void ignoresImpossibleJourney() throws Exception {
        photoAt(google("Bern", LAT, LON), now.minusHours(1));
        photoAt(google("New York", NY_LAT, NY_LON), now.minusHours(1));
        feed(ben, pt(LAT, LON, now.minusMinutes(5)), pt(NY_LAT, NY_LON, now)).andExpect(jsonPath("$[*].name", contains("Bern")));
        // Reihenfolge im Request egal, gleichzeitig auch nicht möglich
        feed(ben, pt(NY_LAT, NY_LON, now), pt(LAT, LON, now.minusMinutes(5))).andExpect(jsonPath("$[*].name", contains("Bern")));
        feed(ben, pt(LAT, LON, now), pt(NY_LAT, NY_LON, now)).andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    void manySmallSimultaneousHopsDoNotAddUp() throws Exception {
        photoAt(google("Ziel", LAT + 0.5, LON), now.minusHours(1)); // 55 km weg
        List<String> hops = new ArrayList<>();
        for (int i = 0; i <= 100; i++) hops.add(pt(LAT + i * 0.005, LON, now.minusSeconds(1).plusNanos(i * 1_000_000L)));
        feed(ben, hops.toArray(String[]::new)).andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void allowsFlight() throws Exception {
        photoAt(google("Bern", LAT, LON), now.minusHours(10));
        photoAt(google("New York", NY_LAT, NY_LON), now.minusHours(1));
        feed(ben, pt(LAT, LON, now.minusHours(9)), pt(NY_LAT, NY_LON, now))
                .andExpect(jsonPath("$[*].name", containsInAnyOrder("Bern", "New York")));
    }

    @Test
    void gpsGlitchDoesNotBreakTheRest() throws Exception {
        photoAt(google("Bern", LAT, LON), now.minusHours(1));
        feed(ben, pt(LAT, LON, now.minusMinutes(10)), pt(NY_LAT, NY_LON, now.minusMinutes(5)), pt(LAT, LON, now))
                .andExpect(jsonPath("$[*].name", contains("Bern")));
    }

    @Test
    void photosOfAPlaceUseTheSameCheck() throws Exception {
        GooglePlace bern = google("Bern", LAT, LON), ny = google("New York", NY_LAT, NY_LON);
        photoAt(bern, now.minusHours(1));
        photoAt(ny, now.minusHours(1));
        String fake = history(pt(LAT, LON, now.minusMinutes(5)), pt(NY_LAT, NY_LON, now));
        for (Object[] c : new Object[][]{{bern, 1}, {ny, 0}}) {
            mvc.perform(post("/api/v1/places/google-places/" + ((GooglePlace) c[0]).getId() + "/historical-photos")
                            .contentType("application/json").content(fake).with(user(ben)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize((int) c[1])));
        }
    }

    @Test
    void limitsRequestsPerMinuteAndUser() throws Exception {
        int limited = 0;
        for (int i = 0; i < 125; i++) if (feed(ben, pt(LAT, LON, now)).andReturn().getResponse().getStatus() == 429) limited++;
        assertThat(limited).isPositive(); // 60 pro Minute, auch wenn mitten im Test die Minute wechselt
        feed(cleo, pt(LAT, LON, now)).andExpect(status().isOk());
    }

    @Test
    void aWeekOfMinutePointsIsFastAndUsesOneQuery() throws Exception {
        for (int i = 0; i < 20; i++) photoAt(google("g" + i, LAT, LON), now.minusHours(1));
        String week = points(10_000);
        var stats = emf.unwrap(org.hibernate.SessionFactory.class).getStatistics();
        stats.clear();
        long start = System.nanoTime();
        feed(ben, week).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(20)));
        Duration took = Duration.ofNanos(System.nanoTime() - start);
        System.out.println("FEED_10000_POINTS_MS=" + took.toMillis());
        assertThat(stats.getPrepareStatementCount()).isEqualTo(1);
        assertThat(took).isLessThan(Duration.ofSeconds(5));
    }

    // --- Helfer ---

    private ResultActions feed(User as, String... points) throws Exception {
        return raw(as, history(points));
    }

    private ResultActions raw(User as, String body) throws Exception {
        return mvc.perform(post("/api/v1/feed/historical").contentType("application/json").content(body).with(user(as)));
    }

    private static String history(String... points) {
        return "{\"history\":[" + String.join(",", points) + "]}";
    }

    private static String pt(double lat, double lon, OffsetDateTime at) {
        return "{\"latitude\":" + lat + ",\"longitude\":" + lon + ",\"timestamp\":\"" + at + "\"}";
    }

    private String points(int n) {
        List<String> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(pt(LAT, LON, now.minusMinutes(i)));
        return String.join(",", l);
    }

    private GooglePlace google(String name, double lat, double lon) {
        GooglePlace g = new GooglePlace();
        g.setGooglePlaceId(name);
        g.setName(name);
        g.setLocation(GEO.createPoint(new Coordinate(lon, lat)));
        g.setRadiusMeters(100);
        return googlePlaces.save(g);
    }

    private Photo photoAt(GooglePlace g, OffsetDateTime at) {
        return at(photo(cleo, null, PhotoVisibility.PUBLIC, x -> x.setGooglePlace(g)), at);
    }

    private Photo photoAt(CustomPlace p, OffsetDateTime at) {
        return at(photo(cleo, p, PhotoVisibility.PUBLIC), at);
    }

    private Photo at(Photo p, OffsetDateTime at) { // @PrePersist überschreibt uploadedAt
        jdbc.update("UPDATE photos SET uploaded_at = ? WHERE id = ?", at, p.getId());
        return p;
    }
}
