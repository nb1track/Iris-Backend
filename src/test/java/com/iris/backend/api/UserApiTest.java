package com.iris.backend.api;

import com.google.firebase.auth.FirebaseToken;
import com.iris.backend.model.CustomPlace;
import com.iris.backend.model.GooglePlace;
import com.iris.backend.model.Photo;
import com.iris.backend.model.User;
import com.iris.backend.model.enums.FriendshipStatus;
import com.iris.backend.model.enums.PhotoVisibility;
import com.iris.backend.repository.GooglePlaceRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Alle Requests von UserController und SearchController. */
class UserApiTest extends AbstractApiTest {

    private static final String U = "/api/v1/users";
    private static final String PROFILES = "iris-profile-images-prod";
    private static final double METER = 1 / 111_195.0; // in Breitengraden

    @Autowired GooglePlaceRepository googlePlaces;

    @Nested
    class SignUp {
        @Test
        void createsUserWithVerifiedPhoneNumber() throws Exception {
            login("neu", "+41790000000", "neu@test.ch");
            when(gcs.uploadProfileImage(any())).thenReturn("bild.jpg");
            signUp("Dora.1_ü", ",\"phoneNumber\":\"+1gelogen\",\"base64Image\":\"data:image/png;base64,AQID\"").andExpect(status().isCreated())
                    .andExpect(jsonPath("$.username").value("Dora.1_ü"))
                    .andExpect(jsonPath("$.profileImageUrl").value("signed:" + PROFILES + "/bild.jpg"));
            User u = users.findByFirebaseUid("neu").orElseThrow();
            assertThat(u.getPhoneNumber()).isEqualTo("+41790000000");
            assertThat(u.getEmail()).isEqualTo("neu@test.ch");
            verify(gcs).uploadProfileImage(new byte[]{1, 2, 3});
            signUp("nochmal", "").andExpect(status().isConflict());
        }

        @Test
        void worksWithoutEmailAndDespiteBrokenImage() throws Exception {
            login("neu", "+41790000000", null);
            when(gcs.uploadProfileImage(any())).thenThrow(new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
            signUp("dora", ",\"base64Image\":\"AQID\"").andExpect(status().isCreated()).andExpect(jsonPath("$.profileImageUrl").value(nullValue()));
            login("neu2", "+41790000001", null);
            signUp("emil", ",\"base64Image\":\"%%%\"").andExpect(status().isCreated());
        }

        @Test
        void phoneNumberMustBeVerifiedAndNotBlocked() throws Exception {
            login("neu", null, "neu@test.ch");
            signUp("dora", ",\"phoneNumber\":\"+41790000000\"").andExpect(status().isForbidden());
            block("+41790000000");
            login("neu", "+41790000000", "neu@test.ch");
            signUp("dora", "").andExpect(status().isForbidden());
            assertThat(users.count()).isEqualTo(3);
        }

        @Test
        void usernameAndEmailMustBeFree() throws Exception {
            login("neu", "+41790000000", "neu@test.ch");
            signUp("ANNA", "").andExpect(status().isConflict());
            login("neu", "+41790000000", "anna@test.ch");
            when(gcs.uploadProfileImage(any())).thenReturn("bild.jpg");
            signUp("dora", ",\"base64Image\":\"AQID\"").andExpect(status().isConflict());
            verify(gcs).deleteFile(PROFILES, "bild.jpg");
        }

        @Test
        void invalidUsernames() throws Exception {
            login("neu", "+41790000000", "neu@test.ch");
            for (String bad : List.of("", "ab", "a".repeat(31), "mit leer", "a-b-c", "a@b.ch")) {
                assertThat(signUp(bad, "").andReturn().getResponse().getStatus()).as(bad).isEqualTo(400);
            }
        }

        @Test
        void invalidToken() throws Exception {
            when(firebase.verify(any())).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
            signUp("dora", "").andExpect(status().isUnauthorized());
        }

        @Test
        void checkAllowedIsLimitedPerIp() throws Exception {
            block("+41791111111");
            check("+41790000000", "1.1.1.1").andExpect(content().string("true"));
            check("+41791111111", "1.1.1.1").andExpect(content().string("false"));
            check("", "1.1.1.1").andExpect(content().string("false"));
            int limited = 0;
            for (int i = 0; i < 25; i++) if (check("+4179", "gefälscht" + i + ", 2.2.2.2").andReturn().getResponse().getStatus() == 429) limited++;
            assertThat(limited).isEqualTo(5);
            check("+4179", "3.3.3.3").andExpect(status().isOk());
        }

        private ResultActions check(String number, String ip) throws Exception {
            return mvc.perform(post(U + "/checkAllowed").header("X-Forwarded-For", ip).contentType("application/json")
                    .content("{\"phoneNumber\":\"" + number + "\"}"));
        }

        private ResultActions signUp(String username, String more) throws Exception {
            return mvc.perform(post(U + "/signup").header("Authorization", "Bearer x").contentType("application/json; charset=utf-8")
                    .content("{\"username\":\"" + username + "\",\"firstname\":\"V\",\"lastname\":\"N\"" + more + "}"));
        }

        private void block(String number) {
            jdbc.update("INSERT INTO blocked_numbers (id, phone_number, blocked_at) VALUES (gen_random_uuid(), ?, now())", number);
        }
    }

    @Nested
    class Profile {
        @Test
        void tokenLogsIn() throws Exception {
            login("anna", null, null);
            mvc.perform(get(U + "/me").header("Authorization", "Bearer x")).andExpect(status().isOk()).andExpect(jsonPath("$.username").value("anna"));
            login("unbekannt", null, null);
            mvc.perform(get(U + "/me").header("Authorization", "Bearer x")).andExpect(status().isForbidden());
            mvc.perform(get(U + "/me")).andExpect(status().isForbidden());
        }

        @Test
        void changeNames() throws Exception {
            change("{\"username\":\"Anna_neu\",\"firstname\":\" Anna \"}").andExpect(status().isOk())
                    .andExpect(jsonPath("$.username").value("Anna_neu")).andExpect(jsonPath("$.firstname").value("Anna"));
            change("{\"lastname\":\"Muster\"}").andExpect(jsonPath("$.username").value("Anna_neu")).andExpect(jsonPath("$.lastname").value("Muster"));
            change("{\"username\":\"ANNA_neu\"}").andExpect(status().isOk());
            change("{\"username\":\"BEN\"}").andExpect(status().isConflict());
            change("{\"username\":\"x\"}").andExpect(status().isBadRequest());
            change("{\"firstname\":\"  \"}").andExpect(status().isBadRequest());
            assertThat(reload(anna).getUsername()).isEqualTo("ANNA_neu");
        }

        @Test
        void newImageReplacesOld() throws Exception {
            when(gcs.uploadProfileImage(any())).thenReturn("neu.png");
            image().andExpect(status().isOk()).andExpect(jsonPath("$.profileImageUrl").value("signed:" + PROFILES + "/neu.png"));
            verify(gcs).deleteFile(PROFILES, "anna.jpg");
            assertThat(reload(anna).getProfileImageUrl()).isEqualTo("neu.png");
        }

        @Test
        void invalidImageKeepsOld() throws Exception {
            when(gcs.uploadProfileImage(any())).thenThrow(new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
            image().andExpect(status().isUnsupportedMediaType());
            verify(gcs, never()).deleteFile(any(), any());
            assertThat(reload(anna).getProfileImageUrl()).isEqualTo("anna.jpg");
        }

        @Test
        void locationAndTokenChangeOnlyTheirFields() throws Exception {
            jdbc.update("UPDATE users SET location_sharing = false, fcm_token = 'handy' WHERE username = 'ben'");
            // anna ist hier absichtlich ein veraltetes Objekt
            jdbc.update("UPDATE users SET firstname = 'Neu' WHERE username = 'anna'");
            as(anna, json(put(U + "/me/location"), "{\"latitude\":1,\"longitude\":2}")).andExpect(status().isOk());
            as(anna, json(put(U + "/me/fcm-token"), "{\"token\":\"handy\"}")).andExpect(status().isOk());
            User a = reload(anna);
            assertThat(a.getFirstname()).isEqualTo("Neu");
            assertThat(a.getLastLocation().getX()).isEqualTo(2);
            assertThat(a.getLastLocationUpdatedAt()).isNotNull();
            assertThat(a.getFcmToken()).isEqualTo("handy");
            assertThat(reload(ben).getFcmToken()).isNull(); // gleiches Handy, jetzt gehört es anna
            for (String bad : List.of("{}", "{\"latitude\":91,\"longitude\":2}", "{\"latitude\":1,\"longitude\":181}")) {
                as(anna, json(put(U + "/me/location"), bad)).andExpect(status().isBadRequest());
            }
            as(anna, json(put(U + "/me/fcm-token"), "{}")).andExpect(status().isBadRequest());
        }

        @Test
        void exportContainsEverything() throws Exception {
            befriend(anna, ben);
            friendship(anna, cleo, FriendshipStatus.PENDING);
            photo(anna, null, PhotoVisibility.FRIENDS);
            jdbc.update("UPDATE users SET firstname = 'A', phone_number = '+41' WHERE username = 'anna'");
            as(reload(anna), get(U + "/me/export")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.firstname").value("A")).andExpect(jsonPath("$.phoneNumber").value("+41"))
                    .andExpect(jsonPath("$.email").value("anna@test.ch")).andExpect(jsonPath("$.lastLatitude").value(LAT))
                    .andExpect(jsonPath("$.uploadedPhotos[0].storageUrl").value("signed:iris-photos-prod/photo.jpg"))
                    .andExpect(jsonPath("$.friends[*].friendUsername", contains("ben")));
        }

        private ResultActions change(String body) throws Exception {
            return as(anna, json(patch(U + "/me"), body));
        }

        private ResultActions image() throws Exception {
            return mvc.perform(multipart(U + "/me/profile-image").file(new MockMultipartFile("file", "a.jpg", "image/jpeg", new byte[]{1})).with(user(anna)));
        }
    }

    @Nested
    class Delete {
        @Test
        void removesAccountWithEverything() throws Exception {
            CustomPlace mine = place(anna, x -> x.setCoverImageUrl("mein-cover.jpg"));
            CustomPlace createdOnly = place(anna, x -> x.setOwner(ben));
            Photo own = photo(anna, createdOnly, PhotoVisibility.VISIBLE_TO_ALL, x -> {
                x.setStorageUrl("meins.jpg");
                x.setRecipientsOnly(true);
                x.getRecipientIds().add(ben.getId());
            });
            Photo foreign = photo(ben, mine, PhotoVisibility.VISIBLE_TO_ALL, x -> {
                x.setRecipientsOnly(true);
                x.getRecipientIds().add(anna.getId());
                x.setStorageUrl("fremd.jpg");
            });
            var myChallenge = challenge(mine);
            var bensChallenge = challenge(createdOnly);
            join(myChallenge, ben);
            join(bensChallenge, anna);
            complete(myChallenge, ben, foreign);
            complete(bensChallenge, anna, own);
            befriend(anna, ben);
            friendship(cleo, anna, FriendshipStatus.PENDING);
            mvc.perform(post("/api/v1/photos/" + own.getId() + "/toggle-like").with(user(ben))).andExpect(status().isOk());
            mvc.perform(post("/api/v1/photos/" + foreign.getId() + "/toggle-like").with(user(anna))).andExpect(status().isOk());
            jdbc.update("INSERT INTO user_blocks (blocker_id, blocked_id, created_at) VALUES (?, ?, now())", cleo.getId(), anna.getId());
            jdbc.update("INSERT INTO custom_place_access (custom_place_id, user_id, status, attempts, attempts_since, created_at) VALUES (?, ?, 'GRANTED', 0, now(), now())",
                    createdOnly.getId(), anna.getId());

            as(anna, delete(U + "/me")).andExpect(status().isNoContent());

            assertThat(users.findAll()).extracting(User::getUsername).containsExactlyInAnyOrder("ben", "cleo");
            assertThat(places.findAll()).extracting(CustomPlace::getId).containsExactly(createdOnly.getId());
            assertThat(photos.findAll()).extracting(Photo::getId).containsExactly(foreign.getId());
            for (String table : List.of("photo_likes", "photo_recipients", "photo_like_notifications", "friendships", "user_blocks",
                    "custom_place_access", "challenge_participants", "challenge_completions")) {
                assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class)).as(table).isZero();
            }
            verify(gcs).deleteFile("iris-photos-prod", "meins.jpg");
            verify(gcs).deleteFile("iris-photos-prod", "mein-cover.jpg");
            verify(gcs).deleteFile(PROFILES, "anna.jpg");
            verify(gcs, never()).deleteFile("iris-photos-prod", "fremd.jpg");
            verify(firebase).deleteLogin("anna");
        }

        @Test
        void nothingIsLostIfTheDatabaseFails() throws Exception {
            photo(anna, null, PhotoVisibility.FRIENDS);
            jdbc.execute("CREATE TABLE sperre (id uuid REFERENCES users (id))");
            try {
                jdbc.update("INSERT INTO sperre VALUES (?)", anna.getId());
                assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> as(anna, delete(U + "/me")))).isNotNull();
                assertThat(photos.count()).isEqualTo(1);
                verify(gcs, never()).deleteFile(any(), any());
                verify(firebase, never()).deleteLogin(any());
            } finally {
                jdbc.execute("DROP TABLE sperre");
            }
        }
    }

    @Nested
    class Nearby {
        @Test
        void withoutAPlaceTheSmallCirclesMustOverlap() throws Exception {
            online(anna, 0);
            online(ben, 90);
            online(cleo, 110);
            nearby().andExpect(jsonPath("$[*].username", contains("ben")));
        }

        @Test
        void atAPlaceItsRadiusCounts() throws Exception {
            online(anna, -100);
            online(ben, 900);
            online(cleo, 1100);
            nearby().andExpect(jsonPath("$", hasSize(0)));
            google(1000); // z.B. Flughafen, reicht mit dem eigenen Kreis bis 1050 m
            nearby().andExpect(jsonPath("$[*].username", contains("ben")));
        }

        @Test
        void aPlaceOneIsNotAtDoesNotCount() throws Exception {
            online(anna, 200);
            online(ben, 0);
            google(40);
            nearby().andExpect(jsonPath("$", hasSize(0)));
        }

        @Test
        void irisSpotsCountWhileTheyRun() throws Exception {
            online(anna, -100);
            online(ben, 100);
            place(cleo, x -> x.setExpiresAt(OffsetDateTime.now().minusMinutes(1)));
            nearby().andExpect(jsonPath("$", hasSize(0)));
            place(cleo);
            nearby().andExpect(jsonPath("$[*].username", contains("ben")));
        }

        @Test
        void onlyStrangersWithFreshLocationNearestFirst() throws Exception {
            online(anna, 0);
            online(ben, 50);
            online(cleo, 10);
            nearby().andExpect(jsonPath("$[*].username", contains("cleo", "ben")));
            friendship(anna, cleo, FriendshipStatus.PENDING);
            nearby().andExpect(jsonPath("$[*].username", contains("ben")));
            jdbc.update("UPDATE users SET last_location_updated_at = now() - interval '6 minutes' WHERE username = 'ben'");
            nearby().andExpect(jsonPath("$", hasSize(0)));
            online(ben, 50);
            jdbc.update("UPDATE users SET last_location_updated_at = now() - interval '6 minutes' WHERE username = 'anna'");
            nearby().andExpect(jsonPath("$", hasSize(0)));
        }

        @Test
        void coordinatesInTheRequestAreIgnored() throws Exception {
            online(anna, 5000);
            online(ben, 0);
            as(anna, get(U + "/nearby?latitude=" + LAT + "&longitude=" + LON + "&radius=9999999")).andExpect(jsonPath("$", hasSize(0)));
        }

        private ResultActions nearby() throws Exception {
            return as(anna, get(U + "/nearby")).andExpect(status().isOk());
        }

        private void online(User u, int metersNorth) {
            u.setLastLocation(GEO.createPoint(new Coordinate(LON, LAT + metersNorth * METER)));
            u.setLastLocationUpdatedAt(OffsetDateTime.now());
            users.save(u);
        }

        private void google(int radius) {
            GooglePlace g = new GooglePlace();
            g.setGooglePlaceId("g");
            g.setName("g");
            g.setLocation(point());
            g.setRadiusMeters(radius);
            googlePlaces.save(g);
        }
    }

    @Nested
    class Search {
        @Test
        void bestMatchesFirst() throws Exception {
            for (String n : List.of("xbenx", "Bennox", "benno")) newUser(n);
            search("query=BEN").andExpect(status().isOk()).andExpect(jsonPath("$.content[*].username", contains("ben", "benno", "Bennox", "xbenx")));
        }

        @Test
        void wildcardsAreLiteral() throws Exception {
            newUser("a_b");
            search("query=_").andExpect(jsonPath("$.content[*].username", contains("a_b")));
            search("query=!").andExpect(jsonPath("$.content", hasSize(0)));
        }

        @Test
        void pagesAreLimitedAndSortIsIgnored() throws Exception {
            for (int i = 0; i < 55; i++) newUser("user" + i);
            search("query=user&size=1000&sort=email,desc&sort=quatsch").andExpect(jsonPath("$.content", hasSize(50)));
            search("query=user&size=50&page=1").andExpect(jsonPath("$.content", hasSize(5)));
            search("query=user&page=-1").andExpect(status().isBadRequest());
            search("query=").andExpect(status().isBadRequest());
        }

        private ResultActions search(String params) throws Exception {
            return as(anna, get("/api/v1/search/users?" + params));
        }
    }

    // --- Helfer ---

    private void login(String uid, String phone, String email) {
        FirebaseToken token = mock(FirebaseToken.class);
        when(token.getUid()).thenReturn(uid);
        when(token.getEmail()).thenReturn(email);
        when(token.getClaims()).thenReturn(phone == null ? Map.of() : Map.of("phone_number", phone));
        when(firebase.verify("Bearer x")).thenReturn(token);
    }

    private User reload(User u) {
        return users.findById(u.getId()).orElseThrow();
    }

    private ResultActions as(User u, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(user(u)));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType("application/json").content(body);
    }
}
