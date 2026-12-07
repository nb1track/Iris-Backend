package com.iris.backend.api;

import com.iris.backend.model.*;
import com.iris.backend.model.enums.FriendshipStatus;
import com.iris.backend.model.enums.PhotoVisibility;
import com.iris.backend.model.enums.PlaceAccessType;
import com.iris.backend.repository.*;
import com.iris.backend.service.FcmService;
import com.iris.backend.service.GcsStorageService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.PrecisionModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Testet alle Requests des CustomPlaceController Ende-zu-Ende:
 * HTTP -> Security -> Service -> echtes PostGIS. Nur GCS und FCM sind Mocks.
 */
@SpringBootTest(properties = {
        "spring.cloud.gcp.core.enabled=false",
        "spring.cloud.gcp.storage.enabled=false",
        "spring.cloud.gcp.firestore.enabled=false",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CustomPlaceApiTest {

    private static final String URL = "/api/v1/custom-places";
    private static final double LAT = 46.9480, LON = 7.4474;
    private static final GeometryFactory GEO = new GeometryFactory(new PrecisionModel(), 4326);

    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", AbstractRepositoryTest.postgisContainer::getJdbcUrl);
        r.add("spring.datasource.username", AbstractRepositoryTest.postgisContainer::getUsername);
        r.add("spring.datasource.password", AbstractRepositoryTest.postgisContainer::getPassword);
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;
    @Autowired EntityManager em;
    @Autowired EntityManagerFactory emf;
    @Autowired UserRepository users;
    @Autowired CustomPlaceRepository places;
    @Autowired PhotoRepository photos;
    @Autowired ChallengeParticipantRepository participants;
    @MockBean GcsStorageService gcs;
    @MockBean FcmService fcm;

    User anna, ben, cleo;

    @BeforeEach
    void setUp() throws Exception {
        jdbc.execute("TRUNCATE users, custom_place_access, custom_places, google_places, photos, photo_likes, friendships, "
                + "challenge_definitions, custom_place_challenges, challenge_participants, challenge_completions CASCADE");
        anna = newUser("anna");
        ben = newUser("ben");
        cleo = newUser("cleo");
        when(gcs.uploadPhoto(any())).thenReturn("new.jpg");
        when(gcs.generateSignedUrl(anyString(), anyString(), anyLong(), any()))
                .thenAnswer(i -> "signed:" + i.getArgument(0) + "/" + i.getArgument(1));
    }

    // ------------------------------------------------------------------ POST /

    @Nested
    class Create {
        @Test
        void createsSpotForCreatorAndOwner() throws Exception {
            create(json("")).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.name").value("Spot"))
                    .andExpect(jsonPath("$.isLive").value(true))
                    .andExpect(jsonPath("$.owner.id").value(anna.getId().toString()))
                    .andExpect(jsonPath("$.owner.profileImageUrl").value("signed:iris-profile-images-prod/anna.jpg"));
            CustomPlace p = places.findAll().get(0);
            assertThat(p.getCreator().getId()).isEqualTo(anna.getId());
            assertThat(p.getOwner().getId()).isEqualTo(anna.getId());
        }

        @Test
        void requiresLogin() throws Exception {
            mvc.perform(multipart(URL).file(data(json(""))).file(image())).andExpect(status().isForbidden());
        }

        @Test
        void rejectsSpotFarAway() throws Exception {
            // ca. 1.1 km nördlich
            create(json("\"latitude\":46.958")).andExpect(status().isForbidden());
            assertNothingStored();
        }

        @Test
        void acceptsSpotWithin200Metres() throws Exception {
            // ca. 110 m nördlich
            create(json("\"latitude\":46.949")).andExpect(status().isCreated());
        }

        @Test
        void rejectsUserWithoutLocation() throws Exception {
            anna.setLastLocation(null);
            create(json("")).andExpect(status().isForbidden());
            assertNothingStored();
        }

        @Test
        void rejectsInvalidInput() throws Exception {
            for (String bad : new String[]{
                    "\"name\":\" \"", "\"name\":\"" + "x".repeat(101) + "\"", "\"radiusMeters\":9", "\"radiusMeters\":1001",
                    "\"radiusMeters\":null", "\"latitude\":91", "\"longitude\":181", "\"accessType\":null",
                    "\"accessType\":\"NOPE\"", "\"isLive\":null", "\"durationDays\":0", "\"durationDays\":4",
                    "\"durationDays\":null"}) {
                assertThat(create(json(bad)).andReturn().getResponse().getStatus()).as(bad).isEqualTo(400);
            }
            create("kein json").andExpect(status().isBadRequest());
            create("null").andExpect(status().isBadRequest());
            assertNothingStored();
        }

        @Test
        void rejectsEmptyImage() throws Exception {
            mvc.perform(multipart(URL).file(data(json(""))).file(new MockMultipartFile("image", new byte[0])).with(user(anna)))
                    .andExpect(status().isBadRequest());
            assertNothingStored();
        }

        @Test
        void trendingBoostIsStored() throws Exception {
            create(json("\"isTrending\":true")).andExpect(status().isCreated()).andExpect(jsonPath("$.isTrending").value(true));
            create(json("")).andExpect(jsonPath("$.isTrending").value(false));
        }

        @Test
        void durationCountsFromStart() throws Exception {
            create(json("\"durationDays\":2")).andExpect(status().isCreated());
            assertThat(places.findAll().get(0).getExpiresAt())
                    .isCloseTo(OffsetDateTime.now().plusDays(2), within(1, ChronoUnit.MINUTES));
        }

        @Test
        void durationOfScheduledSpotCountsFromItsSchedule() throws Exception {
            create(json("\"isLive\":false,\"scheduledLiveAt\":\"" + OffsetDateTime.now().plusDays(5) + "\""))
                    .andExpect(status().isCreated());
            assertThat(places.findAll().get(0).getExpiresAt())
                    .isCloseTo(OffsetDateTime.now().plusDays(6), within(1, ChronoUnit.MINUTES));
        }

        @Test
        void scheduledSpotIsNotLiveYet() throws Exception {
            create(json("\"isLive\":false,\"scheduledLiveAt\":\"" + OffsetDateTime.now().plusHours(1) + "\""))
                    .andExpect(status().isCreated()).andExpect(jsonPath("$.isLive").value(false));
        }

        @Test
        void deletesUploadWhenSavingFails() throws Exception {
            anna.setId(UUID.randomUUID()); // existiert nicht in der DB -> Speichern scheitert
            try { create(json("")); } catch (Exception expected) { /* 500 */ }
            verify(gcs).deleteFile("iris-photos-prod", "new.jpg");
        }

        private void assertNothingStored() throws Exception {
            assertThat(places.count()).isZero();
            verify(gcs, never()).uploadPhoto(any());
        }
    }

    // -------------------------------------------------------------- GET /price

    @Nested
    class Price {
        @Test
        void dependsOnRadiusDaysAndBoost() throws Exception {
            int base = price(100, 1, false);
            assertThat(price(10, 1, false)).isEqualTo(base);
            assertThat(price(101, 1, false)).isGreaterThan(base);
            assertThat(price(1000, 1, false)).isGreaterThan(price(500, 1, false));
            assertThat(price(100, 3, false)).isEqualTo(3 * base);
            assertThat(price(100, 1, true)).isGreaterThan(base);
        }

        @Test
        void rejectsInvalidInput() throws Exception {
            for (String q : new String[]{"radiusMeters=9&days=1", "radiusMeters=1001&days=1", "radiusMeters=100&days=0",
                    "radiusMeters=100&days=4", "days=1", "radiusMeters=abc&days=1"}) {
                assertThat(get_("/price?" + q, anna).andReturn().getResponse().getStatus()).as(q).isEqualTo(400);
            }
        }

        private int price(int radius, int days, boolean boost) throws Exception {
            String body = get_("/price?radiusMeters=" + radius + "&days=" + days + "&trendingBoost=" + boost, anna)
                    .andExpect(status().isOk()).andExpect(jsonPath("$.currency").value("CHF"))
                    .andReturn().getResponse().getContentAsString();
            return com.jayway.jsonpath.JsonPath.read(body, "$.priceRappen");
        }
    }

    // --------------------------------------------------------- PUT /{placeId}

    @Nested
    class Update {
        @Test
        void changesOnlySentFields() throws Exception {
            CustomPlace p = place(anna);
            update(p.getId(), anna, "{\"name\":\"Neu\"}").andExpect(status().isOk())
                    .andExpect(jsonPath("$.name").value("Neu")).andExpect(jsonPath("$.radiusMeters").value(100))
                    .andExpect(jsonPath("$.isLive").value(true));
        }

        @Test
        void onlyOwnerMayEdit() throws Exception {
            CustomPlace p = place(anna, x -> x.setOwner(ben)); // Anna hat an Ben übergeben
            update(p.getId(), anna, "{\"name\":\"X\"}").andExpect(status().isForbidden());
            update(p.getId(), ben, "{\"name\":\"X\"}").andExpect(status().isOk());
        }

        @Test
        void unknownSpotIs404() throws Exception {
            update(UUID.randomUUID(), anna, "{}").andExpect(status().isNotFound());
        }

        @Test
        void rejectsInvalidInput() throws Exception {
            CustomPlace p = place(anna);
            for (String bad : new String[]{"{\"name\":\" \"}", "{\"radiusMeters\":0}", "{\"radiusMeters\":1001}", "{kaputt",
                    "{\"expiresAt\":\"2020-01-01T00:00:00Z\"}", "{\"scheduledLiveAt\":\"2099-01-01T00:00:00Z\"}"}) {
                assertThat(update(p.getId(), anna, bad).andReturn().getResponse().getStatus()).as(bad).isEqualTo(400);
            }
            assertThat(places.findById(p.getId()).orElseThrow().getName()).isEqualTo("Spot");
        }

        @Test
        void paidFeaturesCannotBeUpgradedForFree() throws Exception {
            CustomPlace p = place(anna); // 100 m, 1 Tag
            update(p.getId(), anna, "{\"radiusMeters\":101}").andExpect(status().isConflict());
            update(p.getId(), anna, "{\"expiresAt\":\"" + OffsetDateTime.now().plusDays(2) + "\"}").andExpect(status().isConflict());
            update(p.getId(), anna, "{\"isTrending\":true}").andExpect(jsonPath("$.isTrending").value(false));
            CustomPlace after = places.findById(p.getId()).orElseThrow();
            assertThat(after.getRadiusMeters()).isEqualTo(100);
            assertThat(after.getExpiresAt()).isBefore(OffsetDateTime.now().plusDays(1));
        }

        @Test
        void radiusMayChangeWithinPaidTierAndSpotMayEndEarlier() throws Exception {
            CustomPlace p = place(anna, x -> x.setRadiusMeters(150));
            update(p.getId(), anna, "{\"radiusMeters\":250,\"expiresAt\":\"" + OffsetDateTime.now().plusHours(2) + "\"}")
                    .andExpect(status().isOk()).andExpect(jsonPath("$.radiusMeters").value(250));
        }

        @Test
        void newCoverReplacesOldFile() throws Exception {
            CustomPlace p = place(anna);
            mvc.perform(multipart(HttpMethod.PUT, URL + "/" + p.getId()).file(image()).with(user(anna)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.coverImageUrl").value("signed:iris-photos-prod/new.jpg"));
            verify(gcs).deleteFile("iris-photos-prod", "cover.jpg");
        }

        @Test
        void scheduleTakesLiveSpotOffline() throws Exception {
            CustomPlace p = place(anna);
            update(p.getId(), anna, "{\"scheduledLiveAt\":\"" + OffsetDateTime.now().plusHours(1) + "\"}")
                    .andExpect(status().isOk()).andExpect(jsonPath("$.isLive").value(false));
        }

        @Test
        void spotWhoseScheduleHasPassedCanBeSwitchedOff() throws Exception {
            CustomPlace p = place(anna, x -> { x.setLive(false); x.setScheduledLiveAt(OffsetDateTime.now().minusHours(1)); });
            update(p.getId(), anna, "{\"isLive\":false}").andExpect(status().isOk())
                    .andExpect(jsonPath("$.isLive").value(false));
            assertThat(places.findActivePlacesForUserLocation(LAT, LON)).isEmpty();
        }
    }

    // ------------------------------------------------- GET /{id}/participants

    @Nested
    class Participants {
        @Test
        void listsUploadersOnceWithFriendFlag() throws Exception {
            CustomPlace p = place(anna);
            befriend(anna, ben);
            photo(ben, p, PhotoVisibility.PUBLIC);
            photo(ben, p, PhotoVisibility.PUBLIC);
            photo(cleo, p, PhotoVisibility.PUBLIC);
            get_("/" + p.getId() + "/participants", anna).andExpect(status().isOk())
                    .andExpect(jsonPath("$[*].username", contains("ben", "cleo")))
                    .andExpect(jsonPath("$[*].isFriend", contains(true, false)))
                    .andExpect(jsonPath("$[0].profileImageUrl").value("signed:iris-profile-images-prod/ben.jpg"));
        }

        @Test
        void onlyOwnerMayLook() throws Exception {
            CustomPlace p = place(anna, x -> x.setOwner(ben));
            get_("/" + p.getId() + "/participants", anna).andExpect(status().isForbidden());
            get_("/" + p.getId() + "/participants", ben).andExpect(status().isOk());
        }

        @Test
        void unknownSpotIs404() throws Exception {
            get_("/" + UUID.randomUUID() + "/participants", anna).andExpect(status().isNotFound());
        }

        @Test
        void queryCountIsConstant() throws Exception {
            CustomPlace p = place(anna);
            for (int i = 0; i < 8; i++) {
                User u = newUser("u" + i);
                befriend(anna, u);
                photo(u, p, PhotoVisibility.PUBLIC);
            }
            assertQueriesAtMost(3, "/" + p.getId() + "/participants", anna);
        }
    }

    // ----------------------------------------------------------- GET /my-spots

    @Nested
    class MySpots {
        @Test
        void listsSpotsIOwnNewestFirst() throws Exception {
            place(anna, x -> x.setName("alt"));
            place(anna, x -> x.setName("neu"));
            place(anna, x -> { x.setName("übergeben"); x.setOwner(ben); });
            get_("/my-spots", anna).andExpect(jsonPath("$[*].name", contains("neu", "alt")));
            get_("/my-spots", ben).andExpect(jsonPath("$[*].name", contains("übergeben")));
        }

        @Test
        void countsActivePhotosOfAllVisibilities() throws Exception {
            CustomPlace p = place(anna);
            photo(ben, p, PhotoVisibility.PUBLIC);
            photo(ben, p, PhotoVisibility.FRIENDS);
            photo(cleo, p, PhotoVisibility.VISIBLE_TO_ALL);
            photo(cleo, p, PhotoVisibility.PUBLIC, x -> x.setExpiresAt(OffsetDateTime.now().minusHours(1)));
            get_("/my-spots", anna).andExpect(jsonPath("$[0].photoCount").value(3))
                    .andExpect(jsonPath("$[0].participantCount").value(2));
        }

        @Test
        void fallbackCoverNeverUsesFriendsOnlyPhoto() throws Exception {
            CustomPlace p = place(anna, x -> x.setCoverImageUrl(null));
            photo(ben, p, PhotoVisibility.VISIBLE_TO_ALL, x -> x.setStorageUrl("offen.jpg"));
            photo(ben, p, PhotoVisibility.FRIENDS, x -> x.setStorageUrl("privat.jpg"));
            get_("/my-spots", anna).andExpect(jsonPath("$[0].coverImageUrl").value("signed:iris-photos-prod/offen.jpg"));
        }

        @Test
        void spotWithoutPhotosIsIncluded() throws Exception {
            place(anna);
            get_("/my-spots", anna).andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].photoCount").value(0));
        }

        @Test
        void queryCountIsConstant() throws Exception {
            for (int i = 0; i < 8; i++) photo(ben, place(anna), PhotoVisibility.PUBLIC);
            assertQueriesAtMost(2, "/my-spots", anna);
        }
    }

    // ----------------------------------------------------------- GET /trending

    @Nested
    class Trending {
        @Test
        void ranksByNumberOfRecentUploaders() throws Exception {
            CustomPlace one = place(anna, x -> x.setName("eine Person"));
            CustomPlace two = place(anna, x -> x.setName("zwei Personen"));
            place(anna, x -> x.setName("leer"));
            for (int i = 0; i < 3; i++) photo(ben, one, PhotoVisibility.PUBLIC);
            photo(ben, two, PhotoVisibility.PUBLIC);
            photo(cleo, two, PhotoVisibility.VISIBLE_TO_ALL);
            get_("/trending", anna).andExpect(jsonPath("$[*].name", contains("zwei Personen", "eine Person")))
                    .andExpect(jsonPath("$[*].isTrending", contains(true, true)))
                    .andExpect(jsonPath("$[0].photoCount").value(2));
        }

        @Test
        void boostedSpotsComeFirstEvenWithoutPhotosOrWithPassword() throws Exception {
            photo(ben, place(anna, x -> x.setName("beliebt")), PhotoVisibility.PUBLIC);
            place(anna, x -> { x.setName("Boost"); x.setTrending(true); x.setAccessType(PlaceAccessType.PASSWORD); });
            place(anna, x -> { x.setTrending(true); x.setExpiresAt(OffsetDateTime.now().minusHours(1)); });
            place(anna, x -> { x.setTrending(true); x.setLive(false); });
            get_("/trending", anna).andExpect(jsonPath("$[*].name", contains("Boost", "beliebt")));
        }

        @Test
        void hidesSpotsThatAreNotPublicLiveAndActive() throws Exception {
            OffsetDateTime past = OffsetDateTime.now().minusHours(1);
            Consumer<Photo> none = x -> { };
            photo(ben, place(anna, x -> x.setExpiresAt(past)), PhotoVisibility.PUBLIC, none);
            photo(ben, place(anna, x -> x.setLive(false)), PhotoVisibility.PUBLIC, none);
            photo(ben, place(anna, x -> x.setAccessType(PlaceAccessType.PASSWORD)), PhotoVisibility.PUBLIC, none);
            photo(ben, place(anna), PhotoVisibility.FRIENDS, none);
            photo(ben, place(anna), PhotoVisibility.PUBLIC, x -> x.setExpiresAt(past));
            get_("/trending", anna).andExpect(jsonPath("$", hasSize(0)));
        }

        @Test
        void scheduledSpotGoesLiveByItself() throws Exception {
            CustomPlace p = place(anna, x -> { x.setLive(false); x.setScheduledLiveAt(OffsetDateTime.now().minusMinutes(1)); });
            photo(ben, p, PhotoVisibility.PUBLIC);
            get_("/trending", anna).andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].isLive").value(true));
            assertThat(places.findActivePlacesForUserLocation(LAT, LON)).hasSize(1);
        }

        @Test
        void returnsAtMost20() throws Exception {
            for (int i = 0; i < 21; i++) photo(ben, place(newUser("o" + i)), PhotoVisibility.PUBLIC);
            get_("/trending", anna).andExpect(jsonPath("$", hasSize(20)));
            assertQueriesAtMost(2, "/trending", anna);
        }
    }

    // --------------------------------------------------- GET /{id}/challenges

    @Nested
    class Challenges {
        @Test
        void showsProgressAndJoined() throws Exception {
            CustomPlace p = place(anna);
            CustomPlaceChallenge c = challenge(p);
            join(c, ben);
            join(c, cleo);
            complete(c, ben, photo(ben, p, PhotoVisibility.PUBLIC));
            get_("/" + p.getId() + "/challenges", ben).andExpect(status().isOk())
                    .andExpect(jsonPath("$[0].progress").value(50)).andExpect(jsonPath("$[0].joined").value(true))
                    .andExpect(jsonPath("$[0].participants", hasSize(2)));
            get_("/" + p.getId() + "/challenges", anna).andExpect(jsonPath("$[0].joined").value(false));
        }

        @Test
        void progressNeverExceeds100() throws Exception {
            CustomPlace p = place(anna);
            CustomPlaceChallenge c = challenge(p);
            join(c, ben);
            complete(c, ben, photo(ben, p, PhotoVisibility.PUBLIC));
            complete(c, ben, photo(ben, p, PhotoVisibility.PUBLIC));
            complete(c, cleo, photo(cleo, p, PhotoVisibility.PUBLIC)); // nicht angemeldet
            get_("/" + p.getId() + "/challenges", ben).andExpect(jsonPath("$[0].progress").value(100));
        }

        @Test
        void emptyWhenDeactivatedAnd404WhenUnknown() throws Exception {
            CustomPlace p = place(anna, x -> x.setChallengesActivated(false));
            challenge(p);
            get_("/" + p.getId() + "/challenges", ben).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
            get_("/" + UUID.randomUUID() + "/challenges", ben).andExpect(status().isNotFound());
        }

        @Test
        void queryCountIsConstant() throws Exception {
            CustomPlace p = place(anna);
            for (int i = 0; i < 6; i++) {
                CustomPlaceChallenge c = challenge(p);
                join(c, ben);
                join(c, cleo);
            }
            assertQueriesAtMost(4, "/" + p.getId() + "/challenges", anna);
        }
    }

    // --------------------------------------------------- POST /challenges/join

    @Nested
    class Join {
        @Test
        void joinsOnceEvenWhenCalledTwice() throws Exception {
            CustomPlaceChallenge c = challenge(place(anna));
            joinHttp(c.getId(), ben).andExpect(status().isOk());
            joinHttp(c.getId(), ben).andExpect(status().isOk());
            assertThat(participants.count()).isEqualTo(1);
        }

        @Test
        void unknownOrDeactivatedIs404() throws Exception {
            joinHttp(UUID.randomUUID(), ben).andExpect(status().isNotFound());
            joinHttp(challenge(place(anna, x -> x.setChallengesActivated(false))).getId(), ben).andExpect(status().isNotFound());
        }

        @Test
        void missingIdIs400() throws Exception {
            mvc.perform(post(URL + "/challenges/join").contentType("application/json").content("{}").with(user(ben)))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void expiredOrOfflineSpotIs409() throws Exception {
            joinHttp(challenge(place(anna, x -> x.setExpiresAt(OffsetDateTime.now().minusHours(1)))).getId(), ben)
                    .andExpect(status().isConflict());
            joinHttp(challenge(place(anna, x -> x.setLive(false))).getId(), ben).andExpect(status().isConflict());
            assertThat(participants.count()).isZero();
        }
    }

    // --------------------------------------------------- GET /challenges/{id}

    @Nested
    class ChallengeContent {
        @Test
        void friendsOnlyPhotosAreHiddenFromStrangers() throws Exception {
            CustomPlace p = place(anna);
            CustomPlaceChallenge c = challenge(p);
            complete(c, ben, photo(ben, p, PhotoVisibility.FRIENDS));
            befriend(ben, anna);
            String path = "/challenges/" + c.getId();
            get_(path, cleo).andExpect(jsonPath("$.images", hasSize(0))).andExpect(jsonPath("$.ranking", hasSize(0)));
            get_(path, anna).andExpect(jsonPath("$.images", hasSize(1)));
            get_(path, ben).andExpect(jsonPath("$.images", hasSize(1)));
        }

        @Test
        void pendingFriendRequestIsNotEnough() throws Exception {
            CustomPlace p = place(anna);
            CustomPlaceChallenge c = challenge(p);
            complete(c, ben, photo(ben, p, PhotoVisibility.FRIENDS));
            friendship(ben, cleo, FriendshipStatus.PENDING);
            get_("/challenges/" + c.getId(), cleo).andExpect(jsonPath("$.images", hasSize(0)));
        }

        @Test
        void expiredPhotosAreHidden() throws Exception {
            CustomPlace p = place(anna);
            CustomPlaceChallenge c = challenge(p);
            complete(c, ben, photo(ben, p, PhotoVisibility.PUBLIC, x -> x.setExpiresAt(OffsetDateTime.now().minusHours(1))));
            get_("/challenges/" + c.getId(), cleo).andExpect(jsonPath("$.images", hasSize(0)));
        }

        @Test
        void ranksTop3ByLikes() throws Exception {
            CustomPlace p = place(anna);
            CustomPlaceChallenge c = challenge(p);
            Photo best = null;
            for (int i = 0; i < 4; i++) {
                best = i == 0 ? photo(ben, p, PhotoVisibility.PUBLIC) : best;
                complete(c, ben, i == 0 ? best : photo(ben, p, PhotoVisibility.PUBLIC));
            }
            like(best, anna);
            like(best, cleo);
            get_("/challenges/" + c.getId(), cleo).andExpect(jsonPath("$.images", hasSize(4)))
                    .andExpect(jsonPath("$.ranking[*].rank", contains(1, 2, 3)))
                    .andExpect(jsonPath("$.ranking[0].photoId").value(best.getId().toString()))
                    .andExpect(jsonPath("$.ranking[0].likeCount").value(2));
        }

        @Test
        void unknownOrDeactivatedIs404() throws Exception {
            get_("/challenges/" + UUID.randomUUID(), ben).andExpect(status().isNotFound());
            get_("/challenges/" + challenge(place(anna, x -> x.setChallengesActivated(false))).getId(), ben)
                    .andExpect(status().isNotFound());
        }

        @Test
        void queryCountIsConstant() throws Exception {
            CustomPlace p = place(anna);
            CustomPlaceChallenge c = challenge(p);
            for (int i = 0; i < 8; i++) {
                User u = newUser("u" + i);
                join(c, u);
                complete(c, u, photo(u, p, PhotoVisibility.PUBLIC));
            }
            assertQueriesAtMost(5, "/challenges/" + c.getId(), anna);
        }
    }

    // ------------------------------------------------------ Zugang zu Spots

    @Nested
    class Access {
        @Test
        void passwordOpensSpotOnceAndForAll() throws Exception {
            UUID id = passwordSpot();
            access(id, ben).andExpect(jsonPath("$.status").value("NONE"));
            enter(id, ben, "falsch").andExpect(status().isForbidden());
            enter(id, ben, null).andExpect(status().isForbidden());
            enter(id, ben, "geheim").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("GRANTED"));
            access(id, ben).andExpect(jsonPath("$.status").value("GRANTED"));
            access(id, cleo).andExpect(jsonPath("$.status").value("NONE"));
        }

        @Test
        void passwordIsStoredHashed() throws Exception {
            UUID id = passwordSpot();
            assertThat(places.findById(id).orElseThrow().getAccessKey()).startsWith("$2").doesNotContain("geheim");
        }

        @Test
        void fiveWrongGuessesLockEvenTheRightPassword() throws Exception {
            UUID id = passwordSpot();
            for (int i = 0; i < 5; i++) enter(id, ben, "falsch").andExpect(status().isForbidden());
            enter(id, ben, "geheim").andExpect(status().isTooManyRequests());
            enter(id, cleo, "geheim").andExpect(status().isOk());
            jdbc.update("UPDATE custom_place_access SET attempts_since = now() - interval '16 minutes'");
            enter(id, ben, "geheim").andExpect(status().isOk());
        }

        @Test
        void passwordAndQrNeedAKey() throws Exception {
            create(json("\"accessType\":\"PASSWORD\"")).andExpect(status().isBadRequest());
            create(json("\"accessType\":\"QR_CODE\",\"accessKey\":\"abc\"")).andExpect(status().isBadRequest());
            create(json("\"accessKey\":\"\"")).andExpect(status().isCreated());
            UUID id = place(anna).getId();
            update(id, anna, "{\"accessType\":\"PASSWORD\"}").andExpect(status().isBadRequest());
            update(id, anna, "{\"accessType\":\"PASSWORD\",\"accessKey\":\"neues\"}").andExpect(status().isOk());
            enter(id, ben, "neues").andExpect(status().isOk());
        }

        @Test
        void publicSpotAndOwnerAlwaysHaveAccess() throws Exception {
            access(place(anna).getId(), ben).andExpect(jsonPath("$.status").value("GRANTED"));
            access(passwordSpot(), anna).andExpect(jsonPath("$.status").value("GRANTED"));
            access(UUID.randomUUID(), ben).andExpect(status().isNotFound());
        }

        @Test
        void requestIsAcceptedByOwner() throws Exception {
            UUID id = requestSpot();
            enter(id, ben, null).andExpect(jsonPath("$.status").value("PENDING"));
            enter(id, ben, null).andExpect(jsonPath("$.status").value("PENDING"));
            get_("/" + id + "/access/requests", anna).andExpect(jsonPath("$[*].username", contains("ben")));
            photosAt(id, ben).andExpect(status().isForbidden());

            mvc.perform(put(URL + "/" + id + "/access/requests/" + ben.getId()).with(user(anna))).andExpect(status().isNoContent());
            get_("/" + id + "/access/requests", anna).andExpect(jsonPath("$", hasSize(0)));
            photosAt(id, ben).andExpect(status().isOk());
            enter(id, ben, null).andExpect(jsonPath("$.status").value("GRANTED"));
        }

        @Test
        void requestCanBeRejectedAndAccessRevoked() throws Exception {
            UUID id = requestSpot();
            enter(id, ben, null);
            mvc.perform(delete(URL + "/" + id + "/access/requests/" + ben.getId()).with(user(anna))).andExpect(status().isNoContent());
            access(id, ben).andExpect(jsonPath("$.status").value("NONE"));
        }

        @Test
        void onlyOwnerManagesRequests() throws Exception {
            UUID id = requestSpot();
            enter(id, ben, null);
            get_("/" + id + "/access/requests", ben).andExpect(status().isForbidden());
            mvc.perform(put(URL + "/" + id + "/access/requests/" + ben.getId()).with(user(ben))).andExpect(status().isForbidden());
            mvc.perform(delete(URL + "/" + id + "/access/requests/" + ben.getId()).with(user(ben))).andExpect(status().isForbidden());
            // ohne Anfrage kein Zugang
            mvc.perform(put(URL + "/" + id + "/access/requests/" + cleo.getId()).with(user(anna))).andExpect(status().isNotFound());
        }
    }

    @Nested
    class ProtectedPhotos {
        @Test
        void photosAndChallengesNeedAccess() throws Exception {
            UUID id = passwordSpot();
            CustomPlace p = places.findById(id).orElseThrow();
            p.setChallengesActivated(true);
            places.save(p);
            CustomPlaceChallenge c = challenge(p);
            Photo spotOnly = photo(cleo, p, PhotoVisibility.PUBLIC);

            photosAt(id, ben).andExpect(status().isForbidden());
            batch(spotOnly, ben).andExpect(jsonPath("$", hasSize(0)));
            get_("/" + id + "/challenges", ben).andExpect(status().isForbidden());
            get_("/challenges/" + c.getId(), ben).andExpect(status().isForbidden());
            joinHttp(c.getId(), ben).andExpect(status().isForbidden());
            upload(id, null, LAT, ben).andExpect(status().isForbidden());

            enter(id, ben, "geheim").andExpect(status().isOk());

            photosAt(id, ben).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
            batch(spotOnly, ben).andExpect(jsonPath("$", hasSize(1)));
            get_("/" + id + "/challenges", ben).andExpect(status().isOk());
            get_("/challenges/" + c.getId(), ben).andExpect(status().isOk());
            joinHttp(c.getId(), ben).andExpect(status().isOk());
            upload(id, null, LAT, ben).andExpect(status().isCreated());
        }

        @Test
        void friendsStillSeeHybridPhotosWithoutSpotAccess() throws Exception {
            CustomPlace p = places.findById(passwordSpot()).orElseThrow();
            Photo hybrid = photo(cleo, p, PhotoVisibility.VISIBLE_TO_ALL);
            batch(hybrid, ben).andExpect(jsonPath("$", hasSize(0)));
            befriend(ben, cleo);
            batch(hybrid, ben).andExpect(jsonPath("$", hasSize(1)));
        }

        @Test
        void protectedSpotIsListedButNeverUsesUserPhotoAsCover() throws Exception {
            CustomPlace p = place(anna, x -> { x.setAccessType(PlaceAccessType.PASSWORD); x.setCoverImageUrl(null); x.setTrending(true); });
            photo(cleo, p, PhotoVisibility.PUBLIC);
            get_("/trending", ben).andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].coverImageUrl").isEmpty());
            mvc.perform(post("/api/v1/feed/historical").contentType("application/json").content(history()).with(user(ben)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].coverImageUrl").isEmpty());
        }
    }

    @Nested
    class Upload {
        @Test
        void needsToHappenAtARunningSpot() throws Exception {
            upload(place(anna).getId(), null, LAT, ben).andExpect(status().isCreated());
            upload(place(anna).getId(), null, LAT + 0.01, ben).andExpect(status().isForbidden()); // 1.1 km weg
            upload(place(anna, x -> x.setLive(false)).getId(), null, LAT, ben).andExpect(status().isConflict());
            upload(place(anna, x -> x.setExpiresAt(OffsetDateTime.now().minusHours(1))).getId(), null, LAT, ben).andExpect(status().isConflict());
            upload(UUID.randomUUID(), null, LAT, ben).andExpect(status().isNotFound());
            verify(gcs, times(1)).uploadPhoto(any());
        }

        @Test
        void challengeMustBelongToTheSpot() throws Exception {
            CustomPlace p = place(anna);
            upload(p.getId(), challenge(p).getId(), LAT, ben).andExpect(status().isCreated());
            upload(p.getId(), challenge(place(anna)).getId(), LAT, ben).andExpect(status().isBadRequest());
            upload(p.getId(), UUID.randomUUID(), LAT, ben).andExpect(status().isBadRequest());
        }

        @Test
        void challengePhotoLivesUntilSpotExpires() throws Exception {
            CustomPlace p = place(anna, x -> x.setExpiresAt(OffsetDateTime.now().plusDays(3)));
            upload(p.getId(), challenge(p).getId(), LAT, ben).andExpect(status().isCreated());
            assertThat(photos.findAll().get(0).getExpiresAt()).isCloseTo(p.getExpiresAt(), within(1, ChronoUnit.SECONDS));
        }

        @Test
        void otherSpotPhotosStillExpireAfter48Hours() throws Exception {
            CustomPlace p = place(anna, x -> x.setExpiresAt(OffsetDateTime.now().plusDays(3)));
            upload(p.getId(), null, LAT, ben).andExpect(status().isCreated());
            assertThat(photos.findAll().get(0).getExpiresAt())
                    .isCloseTo(OffsetDateTime.now().plusHours(48), within(1, ChronoUnit.MINUTES));
        }
    }

    // ------------------------------------------------- Challenges verwalten

    @Nested
    class ManageChallenges {
        @Test
        void ownerPicksFromFixedList() throws Exception {
            CustomPlace p = place(anna);
            Long def = definition().getId();
            get_("/challenge-definitions", anna).andExpect(jsonPath("$[*].id", contains(def.intValue())));
            add(p, def, anna).andExpect(status().isCreated()).andExpect(jsonPath("$.name").value("Challenge"));
            get_("/" + p.getId() + "/challenges", ben).andExpect(jsonPath("$", hasSize(1)));
            add(p, def, anna).andExpect(status().isConflict());
            add(p, 999999L, anna).andExpect(status().isNotFound());
            add(p, null, anna).andExpect(status().isBadRequest());
            add(p, def, ben).andExpect(status().isForbidden());
        }

        @Test
        void ownerRemovesChallengeButPhotosStay() throws Exception {
            CustomPlace p = place(anna);
            CustomPlaceChallenge c = challenge(p);
            join(c, ben);
            complete(c, ben, photo(ben, p, PhotoVisibility.PUBLIC));
            remove(p, c, ben).andExpect(status().isForbidden());
            remove(place(anna), c, anna).andExpect(status().isNotFound()); // gehört zu anderem Spot
            remove(p, c, anna).andExpect(status().isNoContent());
            remove(p, c, anna).andExpect(status().isNotFound());
            assertThat(participants.count()).isZero();
            assertThat(photos.count()).isEqualTo(1);
        }

        private ResultActions add(CustomPlace p, Long def, User as) throws Exception {
            return mvc.perform(post(URL + "/" + p.getId() + "/challenges").contentType("application/json")
                    .content("{\"challengeDefinitionId\":" + def + "}").with(user(as)));
        }

        private ResultActions remove(CustomPlace p, CustomPlaceChallenge c, User as) throws Exception {
            return mvc.perform(delete(URL + "/" + p.getId() + "/challenges/" + c.getId()).with(user(as)));
        }
    }

    // ------------------------------------------------------ DELETE /{placeId}

    @Nested
    class Delete {
        @Test
        void removesSpotButKeepsPhotos() throws Exception {
            UUID id = passwordSpot();
            enter(id, ben, "geheim");
            CustomPlace p = places.findById(id).orElseThrow();
            CustomPlaceChallenge c = challenge(p);
            join(c, ben);
            Photo photo = photo(ben, p, PhotoVisibility.PUBLIC);
            complete(c, ben, photo);

            del(id, anna).andExpect(status().isNoContent());

            assertThat(places.count()).isZero();
            assertThat(participants.count()).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM custom_place_access", Long.class)).isZero();
            verify(gcs).deleteFile("iris-photos-prod", "new.jpg"); // nur das Titelbild
            verify(gcs, never()).deleteFile("iris-photos-prod", "photo.jpg");
            // Das Foto bleibt beim Uploader, wird durch das Löschen aber nicht plötzlich öffentlich
            batch(photo, ben).andExpect(jsonPath("$", hasSize(1)));
            batch(photo, cleo).andExpect(jsonPath("$", hasSize(0)));
        }

        @Test
        void onlyOwnerMayDelete() throws Exception {
            CustomPlace p = place(anna, x -> x.setOwner(ben));
            del(p.getId(), anna).andExpect(status().isForbidden());
            assertThat(places.count()).isEqualTo(1);
            del(p.getId(), ben).andExpect(status().isNoContent());
            del(p.getId(), ben).andExpect(status().isNotFound());
        }

        private ResultActions del(UUID id, User as) throws Exception {
            return mvc.perform(delete(URL + "/" + id).with(user(as)));
        }
    }

    // ----------------------------------------------------------------- Helfer

    private UUID passwordSpot() throws Exception {
        create(json("\"accessType\":\"PASSWORD\",\"accessKey\":\"geheim\"")).andExpect(status().isCreated());
        return places.findAll().get(0).getId();
    }

    private UUID requestSpot() {
        return place(anna, x -> x.setAccessType(PlaceAccessType.ON_REQUEST)).getId();
    }

    private ResultActions access(UUID id, User as) throws Exception {
        return get_("/" + id + "/access", as);
    }

    private ResultActions enter(UUID id, User as, String key) throws Exception {
        return mvc.perform(post(URL + "/" + id + "/access").contentType("application/json")
                .content(key == null ? "{}" : "{\"accessKey\":\"" + key + "\"}").with(user(as)));
    }

    private static String history() {
        return "{\"history\":[{\"latitude\":" + LAT + ",\"longitude\":" + LON + ",\"timestamp\":\""
                + OffsetDateTime.now().plusMinutes(1) + "\"}]}";
    }

    private ResultActions photosAt(UUID id, User as) throws Exception {
        return mvc.perform(post("/api/v1/places/custom-places/" + id + "/historical-photos")
                .contentType("application/json").content(history()).with(user(as)));
    }

    private ResultActions batch(Photo p, User as) throws Exception {
        return mvc.perform(post("/api/v1/photos/batch").contentType("application/json")
                .content("[\"" + p.getId() + "\"]").with(user(as))).andExpect(status().isOk());
    }

    private ResultActions upload(UUID placeId, UUID challengeId, double lat, User as) throws Exception {
        String meta = "{\"latitude\":" + lat + ",\"longitude\":" + LON + ",\"visibility\":\"TOSPOTS\",\"customPlaceId\":\"" + placeId
                + "\"" + (challengeId == null ? "" : ",\"challengeId\":\"" + challengeId + "\"") + "}";
        return mvc.perform(multipart("/api/v1/photos").file(new MockMultipartFile("file", "a.jpg", "image/jpeg", new byte[]{1}))
                .file(new MockMultipartFile("metadata", "", "application/json", meta.getBytes())).with(user(as)));
    }

    private ResultActions get_(String path, User as) throws Exception {
        return mvc.perform(get(URL + path).with(user(as)));
    }

    private ResultActions create(String json) throws Exception {
        return mvc.perform(multipart(URL).file(data(json)).file(image()).with(user(anna)));
    }

    private ResultActions update(UUID id, User as, String json) throws Exception {
        return mvc.perform(multipart(HttpMethod.PUT, URL + "/" + id).file(data(json)).with(user(as)));
    }

    private ResultActions joinHttp(UUID challengeId, User as) throws Exception {
        return mvc.perform(post(URL + "/challenges/join").contentType("application/json")
                .content("{\"challengeId\":\"" + challengeId + "\"}").with(user(as)));
    }

    private void assertQueriesAtMost(int max, String path, User as) throws Exception {
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        get_(path, as).andExpect(status().isOk());
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(max);
    }

    private static MockMultipartFile data(String json) {
        return new MockMultipartFile("data", "", "application/json", json.getBytes());
    }

    private static MockMultipartFile image() {
        return new MockMultipartFile("image", "a.jpg", "image/jpeg", new byte[]{1});
    }

    /** Gültiger Request; bei doppelten JSON-Feldern gewinnt das letzte, also "override". */
    private static String json(String override) {
        return "{\"name\":\"Spot\",\"latitude\":" + LAT + ",\"longitude\":" + LON + ",\"radiusMeters\":100,"
                + "\"accessType\":\"PUBLIC\",\"isTrending\":false,\"isLive\":true,\"durationDays\":1"
                + (override.isEmpty() ? "" : "," + override) + "}";
    }

    private static Point point() {
        return GEO.createPoint(new Coordinate(LON, LAT));
    }

    private User newUser(String name) {
        User u = new User();
        u.setFirebaseUid(name);
        u.setUsername(name);
        u.setEmail(name + "@test.ch");
        u.setProfileImageUrl(name + ".jpg");
        u.setLastLocation(point());
        return users.save(u);
    }

    private CustomPlace place(User owner) {
        return place(owner, x -> { });
    }

    private CustomPlace place(User owner, Consumer<CustomPlace> change) {
        CustomPlace p = new CustomPlace();
        p.setCreator(owner);
        p.setOwner(owner);
        p.setName("Spot");
        p.setLocation(point());
        p.setRadiusMeters(100);
        p.setAccessType(PlaceAccessType.PUBLIC);
        p.setCoverImageUrl("cover.jpg");
        p.setLive(true);
        p.setChallengesActivated(true);
        p.setExpiresAt(OffsetDateTime.now().plusDays(1));
        change.accept(p);
        return places.save(p);
    }

    private Photo photo(User by, CustomPlace at, PhotoVisibility v) {
        return photo(by, at, v, x -> { });
    }

    private Photo photo(User by, CustomPlace at, PhotoVisibility v, Consumer<Photo> change) {
        Photo p = new Photo();
        p.setUploader(by);
        p.setCustomPlace(at);
        p.setLocation(point());
        p.setVisibility(v);
        p.setStorageUrl("photo.jpg");
        p.setExpiresAt(OffsetDateTime.now().plusDays(1));
        change.accept(p);
        return photos.save(p);
    }

    private void befriend(User a, User b) {
        friendship(a, b, FriendshipStatus.ACCEPTED);
    }

    private void friendship(User a, User b, FriendshipStatus status) {
        Friendship f = new Friendship();
        f.setUserOne(a);
        f.setUserTwo(b);
        f.setActionUser(a);
        f.setStatus(status);
        persist(f);
    }

    private ChallengeDefinition definition() {
        ChallengeDefinition d = new ChallengeDefinition();
        d.setName("Challenge");
        d.setIconKey("icon");
        persist(d);
        return d;
    }

    private CustomPlaceChallenge challenge(CustomPlace p) {
        ChallengeDefinition d = definition();
        CustomPlaceChallenge c = new CustomPlaceChallenge();
        c.setCustomPlace(p);
        c.setChallengeDefinition(d);
        persist(c);
        return c;
    }

    private void join(CustomPlaceChallenge c, User u) {
        ChallengeParticipant cp = new ChallengeParticipant();
        cp.setId(new ChallengeParticipantId(u.getId(), c.getId()));
        cp.setUser(u);
        cp.setChallenge(c);
        participants.save(cp);
    }

    private void complete(CustomPlaceChallenge c, User u, Photo p) {
        ChallengeCompletion cc = new ChallengeCompletion();
        cc.setChallenge(c);
        cc.setUser(u);
        cc.setPhoto(p);
        persist(cc);
    }

    private void like(Photo p, User u) {
        tx.executeWithoutResult(s -> {
            PhotoLike l = new PhotoLike();
            l.setId(new PhotoLikeId(u.getId(), p.getId()));
            l.setUser(em.getReference(User.class, u.getId()));
            l.setPhoto(em.getReference(Photo.class, p.getId()));
            em.persist(l);
        });
    }

    private void persist(Object o) {
        tx.executeWithoutResult(s -> em.persist(o));
    }
}
