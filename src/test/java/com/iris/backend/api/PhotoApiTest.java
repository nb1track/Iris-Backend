package com.iris.backend.api;

import com.iris.backend.model.CustomPlace;
import com.iris.backend.model.GooglePlace;
import com.iris.backend.model.Photo;
import com.iris.backend.model.User;
import com.iris.backend.model.enums.PhotoVisibility;
import com.iris.backend.model.enums.PlaceAccessType;
import com.iris.backend.repository.GooglePlaceRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Alle Requests des PhotoController. */
class PhotoApiTest extends AbstractApiTest {

    private static final String P = "/api/v1/photos";
    private static final String BUCKET = "iris-photos-prod";

    @Autowired GooglePlaceRepository googlePlaces;

    @Nested
    class Upload {
        @Test
        void radiusDependsOnThePlace() throws Exception {
            GooglePlace cafe = google(40), airport = google(1000);
            double m80 = LAT + 0.00072, m120 = LAT + 0.00108, m1100 = LAT + 0.0099; // Café bis 90 m, Flughafen bis 1050 m
            upload(ben, meta(m80, "TOSPOTS", at(cafe))).andExpect(status().isCreated());
            upload(ben, meta(m120, "TOSPOTS", at(cafe))).andExpect(status().isForbidden());
            upload(ben, meta(m120, "TOSPOTS", at(airport))).andExpect(status().isCreated());
            upload(ben, meta(m1100, "TOSPOTS", at(airport))).andExpect(status().isForbidden());
            verify(gcs, times(2)).uploadPhoto(any());
        }

        @Test
        void invalidMetadata() throws Exception {
            for (String bad : List.of("", "kaputt", "null", "{}", meta(91, "TOFRIENDS", ""), meta(LAT, "QUATSCH", ""),
                    meta(LAT, "TOSPOTS", at(google(50)) + ",\"customPlaceId\":\"" + place(anna).getId() + "\""))) {
                assertThat(upload(ben, bad).andReturn().getResponse().getStatus()).as(bad).isEqualTo(400);
            }
            upload(ben, meta(LAT, "TOSPOTS", ",\"googlePlaceId\":999999")).andExpect(status().isNotFound());
            verify(gcs, never()).uploadPhoto(any());
        }

        @Test
        void wrongFileTypeIsReportedAsSuch() throws Exception {
            when(gcs.uploadPhoto(any())).thenThrow(new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
            upload(ben, meta(LAT, "TOFRIENDS", "")).andExpect(status().isUnsupportedMediaType());
            assertThat(photos.count()).isZero();
        }

        @Test
        void chosenFriendsAreTheOnlyRecipients() throws Exception {
            befriend(anna, ben);
            befriend(anna, cleo);
            token(ben);
            token(cleo);
            upload(anna, meta(LAT, "TOFRIENDS", friends(ben, newUser("fremd")))).andExpect(status().isCreated());
            Photo p = photos.findAll().get(0);
            sees(ben, p, true);
            sees(cleo, p, false);
            sees(users.findAll().stream().filter(u -> u.getUsername().equals("fremd")).findFirst().orElseThrow(), p, false);
            verify(fcm).sendNewPhotoNotification(eq(List.of("token-ben")), any());
            assertThat(jdbc.queryForList("SELECT interaction_score FROM friendships WHERE user_two_id = ?", Integer.class, ben.getId())).containsExactly(1);
        }

        @Test
        void onlyStrangersChosenMeansNobodyInsteadOfEverybody() throws Exception {
            befriend(anna, ben);
            upload(anna, meta(LAT, "TOFRIENDS", friends(cleo))).andExpect(status().isCreated());
            sees(ben, photos.findAll().get(0), false);
            sees(cleo, photos.findAll().get(0), false);
        }

        @Test
        void withoutChoiceAllFriendsGetIt() throws Exception {
            befriend(anna, ben);
            token(ben);
            upload(anna, meta(LAT, "TOFRIENDS", ",\"friendIds\":[]")).andExpect(status().isCreated());
            sees(ben, photos.findAll().get(0), true);
            sees(cleo, photos.findAll().get(0), false);
            verify(fcm).sendNewPhotoNotification(eq(List.of("token-ben")), any());
        }

        @Test
        void batch() throws Exception {
            String ok = meta(LAT, "TOFRIENDS", "");
            batchUpload(2, ok, ok).andExpect(status().isCreated()).andExpect(jsonPath("$", hasSize(2)));
            assertThat(photos.count()).isEqualTo(2);
            batchUpload(10, Collections.nCopies(10, ok).toArray(String[]::new)).andExpect(status().isCreated());
            batchUpload(11, Collections.nCopies(11, ok).toArray(String[]::new)).andExpect(status().isBadRequest());
            batchUpload(2, ok).andExpect(status().isBadRequest());
            batchUpload(1, "null").andExpect(status().isBadRequest());
            assertThat(photos.count()).isEqualTo(12);
        }

        @Test
        void batchIsAllOrNothing() throws Exception {
            String ok = meta(LAT, "TOFRIENDS", "");
            batchUpload(2, ok, meta(LAT + 1, "TOSPOTS", at(google(50)))).andExpect(status().isForbidden());
            verify(gcs, never()).uploadPhoto(any());

            when(gcs.uploadPhoto(any())).thenReturn("erstes.jpg").thenThrow(new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
            batchUpload(2, ok, ok).andExpect(status().isUnsupportedMediaType());
            verify(gcs).deleteFile(BUCKET, "erstes.jpg");
            assertThat(photos.count()).isZero();
        }

        private ResultActions upload(User as, String meta) throws Exception {
            return mvc.perform(multipart(P).file(file("file")).file(new MockMultipartFile("metadata", "", "application/json", meta.getBytes())).with(user(as)));
        }

        private ResultActions batchUpload(int files, String... metas) throws Exception {
            var request = multipart(P + "/batch-upload");
            for (int i = 0; i < files; i++) request.file(file("files"));
            return mvc.perform(request.param("metadata", "[" + String.join(",", metas) + "]").with(user(anna)));
        }

        private MockMultipartFile file(String name) {
            return new MockMultipartFile(name, "a.jpg", "image/jpeg", new byte[]{1});
        }

        private String meta(double lat, String visibility, String more) {
            return "{\"latitude\":" + lat + ",\"longitude\":" + LON + ",\"visibility\":\"" + visibility + "\"" + more + "}";
        }

        private String at(GooglePlace g) {
            return ",\"googlePlaceId\":" + g.getId();
        }

        private String friends(User... chosen) {
            return Stream.of(chosen).map(u -> "\"" + u.getId() + "\"").collect(Collectors.joining(",", ",\"friendIds\":[", "]"));
        }
    }

    @Nested
    class Visibility {
        @Test
        void expiredPhotosStayWithOwnerAndFriendsOnly() throws Exception {
            befriend(anna, ben);
            for (PhotoVisibility v : List.of(PhotoVisibility.FRIENDS, PhotoVisibility.VISIBLE_TO_ALL, PhotoVisibility.PUBLIC)) {
                Photo p = photo(anna, place(anna), v);
                sees(cleo, p, v != PhotoVisibility.FRIENDS);
                expire(p);
                sees(anna, p, true);
                sees(ben, p, v != PhotoVisibility.PUBLIC);
                sees(cleo, p, false);
            }
        }

        @Test
        void formerFriendsLoseAccess() throws Exception {
            befriend(anna, ben);
            Photo p = photo(anna, null, PhotoVisibility.FRIENDS);
            jdbc.update("DELETE FROM friendships");
            sees(ben, p, false);
        }

        @Test
        void protectedSpotNeedsAccess() throws Exception {
            CustomPlace spot = place(anna, x -> x.setAccessType(PlaceAccessType.ON_REQUEST));
            Photo p = photo(cleo, spot, PhotoVisibility.PUBLIC);
            sees(anna, p, true); // Besitzer
            sees(ben, p, false);
            enter(spot.getId(), ben, null);
            sees(ben, p, false); // erst angefragt
            jdbc.update("UPDATE custom_place_access SET status = 'GRANTED'");
            sees(ben, p, true);
        }

        @Test
        void blockingHidesPhotosInBothDirectionsEverywhere() throws Exception {
            CustomPlace spot = place(cleo, x -> x.setCoverImageUrl(null));
            GooglePlace cafe = google(100);
            photo(anna, spot, PhotoVisibility.PUBLIC);
            Photo atCafe = photo(anna, null, PhotoVisibility.PUBLIC, x -> x.setGooglePlace(cafe));
            for (boolean annaBlocks : new boolean[]{true, false}) {
                jdbc.update("DELETE FROM user_blocks");
                checkBen(spot, cafe, atCafe, 1);
                jdbc.update("INSERT INTO user_blocks (blocker_id, blocked_id, created_at) VALUES (?, ?, now())",
                        annaBlocks ? anna.getId() : ben.getId(), annaBlocks ? ben.getId() : anna.getId());
                checkBen(spot, cafe, atCafe, 0);
            }
        }

        private void checkBen(CustomPlace spot, GooglePlace cafe, Photo atCafe, int visible) throws Exception {
            sees(ben, atCafe, visible == 1);
            photosAt(spot.getId(), ben).andExpect(jsonPath("$", hasSize(visible)));
            mvc.perform(post("/api/v1/places/google-places/" + cafe.getId() + "/historical-photos").contentType("application/json")
                    .content(history()).with(user(ben))).andExpect(jsonPath("$", hasSize(visible)));
            mvc.perform(post("/api/v1/feed/historical").contentType("application/json").content(history()).with(user(ben)))
                    .andExpect(jsonPath("$", hasSize(2 * visible)));
            mvc.perform(get("/api/v1/places/taggable?latitude=" + LAT + "&longitude=" + LON).with(user(ben))).andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.placeType=='GOOGLE_POI')].photoCount", contains(visible)))
                    .andExpect(jsonPath("$[?(@.placeType=='GOOGLE_POI')].coverImageUrl",
                            contains(visible == 1 ? org.hamcrest.Matchers.is("signed:" + BUCKET + "/photo.jpg") : nullValue())));
        }

        @Test
        void challengePhotosRespectRecipients() throws Exception {
            befriend(anna, ben);
            befriend(anna, cleo);
            CustomPlace spot = place(anna);
            var challenge = challenge(spot);
            Photo p = photo(anna, spot, PhotoVisibility.FRIENDS, x -> {
                x.setRecipientsOnly(true);
                x.getRecipientIds().add(ben.getId());
            });
            complete(challenge, anna, p);
            assertThat(photos.findVisibleChallengePhotos(challenge.getId(), ben.getId(), java.time.OffsetDateTime.now())).hasSize(1);
            assertThat(photos.findVisibleChallengePhotos(challenge.getId(), cleo.getId(), java.time.OffsetDateTime.now())).isEmpty();
        }

        @Test
        void keepsOrderSkipsUnknownAndLimitsAmount() throws Exception {
            Photo a = photo(anna, place(anna), PhotoVisibility.PUBLIC), b = photo(cleo, place(cleo), PhotoVisibility.PUBLIC);
            load(ben, b.getId(), UUID.randomUUID(), a.getId(), b.getId())
                    .andExpect(jsonPath("$[*].photoId", contains(b.getId().toString(), a.getId().toString())));
            load(ben).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
            load(ben, Stream.generate(UUID::randomUUID).limit(201).toArray(UUID[]::new)).andExpect(status().isBadRequest());
        }

        @Test
        void twoQueriesForAnyNumberOfPhotos() throws Exception {
            UUID[] ids = new UUID[10];
            for (int i = 0; i < ids.length; i++) {
                User u = newUser("u" + i);
                Photo p = photo(u, place(u), PhotoVisibility.PUBLIC);
                like(p, ben);
                ids[i] = p.getId();
            }
            var stats = emf.unwrap(org.hibernate.SessionFactory.class).getStatistics();
            stats.clear();
            load(ben, ids).andExpect(jsonPath("$", hasSize(10))).andExpect(jsonPath("$[0].likeCount").value(1));
            assertThat(stats.getPrepareStatementCount()).isEqualTo(2);
        }
    }

    @Nested
    class Likes {
        @Test
        void toggleAndNotifyOnce() throws Exception {
            token(anna);
            befriend(anna, ben);
            Photo p = photo(anna, place(anna), PhotoVisibility.PUBLIC);
            for (int likes : new int[]{1, 0, 1}) {
                toggle(ben, p).andExpect(status().isOk());
                load(ben, p.getId()).andExpect(jsonPath("$[0].likeCount").value(likes));
            }
            toggle(anna, p).andExpect(status().isOk()); // eigenes Foto: kein Push
            toggle(cleo, p).andExpect(status().isOk());
            verify(fcm, times(1)).sendPhotoLikedNotification(eq("token-anna"), eq(p.getId()), argThat(u -> u.getId().equals(ben.getId())));
            verify(fcm, times(1)).sendPhotoLikedNotification(eq("token-anna"), eq(p.getId()), argThat(u -> u.getId().equals(cleo.getId())));
            verifyNoMoreInteractions(fcm);
            assertThat(jdbc.queryForObject("SELECT interaction_score FROM friendships", Integer.class)).isEqualTo(2);
        }

        @Test
        void onlyVisiblePhotos() throws Exception {
            toggle(ben, photo(anna, null, PhotoVisibility.FRIENDS)).andExpect(status().isNotFound());
            mvc.perform(post(P + "/" + UUID.randomUUID() + "/toggle-like").with(user(ben))).andExpect(status().isNotFound());
        }

        private ResultActions toggle(User as, Photo p) throws Exception {
            return mvc.perform(post(P + "/" + p.getId() + "/toggle-like").with(user(as)));
        }
    }

    @Nested
    class Delete {
        @Test
        void removesPhotoWithEverythingAttached() throws Exception {
            CustomPlace spot = place(anna);
            Photo p = photo(ben, spot, PhotoVisibility.VISIBLE_TO_ALL, x -> {
                x.setRecipientsOnly(true);
                x.getRecipientIds().add(cleo.getId());
            });
            complete(challenge(spot), ben, p);
            mvc.perform(post(P + "/" + p.getId() + "/toggle-like").with(user(anna))).andExpect(status().isOk());
            del(anna, p.getId()).andExpect(status().isForbidden());
            verify(gcs, never()).deleteFile(any(), any());
            del(ben, p.getId()).andExpect(status().isNoContent());
            verify(gcs).deleteFile(BUCKET, "photo.jpg");
            for (String table : List.of("photos", "photo_likes", "photo_recipients", "photo_like_notifications", "challenge_completions")) {
                assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class)).as(table).isZero();
            }
            del(ben, p.getId()).andExpect(status().isNotFound());
        }

        private ResultActions del(User as, UUID id) throws Exception {
            return mvc.perform(delete(P + "/" + id).with(user(as)));
        }
    }

    @Test
    void requiresLogin() throws Exception {
        mvc.perform(post(P + "/batch").contentType("application/json").content("[]")).andExpect(status().isForbidden());
    }

    // --- Helfer ---

    private ResultActions load(User as, UUID... ids) throws Exception {
        return mvc.perform(post(P + "/batch").contentType("application/json")
                .content(Stream.of(ids).map(i -> "\"" + i + "\"").collect(Collectors.joining(",", "[", "]"))).with(user(as)));
    }

    private void sees(User as, Photo p, boolean visible) throws Exception {
        load(as, p.getId()).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(visible ? 1 : 0)));
    }

    private void expire(Photo p) {
        jdbc.update("UPDATE photos SET expires_at = now() - interval '1 minute' WHERE id = ?", p.getId());
    }

    private void token(User u) {
        u.setFcmToken("token-" + u.getUsername());
        users.save(u);
    }

    private GooglePlace google(int radius) {
        GooglePlace g = new GooglePlace();
        g.setGooglePlaceId("g" + radius);
        g.setName("g" + radius);
        g.setLocation(point());
        g.setRadiusMeters(radius);
        return googlePlaces.save(g);
    }
}
