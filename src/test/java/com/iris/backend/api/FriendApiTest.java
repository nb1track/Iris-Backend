package com.iris.backend.api;

import com.iris.backend.model.CustomPlace;
import com.iris.backend.model.Friendship;
import com.iris.backend.model.GooglePlace;
import com.iris.backend.model.User;
import com.iris.backend.model.enums.FriendshipStatus;
import com.iris.backend.repository.FriendshipRepository;
import com.iris.backend.repository.GooglePlaceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Alle Requests des FriendshipController. */
class FriendApiTest extends AbstractApiTest {

    private static final String F = "/api/v1/friends";

    @Autowired FriendshipRepository friendships;
    @Autowired GooglePlaceRepository googlePlaces;

    @BeforeEach
    void online() {
        for (User u : List.of(anna, ben, cleo)) online(u, LAT, LON);
    }

    @Nested
    class Requests {
        @Test
        void sendAndAccept() throws Exception {
            request(anna, ben).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
            verify(fcm).sendFriendNotification(eq("token-ben"), eq("FRIEND_REQUEST"), any());
            as(ben, get(F + "/requests/pending")).andExpect(jsonPath("$[*].requesterUsername", contains("anna")))
                    .andExpect(jsonPath("$[0].senderProfileImageUrl").value("signed:iris-profile-images-prod/anna.jpg"));
            as(anna, get(F + "/requests/pending")).andExpect(jsonPath("$", hasSize(0)));
            as(anna, get(F + "/requests/sent")).andExpect(jsonPath("$[*].addressee.username", contains("ben")));
            as(anna, get(F)).andExpect(jsonPath("$", hasSize(0)));

            accept(ben, only()).andExpect(status().isOk());
            verify(fcm).sendFriendNotification(eq("token-anna"), eq("FRIEND_ACCEPTED"), any());
            as(anna, get(F)).andExpect(jsonPath("$[*].username", contains("ben")));
            as(ben, get(F)).andExpect(jsonPath("$[*].username", contains("anna")));
        }

        @Test
        void mutualRequestsBecomeFriendsImmediately() throws Exception {
            request(anna, ben);
            request(ben, anna).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACCEPTED"));
            assertThat(friendships.count()).isEqualTo(1);
        }

        @Test
        void invalidRequests() throws Exception {
            request(anna, anna).andExpect(status().isBadRequest());
            as(anna, json(post(F + "/request"), "{}")).andExpect(status().isBadRequest());
            as(anna, json(post(F + "/request"), "{\"addresseeId\":\"" + UUID.randomUUID() + "\"}")).andExpect(status().isNotFound());
            request(anna, ben);
            request(anna, ben).andExpect(status().isConflict());
            accept(ben, only());
            request(anna, ben).andExpect(status().isConflict());
            request(ben, anna).andExpect(status().isConflict());
        }

        @Test
        void onlyTheAddresseeMayAnswer() throws Exception {
            request(anna, ben);
            UUID id = only();
            accept(cleo, id).andExpect(status().isNotFound());
            reject(cleo, id).andExpect(status().isNotFound());
            cancel(cleo, id).andExpect(status().isNotFound());
            accept(anna, id).andExpect(status().isForbidden());
            reject(anna, id).andExpect(status().isForbidden());
            cancel(ben, id).andExpect(status().isNotFound());
            assertThat(friendships.findAll().get(0).getStatus()).isEqualTo(FriendshipStatus.PENDING);
        }

        @Test
        void rejectAndCancelRemoveTheRequest() throws Exception {
            request(anna, ben);
            reject(ben, only()).andExpect(status().isOk());
            request(anna, ben);
            cancel(anna, only()).andExpect(status().isNoContent());
            assertThat(friendships.count()).isZero();
        }

        @Test
        void rejectOrCancelDoNotEndAFriendship() throws Exception {
            befriend(anna, ben);
            for (User u : List.of(anna, ben)) {
                reject(u, only()).andExpect(status().isNotFound());
                cancel(u, only()).andExpect(status().isNotFound());
                accept(u, only()).andExpect(status().isNotFound());
            }
            assertThat(friendships.count()).isEqualTo(1);
        }

        private ResultActions request(User from, User to) throws Exception {
            return as(from, json(post(F + "/request"), "{\"addresseeId\":\"" + to.getId() + "\"}"));
        }

        private ResultActions accept(User u, UUID id) throws Exception {
            return as(u, json(post(F + "/accept"), "{\"friendshipId\":\"" + id + "\"}"));
        }

        private ResultActions reject(User u, UUID id) throws Exception {
            return as(u, json(post(F + "/reject"), "{\"friendshipId\":\"" + id + "\"}"));
        }

        private ResultActions cancel(User u, UUID id) throws Exception {
            return as(u, delete(F + "/requests/" + id));
        }
    }

    @Nested
    class FriendList {
        @Test
        void sortedByInteraction() throws Exception {
            User dora = newUser("dora");
            score(ben, 2, OffsetDateTime.now());
            score(cleo, 10, OffsetDateTime.now().minusDays(5));
            score(dora, 10, OffsetDateTime.now());
            for (String path : List.of("", "/share-list")) {
                as(anna, get(F + path)).andExpect(jsonPath("$[*].username", contains("dora", "cleo", "ben")))
                        .andExpect(jsonPath("$[0].profileImageUrl").value("signed:iris-profile-images-prod/dora.jpg"));
            }
        }

        @Test
        void oneQueryForAnyNumberOfFriends() throws Exception {
            for (int i = 0; i < 8; i++) befriend(anna, newUser("f" + i));
            assertThat(queries(F)).isEqualTo(1);
        }

        @Test
        void removeFriend() throws Exception {
            befriend(anna, ben);
            as(cleo, delete(F + "/" + ben.getId())).andExpect(status().isNotFound());
            as(ben, delete(F + "/" + anna.getId())).andExpect(status().isNoContent());
            assertThat(friendships.count()).isZero();
        }

        @Test
        void requiresLogin() throws Exception {
            mvc.perform(get(F)).andExpect(status().isForbidden());
        }

        private void score(User friend, int score, OffsetDateTime last) {
            Friendship f = new Friendship();
            f.setUserOne(anna);
            f.setUserTwo(friend);
            f.setActionUser(anna);
            f.setStatus(FriendshipStatus.ACCEPTED);
            f.setInteractionScore(score);
            f.setLastInteractedAt(last);
            persist(f);
        }
    }

    @Nested
    class Blocking {
        @Test
        void endsFriendshipAndHidesBothFromEachOther() throws Exception {
            befriend(anna, ben);
            as(anna, put(F + "/blocks/" + ben.getId())).andExpect(status().isNoContent());
            as(anna, put(F + "/blocks/" + ben.getId())).andExpect(status().isNoContent());
            as(anna, get(F + "/blocks")).andExpect(jsonPath("$[*].username", contains("ben")));
            as(ben, get(F + "/blocks")).andExpect(jsonPath("$", hasSize(0)));
            assertThat(friendships.count()).isZero();

            for (User[] p : new User[][]{{anna, ben}, {ben, anna}}) {
                as(p[0], json(post(F + "/request"), "{\"addresseeId\":\"" + p[1].getId() + "\"}")).andExpect(status().isNotFound());
                as(p[0], get("/api/v1/search/users?query=" + p[1].getUsername())).andExpect(jsonPath("$.content", hasSize(0)));
                as(p[0], get("/api/v1/users/nearby?latitude=" + LAT + "&longitude=" + LON)).andExpect(jsonPath("$[*].username", contains("cleo")));
            }

            as(ben, delete(F + "/blocks/" + anna.getId())).andExpect(status().isNoContent()); // hilft dem Blockierten nicht
            as(ben, get("/api/v1/search/users?query=anna")).andExpect(jsonPath("$.content", hasSize(0)));
            as(anna, delete(F + "/blocks/" + ben.getId())).andExpect(status().isNoContent());
            as(ben, get("/api/v1/search/users?query=anna")).andExpect(jsonPath("$.content", hasSize(1)));
        }

        @Test
        void invalidTargets() throws Exception {
            as(anna, put(F + "/blocks/" + anna.getId())).andExpect(status().isBadRequest());
            as(anna, put(F + "/blocks/" + UUID.randomUUID())).andExpect(status().isNotFound());
        }
    }

    @Nested
    class Locations {
        @Test
        void switchHidesLocationEverywhere() throws Exception {
            befriend(anna, ben);
            CustomPlace spot = place(cleo);
            List<String> paths = List.of(F + "/at-spots", F + "/at-place?customPlaceId=" + spot.getId(),
                    F + "/nearby?latitude=" + LAT + "&longitude=" + LON);
            for (String p : paths) as(anna, get(p)).andExpect(jsonPath("$", hasSize(1)));

            as(ben, get(F + "/location-sharing")).andExpect(jsonPath("$.enabled").value(true));
            as(ben, json(put(F + "/location-sharing"), "{\"enabled\":false}")).andExpect(status().isNoContent());
            as(ben, get(F + "/location-sharing")).andExpect(jsonPath("$.enabled").value(false));

            for (String p : paths) as(anna, get(p)).andExpect(jsonPath("$", hasSize(0)));
            as(cleo, get("/api/v1/users/nearby?latitude=" + LAT + "&longitude=" + LON)).andExpect(jsonPath("$[*].username", contains("anna")));
            as(ben, json(put(F + "/location-sharing"), "{}")).andExpect(status().isBadRequest());
        }

        @Test
        void atSpotsGroupsFriendsByPlace() throws Exception {
            befriend(anna, ben);
            befriend(anna, cleo);
            google("Café", 100);
            place(cleo); // "Spot"
            place(cleo, x -> x.setExpiresAt(OffsetDateTime.now().minusHours(1)));
            as(anna, get(F + "/at-spots")).andExpect(jsonPath("$[*].spotInfo.name", contains("Café", "Spot")))
                    .andExpect(jsonPath("$[0].friendsAtSpot", hasSize(2))).andExpect(jsonPath("$[1].friendsAtSpot", hasSize(2)));
            as(newUser("fremd"), get(F + "/at-spots")).andExpect(jsonPath("$", hasSize(0)));
        }

        @Test
        void atSpotsQueryCountIsConstant() throws Exception {
            for (int i = 0; i < 5; i++) {
                User u = newUser("f" + i);
                online(u, LAT, LON);
                befriend(anna, u);
                place(u);
                google("g" + i, 100);
            }
            assertThat(queries(F + "/at-spots")).isLessThanOrEqualTo(7);
        }

        @Test
        void oldLocationsDoNotCount() throws Exception {
            befriend(anna, ben);
            place(cleo);
            jdbc.update("UPDATE users SET last_location_updated_at = now() - interval '6 minutes'");
            as(anna, get(F + "/at-spots")).andExpect(jsonPath("$", hasSize(0)));
        }

        @Test
        void atPlaceUsesRadiusOfThePlace() throws Exception {
            befriend(anna, ben);
            online(ben, LAT + 0.0027, LON); // ca. 300 m
            as(anna, get(F + "/at-place?googlePlaceId=" + google("Café", 100).getId())).andExpect(jsonPath("$", hasSize(0)));
            as(anna, get(F + "/at-place?googlePlaceId=" + google("Flughafen", 1000).getId())).andExpect(jsonPath("$", hasSize(1)));
        }

        @Test
        void invalidParameters() throws Exception {
            as(anna, get(F + "/at-place")).andExpect(status().isBadRequest());
            as(anna, get(F + "/at-place?googlePlaceId=1&customPlaceId=" + UUID.randomUUID())).andExpect(status().isBadRequest());
            as(anna, get(F + "/at-place?googlePlaceId=999999")).andExpect(status().isNotFound());
            as(anna, get(F + "/nearby?latitude=91&longitude=0")).andExpect(status().isBadRequest());
        }

        @Test
        void refreshSendsMyIdInsteadOfMyTokenAndSkipsHiddenFriends() throws Exception {
            befriend(anna, ben);
            befriend(anna, cleo);
            jdbc.update("UPDATE users SET location_sharing = false WHERE username = 'cleo'");
            as(anna, post(F + "/refresh-locations")).andExpect(status().isOk());
            verify(fcm).sendLocationRefreshRequest(List.of("token-ben"), anna.getId());
            for (int i = 0; i < 5; i++) as(anna, post(F + "/refresh-locations")).andExpect(status().isOk());
            as(anna, post(F + "/refresh-locations")).andExpect(status().isTooManyRequests());
        }

        @Test
        void reportGoesOnlyToFriends() throws Exception {
            report(ben, anna).andExpect(status().isForbidden());
            friendship(anna, ben, FriendshipStatus.PENDING);
            report(ben, anna).andExpect(status().isForbidden());
            jdbc.update("UPDATE friendships SET status = 'ACCEPTED'");
            report(ben, anna).andExpect(status().isOk());
            verify(fcm, times(1)).sendLocationRefreshResponse(eq("token-anna"), argThat(u -> u.getId().equals(ben.getId())), eq(LAT), eq(LON), any());
            jdbc.update("UPDATE users SET location_sharing = false WHERE username = 'ben'");
            report(ben, anna).andExpect(status().isConflict());
            as(ben, json(post(F + "/report-location"), "{\"latitude\":1,\"longitude\":1}")).andExpect(status().isBadRequest());
        }

        private ResultActions report(User from, User to) throws Exception {
            return as(from, json(post(F + "/report-location"),
                    "{\"latitude\":" + LAT + ",\"longitude\":" + LON + ",\"targetUserId\":\"" + to.getId() + "\"}"));
        }
    }

    @Nested
    class Ping {
        @Test
        void oncePerMinuteAndFriend() throws Exception {
            befriend(anna, ben);
            befriend(anna, cleo);
            ping(anna, ben).andExpect(status().isOk());
            ping(anna, ben).andExpect(status().isTooManyRequests());
            ping(anna, cleo).andExpect(status().isOk());
            ping(ben, anna).andExpect(status().isOk());
            verify(fcm, times(1)).sendPingNotification(eq("token-ben"), any(), eq("signed:iris-profile-images-prod/anna.jpg"));
        }

        @Test
        void countsAsInteraction() throws Exception {
            befriend(anna, ben);
            ping(anna, ben).andExpect(status().isOk());
            Friendship f = friendships.findAll().get(0);
            assertThat(f.getInteractionScore()).isEqualTo(1);
            assertThat(f.getLastInteractedAt()).isNotNull();
        }

        @Test
        void onlyReachableFriends() throws Exception {
            ping(anna, ben).andExpect(status().isForbidden());
            befriend(anna, ben);
            jdbc.update("UPDATE users SET fcm_token = null WHERE username = 'ben'");
            ping(anna, ben).andExpect(status().isConflict());
            verifyNoInteractions(fcm);
        }

        private ResultActions ping(User from, User to) throws Exception {
            return as(from, json(post(F + "/ping"), "{\"targetUserId\":\"" + to.getId() + "\"}"));
        }
    }

    // --- Helfer ---

    private ResultActions as(User u, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(user(u)));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType("application/json").content(body);
    }

    private long queries(String path) throws Exception {
        var stats = emf.unwrap(org.hibernate.SessionFactory.class).getStatistics();
        stats.clear();
        as(anna, get(path)).andExpect(status().isOk()).andExpect(jsonPath("$[0]").exists());
        return stats.getPrepareStatementCount();
    }

    private UUID only() {
        return friendships.findAll().get(0).getId();
    }

    private void online(User u, double lat, double lon) {
        u.setLastLocation(GEO.createPoint(new Coordinate(lon, lat)));
        u.setLastLocationUpdatedAt(OffsetDateTime.now());
        u.setFcmToken("token-" + u.getUsername());
        users.save(u);
    }

    private GooglePlace google(String name, int radius) {
        GooglePlace g = new GooglePlace();
        g.setGooglePlaceId(name);
        g.setName(name);
        g.setLocation(point());
        g.setRadiusMeters(radius);
        return googlePlaces.save(g);
    }
}
