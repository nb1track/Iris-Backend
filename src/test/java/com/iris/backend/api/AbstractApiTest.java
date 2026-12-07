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
import org.springframework.boot.test.mock.mockito.SpyBean;
import com.google.maps.model.PlacesSearchResult;
import com.iris.backend.service.GoogleApiService;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.doReturn;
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

/** Basis für End-to-End-Tests: HTTP -> Security -> Service -> echtes PostGIS. Nur GCS und FCM sind Mocks. */
@SpringBootTest(properties = {
        "spring.cloud.gcp.core.enabled=false",
        "spring.cloud.gcp.storage.enabled=false",
        "spring.cloud.gcp.firestore.enabled=false",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
abstract class AbstractApiTest {

    static final String URL = "/api/v1/custom-places";
    static final double LAT = 46.9480, LON = 7.4474;
    static final GeometryFactory GEO = new GeometryFactory(new PrecisionModel(), 4326);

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
    @MockBean com.iris.backend.service.FirebaseAuthService firebase;
    @SpyBean GoogleApiService googleApi;

    User anna, ben, cleo;

    @BeforeEach
    void setUp() throws Exception {
        jdbc.execute("TRUNCATE blocked_numbers, google_area_fetches, users, user_blocks, custom_place_access, custom_places, google_places, photos, photo_likes, friendships, "
                + "challenge_definitions, custom_place_challenges, challenge_participants, challenge_completions CASCADE");
        anna = newUser("anna");
        ben = newUser("ben");
        cleo = newUser("cleo");
        doReturn(new PlacesSearchResult[0]).when(googleApi).search(anyDouble(), anyDouble());
        when(gcs.uploadPhoto(any())).thenReturn("new.jpg");
        when(gcs.generateSignedUrl(anyString(), anyString(), anyLong(), any()))
                .thenAnswer(i -> "signed:" + i.getArgument(0) + "/" + i.getArgument(1));
    }

    // ----------------------------------------------------------------- Helfer

    UUID passwordSpot() throws Exception {
        create(json("\"accessType\":\"PASSWORD\",\"accessKey\":\"geheim\"")).andExpect(status().isCreated());
        return places.findAll().get(0).getId();
    }

    UUID requestSpot() {
        return place(anna, x -> x.setAccessType(PlaceAccessType.ON_REQUEST)).getId();
    }

    ResultActions access(UUID id, User as) throws Exception {
        return get_("/" + id + "/access", as);
    }

    ResultActions enter(UUID id, User as, String key) throws Exception {
        return mvc.perform(post(URL + "/" + id + "/access").contentType("application/json")
                .content(key == null ? "{}" : "{\"accessKey\":\"" + key + "\"}").with(user(as)));
    }

    static String history() {
        return "{\"history\":[{\"latitude\":" + LAT + ",\"longitude\":" + LON + ",\"timestamp\":\""
                + OffsetDateTime.now().plusMinutes(1) + "\"}]}";
    }

    ResultActions photosAt(UUID id, User as) throws Exception {
        return mvc.perform(post("/api/v1/places/custom-places/" + id + "/historical-photos")
                .contentType("application/json").content(history()).with(user(as)));
    }

    ResultActions batch(Photo p, User as) throws Exception {
        return mvc.perform(post("/api/v1/photos/batch").contentType("application/json")
                .content("[\"" + p.getId() + "\"]").with(user(as))).andExpect(status().isOk());
    }

    ResultActions upload(UUID placeId, UUID challengeId, double lat, User as) throws Exception {
        String meta = "{\"latitude\":" + lat + ",\"longitude\":" + LON + ",\"visibility\":\"TOSPOTS\",\"customPlaceId\":\"" + placeId
                + "\"" + (challengeId == null ? "" : ",\"challengeId\":\"" + challengeId + "\"") + "}";
        return mvc.perform(multipart("/api/v1/photos").file(new MockMultipartFile("file", "a.jpg", "image/jpeg", new byte[]{1}))
                .file(new MockMultipartFile("metadata", "", "application/json", meta.getBytes())).with(user(as)));
    }

    ResultActions get_(String path, User as) throws Exception {
        return mvc.perform(get(URL + path).with(user(as)));
    }

    ResultActions create(String json) throws Exception {
        return mvc.perform(multipart(URL).file(data(json)).file(image()).with(user(anna)));
    }

    ResultActions update(UUID id, User as, String json) throws Exception {
        return mvc.perform(multipart(HttpMethod.PUT, URL + "/" + id).file(data(json)).with(user(as)));
    }

    ResultActions joinHttp(UUID challengeId, User as) throws Exception {
        return mvc.perform(post(URL + "/challenges/join").contentType("application/json")
                .content("{\"challengeId\":\"" + challengeId + "\"}").with(user(as)));
    }

    void assertQueriesAtMost(int max, String path, User as) throws Exception {
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        get_(path, as).andExpect(status().isOk());
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(max);
    }

    static MockMultipartFile data(String json) {
        return new MockMultipartFile("data", "", "application/json", json.getBytes());
    }

    static MockMultipartFile image() {
        return new MockMultipartFile("image", "a.jpg", "image/jpeg", new byte[]{1});
    }

    /** Gültiger Request; bei doppelten JSON-Feldern gewinnt das letzte, also "override". */
    static String json(String override) {
        return "{\"name\":\"Spot\",\"latitude\":" + LAT + ",\"longitude\":" + LON + ",\"radiusMeters\":100,"
                + "\"accessType\":\"PUBLIC\",\"isTrending\":false,\"isLive\":true,\"durationDays\":1"
                + (override.isEmpty() ? "" : "," + override) + "}";
    }

    static Point point() {
        return GEO.createPoint(new Coordinate(LON, LAT));
    }

    User newUser(String name) {
        User u = new User();
        u.setFirebaseUid(name);
        u.setUsername(name);
        u.setEmail(name + "@test.ch");
        u.setProfileImageUrl(name + ".jpg");
        u.setLastLocation(point());
        return users.save(u);
    }

    CustomPlace place(User owner) {
        return place(owner, x -> { });
    }

    CustomPlace place(User owner, Consumer<CustomPlace> change) {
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

    Photo photo(User by, CustomPlace at, PhotoVisibility v) {
        return photo(by, at, v, x -> { });
    }

    Photo photo(User by, CustomPlace at, PhotoVisibility v, Consumer<Photo> change) {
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

    void befriend(User a, User b) {
        friendship(a, b, FriendshipStatus.ACCEPTED);
    }

    void friendship(User a, User b, FriendshipStatus status) {
        Friendship f = new Friendship();
        f.setUserOne(a);
        f.setUserTwo(b);
        f.setActionUser(a);
        f.setStatus(status);
        persist(f);
    }

    ChallengeDefinition definition() {
        ChallengeDefinition d = new ChallengeDefinition();
        d.setName("Challenge");
        d.setIconKey("icon");
        persist(d);
        return d;
    }

    CustomPlaceChallenge challenge(CustomPlace p) {
        ChallengeDefinition d = definition();
        CustomPlaceChallenge c = new CustomPlaceChallenge();
        c.setCustomPlace(p);
        c.setChallengeDefinition(d);
        persist(c);
        return c;
    }

    void join(CustomPlaceChallenge c, User u) {
        ChallengeParticipant cp = new ChallengeParticipant();
        cp.setId(new ChallengeParticipantId(u.getId(), c.getId()));
        cp.setUser(u);
        cp.setChallenge(c);
        participants.save(cp);
    }

    void complete(CustomPlaceChallenge c, User u, Photo p) {
        ChallengeCompletion cc = new ChallengeCompletion();
        cc.setChallenge(c);
        cc.setUser(u);
        cc.setPhoto(p);
        persist(cc);
    }

    void like(Photo p, User u) {
        tx.executeWithoutResult(s -> {
            PhotoLike l = new PhotoLike();
            l.setId(new PhotoLikeId(u.getId(), p.getId()));
            l.setUser(em.getReference(User.class, u.getId()));
            l.setPhoto(em.getReference(Photo.class, p.getId()));
            em.persist(l);
        });
    }

    void persist(Object o) {
        tx.executeWithoutResult(s -> em.persist(o));
    }
}
