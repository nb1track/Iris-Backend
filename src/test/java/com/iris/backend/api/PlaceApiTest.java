package com.iris.backend.api;

import com.google.maps.model.Geometry;
import com.google.maps.model.LatLng;
import com.google.maps.model.PlacesSearchResult;
import com.iris.backend.model.CustomPlace;
import com.iris.backend.model.GooglePlace;
import com.iris.backend.model.Photo;
import com.iris.backend.model.User;
import com.iris.backend.model.enums.PhotoVisibility;
import com.iris.backend.repository.GooglePlaceRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Alle Requests des PlaceController und die Fotos von Freunden. */
class PlaceApiTest extends AbstractApiTest {

    private static final String P = "/api/v1/places";
    private static final double METER = 1 / 111_195.0; // in Breitengraden

    @Autowired GooglePlaceRepository googlePlaces;

    @Nested
    class Taggable {
        @Test
        void circlesMustOverlap() throws Exception {
            google("Café", 40);
            place(anna); // "Spot", 100 m
            taggable(ben, LAT + 80 * METER).andExpect(jsonPath("$[*].name", contains("Café", "Spot")));
            taggable(ben, LAT + 100 * METER).andExpect(jsonPath("$[*].name", contains("Spot")));
            taggable(ben, LAT + 145 * METER).andExpect(jsonPath("$[*].name", contains("Spot")));
            taggable(ben, LAT + 160 * METER).andExpect(jsonPath("$", hasSize(0)));
        }

        @Test
        void asksGoogleEvenIfPlacesAreKnownButOnlyEvery30Days() throws Exception {
            google("Bekannt", 100);
            googleFinds(result("neu", "Neues Café", "cafe"), result("str", "Strasse", "route"));
            for (int i = 0; i < 3; i++) {
                taggable(i == 1 ? cleo : ben, LAT + 20 * METER * (i % 2)).andExpect(status().isOk())
                        .andExpect(jsonPath("$[*].name", contains("Bekannt", "Neues Café")))
                        .andExpect(jsonPath("$[1].radiusMeters").value(40));
            }
            verify(googleApi, times(1)).search(anyDouble(), anyDouble());
            taggable(ben, LAT + 30 * METER);
            verify(googleApi, times(2)).search(anyDouble(), anyDouble());

            jdbc.update("UPDATE google_area_fetches SET fetched_at = now() - interval '31 days'");
            googleFinds(result("neu", "Umbenannt", "bar"));
            taggable(ben, LAT).andExpect(jsonPath("$[*].name", contains("Bekannt", "Umbenannt")));
            assertThat(googlePlaces.count()).isEqualTo(2);
        }

        @Test
        void googleFailureIsNotFatalAndRetried() throws Exception {
            google("Bekannt", 100);
            doThrow(new RuntimeException("Google weg")).when(googleApi).search(anyDouble(), anyDouble());
            taggable(ben, LAT).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
            googleFinds(result("neu", "Neu", "cafe"));
            taggable(ben, LAT).andExpect(jsonPath("$", hasSize(2)));
        }

        @Test
        void limitsGoogleSearchesPerUser() throws Exception {
            for (int i = 0; i < 8; i++) taggable(ben, LAT + i).andExpect(status().isOk());
            verify(googleApi, times(5)).search(anyDouble(), anyDouble());
        }

        @Test
        void queryCountIsConstant() throws Exception {
            for (int i = 0; i < 5; i++) {
                google("g" + i, 100);
                place(newUser("u" + i));
            }
            taggable(ben, LAT);
            var stats = emf.unwrap(org.hibernate.SessionFactory.class).getStatistics();
            stats.clear();
            taggable(ben, LAT).andExpect(jsonPath("$", hasSize(10)));
            assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(6);
        }

        @Test
        void invalidCoordinatesAndLogin() throws Exception {
            taggable(ben, 91).andExpect(status().isBadRequest());
            mvc.perform(get(P + "/taggable?latitude=1")).andExpect(status().isForbidden());
        }

        private void googleFinds(PlacesSearchResult... results) throws Exception {
            doReturn(results).when(googleApi).search(anyDouble(), anyDouble());
        }

        private PlacesSearchResult result(String id, String name, String type) {
            PlacesSearchResult r = new PlacesSearchResult();
            r.placeId = id;
            r.name = name;
            r.types = new String[]{type};
            r.geometry = new Geometry();
            r.geometry.location = new LatLng(LAT, LON);
            return r;
        }

        private ResultActions taggable(User as, double lat) throws Exception {
            return mvc.perform(get(P + "/taggable?latitude=" + lat + "&longitude=" + LON).with(user(as)));
        }
    }

    @Nested
    class Photos {
        @Test
        void fromOthersWhereCirclesOverlapNewestFirst() throws Exception {
            GooglePlace cafe = google("Café", 40);
            CustomPlace spot = place(anna);
            Photo old = at(cafe, anna, PhotoVisibility.PUBLIC), fresh = at(cafe, cleo, PhotoVisibility.VISIBLE_TO_ALL);
            at(cafe, anna, PhotoVisibility.FRIENDS);
            at(cafe, ben, PhotoVisibility.PUBLIC);
            photo(anna, spot, PhotoVisibility.PUBLIC);
            seen("/google-places/" + cafe.getId(), 80).andExpect(status().isOk())
                    .andExpect(jsonPath("$[*].photoId", contains(fresh.getId().toString(), old.getId().toString())));
            seen("/google-places/" + cafe.getId(), 100).andExpect(jsonPath("$", hasSize(0)));
            seen("/custom-places/" + spot.getId(), 140).andExpect(jsonPath("$", hasSize(1)));
            seen("/custom-places/" + spot.getId(), 160).andExpect(jsonPath("$", hasSize(0)));
        }

        @Test
        void feedUsesTheSameCircles() throws Exception {
            at(google("Café", 40), anna, PhotoVisibility.PUBLIC);
            for (int[] c : new int[][]{{80, 1}, {100, 0}}) {
                mvc.perform(post("/api/v1/feed/historical").contentType("application/json").content(history(c[0])).with(user(ben)))
                        .andExpect(jsonPath("$", hasSize(c[1])));
            }
        }

        @Test
        void queryCountIsConstant() throws Exception {
            GooglePlace cafe = google("Café", 40);
            for (int i = 0; i < 8; i++) at(cafe, newUser("u" + i), PhotoVisibility.PUBLIC);
            var stats = emf.unwrap(org.hibernate.SessionFactory.class).getStatistics();
            stats.clear();
            seen("/google-places/" + cafe.getId(), 0).andExpect(jsonPath("$", hasSize(8)));
            assertThat(stats.getPrepareStatementCount()).isEqualTo(3);
        }

        @Test
        void myPhotosWithoutHistoryEvenExpired() throws Exception {
            GooglePlace cafe = google("Café", 40);
            CustomPlace spot = place(anna);
            at(cafe, ben, PhotoVisibility.FRIENDS);
            at(cafe, anna, PhotoVisibility.PUBLIC);
            photo(ben, spot, PhotoVisibility.PUBLIC);
            jdbc.update("UPDATE photos SET expires_at = now() - interval '1 day', uploaded_at = now() - interval '9 days'");
            for (String path : List.of("/google-places/" + cafe.getId(), "/custom-places/" + spot.getId())) {
                mvc.perform(get(P + path + "/my-photos").with(user(ben))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
                mvc.perform(get(P + path + "/my-photos").with(user(cleo))).andExpect(jsonPath("$", hasSize(0)));
            }
        }

        private ResultActions seen(String path, int metersAway) throws Exception {
            return mvc.perform(post(P + path + "/historical-photos").contentType("application/json").content(history(metersAway)).with(user(ben)));
        }

        private String history(int metersAway) {
            return "{\"history\":[{\"latitude\":" + (LAT + metersAway * METER) + ",\"longitude\":" + LON
                    + ",\"timestamp\":\"" + OffsetDateTime.now().plusMinutes(1) + "\"}]}";
        }
    }

    @Nested
    class Participants {
        @Test
        void onlyWithAVisibleRunningPhoto() throws Exception {
            GooglePlace cafe = google("Café", 40);
            at(cafe, anna, PhotoVisibility.PUBLIC);
            at(cafe, anna, PhotoVisibility.PUBLIC);
            at(cafe, cleo, PhotoVisibility.FRIENDS);
            people(cafe, "anna");
            befriend(ben, cleo);
            people(cafe, "anna", "cleo").andExpect(jsonPath("$[*].isFriend", contains(false, true)))
                    .andExpect(jsonPath("$[0].profileImageUrl").value("signed:iris-profile-images-prod/anna.jpg"));
            jdbc.update("INSERT INTO user_blocks (blocker_id, blocked_id, created_at) VALUES (?, ?, now())", anna.getId(), ben.getId());
            people(cafe, "cleo");
            jdbc.update("UPDATE photos SET expires_at = now() - interval '1 minute'");
            mvc.perform(get(P + "/google-places/" + cafe.getId() + "/participants").with(user(ben))).andExpect(jsonPath("$", hasSize(0)));
        }

        @Test
        void unknownPlace() throws Exception {
            mvc.perform(get(P + "/google-places/999999/participants").with(user(ben))).andExpect(status().isNotFound());
        }

        private ResultActions people(GooglePlace g, String... names) throws Exception {
            return mvc.perform(get(P + "/google-places/" + g.getId() + "/participants").with(user(ben))).andExpect(status().isOk())
                    .andExpect(jsonPath("$[*].username", contains((Object[]) names)));
        }
    }

    @Nested
    class FromFriends {
        @Test
        void newestFirstIncludingExpired() throws Exception {
            befriend(ben, anna);
            Photo expired = photo(anna, null, PhotoVisibility.FRIENDS), hybrid = photo(anna, place(anna), PhotoVisibility.VISIBLE_TO_ALL);
            photo(anna, place(anna), PhotoVisibility.PUBLIC); // nur am Ort
            photo(cleo, null, PhotoVisibility.FRIENDS); // keine Freundin
            photo(ben, null, PhotoVisibility.FRIENDS); // eigenes
            photo(anna, null, PhotoVisibility.FRIENDS, x -> { // an jemand anderen
                x.setRecipientsOnly(true);
                x.getRecipientIds().add(cleo.getId());
            });
            jdbc.update("UPDATE photos SET expires_at = now() - interval '1 minute' WHERE id = ?", expired.getId());
            load("").andExpect(status().isOk()).andExpect(jsonPath("$[*].photoId", contains(hybrid.getId().toString(), expired.getId().toString())));
        }

        @Test
        void newFriendsDoNotGetOldExpiredPhotos() throws Exception {
            Photo expired = photo(anna, null, PhotoVisibility.FRIENDS), running = photo(anna, null, PhotoVisibility.FRIENDS);
            jdbc.update("UPDATE photos SET expires_at = now() - interval '1 minute' WHERE id = ?", expired.getId());
            befriend(ben, anna);
            load("").andExpect(jsonPath("$[*].photoId", contains(running.getId().toString())));
            batch(expired, ben).andExpect(jsonPath("$", hasSize(0)));
        }

        @Test
        void pagesOf50() throws Exception {
            befriend(ben, anna);
            for (int i = 0; i < 55; i++) photo(anna, null, PhotoVisibility.FRIENDS);
            Instant last = jdbc.queryForObject("SELECT uploaded_at FROM photos ORDER BY uploaded_at DESC OFFSET 49 LIMIT 1", OffsetDateTime.class).toInstant();
            var stats = emf.unwrap(org.hibernate.SessionFactory.class).getStatistics();
            stats.clear();
            load("").andExpect(jsonPath("$", hasSize(50)));
            assertThat(stats.getPrepareStatementCount()).isEqualTo(2);
            load("?before=" + last).andExpect(jsonPath("$", hasSize(5)));
            load("?before=quatsch").andExpect(status().isBadRequest());
        }

        private ResultActions load(String query) throws Exception {
            return mvc.perform(get("/api/v1/photos/friends" + query).with(user(ben)));
        }
    }

    // --- Helfer ---

    private GooglePlace google(String name, int radius) {
        GooglePlace g = new GooglePlace();
        g.setGooglePlaceId(name);
        g.setName(name);
        g.setLocation(point());
        g.setRadiusMeters(radius);
        return googlePlaces.save(g);
    }

    private Photo at(GooglePlace g, User by, PhotoVisibility v) {
        return photo(by, null, v, x -> x.setGooglePlace(g));
    }
}
