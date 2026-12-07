package com.iris.backend.api;

import com.google.firebase.auth.FirebaseToken;
import com.iris.backend.model.*;
import com.iris.backend.model.enums.FriendshipStatus;
import com.iris.backend.model.enums.PhotoVisibility;
import com.iris.backend.model.enums.PlaceAccessType;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

/** Was für alle Requests gilt: Login, kaputte Eingaben, gleichzeitige Zugriffe. Und die Skripte für die Datenbank. */
class RobustnessApiTest extends AbstractApiTest {

    private static final Set<String> PUBLIC = Set.of("/api/v1/users/signup", "/api/v1/users/checkAllowed");

    @Autowired RequestMappingHandlerMapping requestMappingHandlerMapping;

    @Nested
    class EveryRequest {
        @Test
        void needsLogin() {
            int[] count = {0};
            forEveryRequest((method, path) -> {
                if (PUBLIC.contains(path)) return;
                count[0]++;
                assertThat(status(request(method, fill(path, UUID.randomUUID().toString())))).as(method + " " + path).isEqualTo(403);
            });
            assertThat(count[0]).isGreaterThan(50);
        }

        @Test
        void neverCrashesOnBadInput() {
            for (String id : List.of(UUID.randomUUID().toString(), "quatsch", "1", "-1", "99999999999999999999")) {
                for (String body : List.of("", "{}", "[]", "null", "{", "\"x\"", "[null]", "{\"history\":[null]}", "{\"history\":null}")) {
                    forEveryRequest((method, path) -> {
                        if (path.equals("/api/v1/users/me") && method == HttpMethod.DELETE) return;
                        int status = status(request(method, fill(path, id)).contentType("application/json").content(body).with(user(anna)));
                        // signup: Firebase ist hier ersetzt, gültige Daten kommen aber nie an
                        assertThat(status).as(method + " " + path + " " + id + " " + body).isLessThan(500);
                    });
                }
            }
        }

        private void forEveryRequest(BiConsumer<HttpMethod, String> action) {
            requestMappingHandlerMapping.getHandlerMethods().keySet().forEach(info -> info.getPatternValues().stream()
                    .filter(path -> path.startsWith("/api/"))
                    .forEach(path -> info.getMethodsCondition().getMethods().forEach(m -> action.accept(m.asHttpMethod(), path))));
        }

        private String fill(String path, String id) {
            return path.replaceAll("\\{[^}]+}", id);
        }
    }

    @Nested
    class BadText {
        @Test
        void nullCharacters() {
            String nul = "a\\u0000bc";
            assertThat(status(json(HttpMethod.PATCH, "/api/v1/users/me", "{\"firstname\":\"" + nul + "\"}", anna))).isBetween(400, 499);
            assertThat(status(json(HttpMethod.PUT, "/api/v1/users/me/fcm-token", "{\"token\":\"" + nul + "\"}", anna))).isBetween(400, 499);
            assertThat(status(json(HttpMethod.POST, "/api/v1/users/checkAllowed", "{\"phoneNumber\":\"" + nul + "\"}", anna))).isBetween(400, 499);
            assertThat(status(MockMvcRequestBuilders.get("/api/v1/search/users").param("query", "a\0b").with(user(anna)))).isBetween(400, 499);
            assertThat(status(MockMvcRequestBuilders.multipart(URL).file(data(json("\"name\":\"" + nul + "\""))).file(image()).with(user(anna)))).isBetween(400, 499);
        }

        @Test
        void longKeysWithUmlauts() {
            String key = "ü".repeat(72);
            int status = status(MockMvcRequestBuilders.multipart(URL).file(data(json("\"accessType\":\"PASSWORD\",\"accessKey\":\"" + key + "\""))).file(image()).with(user(anna)));
            assertThat(status).isIn(201, 400);
        }

        @Test
        void extremeDates() {
            for (String date : List.of("+999999999-01-01T00:00:00Z", "-999999999-01-01T00:00:00Z", "9999-12-31T23:59:59Z")) {
                assertThat(status(MockMvcRequestBuilders.multipart(URL).file(data(json("\"isLive\":false,\"scheduledLiveAt\":\"" + date + "\""))).file(image()).with(user(anna))))
                        .as(date).isLessThan(500);
                assertThat(status(MockMvcRequestBuilders.get("/api/v1/photos/friends").param("before", date).with(user(anna)))).as(date).isLessThan(500);
                assertThat(status(json(HttpMethod.POST, "/api/v1/feed/historical", "{\"history\":[{\"latitude\":1,\"longitude\":1,\"timestamp\":\"" + date + "\"}]}", anna)))
                        .as(date).isLessThan(500);
            }
        }

        @Test
        void sqlStaysText() {
            String evil = "x'; DROP TABLE photos; --";
            assertThat(status(MockMvcRequestBuilders.get("/api/v1/search/users").param("query", evil).with(user(anna)))).isEqualTo(200);
            assertThat(status(MockMvcRequestBuilders.multipart(URL).file(data(json("\"name\":\"" + evil + "\""))).file(image()).with(user(anna)))).isEqualTo(201);
            assertThat(places.findAll().get(0).getName()).isEqualTo(evil);
        }
    }

    /** Doppelt tippen oder zwei Handys gleichzeitig: kein Absturz und nichts doppelt. */
    @Nested
    class Simultaneous {
        @RepeatedTest(3)
        void joinChallenge() {
            CustomPlaceChallenge c = challenge(place(anna));
            assertThat(parallel(8, i -> json(HttpMethod.POST, URL + "/challenges/join", "{\"challengeId\":\"" + c.getId() + "\"}", ben))).containsOnly(200);
            assertThat(count("challenge_participants")).isEqualTo(1);
        }

        @RepeatedTest(3)
        void addChallenge() {
            UUID place = place(anna).getId();
            Long definition = definition().getId();
            List<Integer> s = parallel(8, i -> json(HttpMethod.POST, URL + "/" + place + "/challenges", "{\"challengeDefinitionId\":" + definition + "}", anna));
            assertThat(s).containsOnly(201, 409).containsOnlyOnce(201);
            assertThat(count("custom_place_challenges")).isEqualTo(1);
        }

        @RepeatedTest(3)
        void friendRequestsInBothDirections() {
            List<Integer> s = parallel(8, i -> json(HttpMethod.POST, "/api/v1/friends/request",
                    "{\"addresseeId\":\"" + (i % 2 == 0 ? ben : anna).getId() + "\"}", i % 2 == 0 ? anna : ben));
            assertThat(s).allMatch(x -> x < 300 || x == 409);
            assertThat(count("friendships")).isEqualTo(1);
        }

        @RepeatedTest(3)
        void answerRequest() {
            friendship(anna, ben, FriendshipStatus.PENDING);
            UUID id = jdbc.queryForObject("SELECT id FROM friendships", UUID.class);
            assertThat(parallel(8, i -> json(HttpMethod.POST, "/api/v1/friends/" + (i % 2 == 0 ? "accept" : "reject"), "{\"friendshipId\":\"" + id + "\"}", ben)))
                    .allMatch(x -> x < 500);
        }

        @RepeatedTest(3)
        void removeFriend() {
            befriend(anna, ben);
            assertThat(parallel(8, i -> MockMvcRequestBuilders.delete("/api/v1/friends/" + (i % 2 == 0 ? ben : anna).getId()).with(user(i % 2 == 0 ? anna : ben))))
                    .allMatch(x -> x < 300 || x == 404);
            assertThat(count("friendships")).isZero();
        }

        @RepeatedTest(3)
        void block() {
            befriend(anna, ben);
            assertThat(parallel(8, i -> MockMvcRequestBuilders.put("/api/v1/friends/blocks/" + ben.getId()).with(user(anna)))).allMatch(x -> x < 300);
            assertThat(count("user_blocks")).isEqualTo(1);
            assertThat(count("friendships")).isZero();
        }

        @RepeatedTest(3)
        void like() {
            Photo p = photo(anna, place(anna), PhotoVisibility.VISIBLE_TO_ALL);
            assertThat(parallel(8, i -> MockMvcRequestBuilders.post("/api/v1/photos/" + p.getId() + "/toggle-like").with(user(ben)))).containsOnly(200);
            assertThat(count("photo_likes")).isLessThanOrEqualTo(1);
        }

        @RepeatedTest(3)
        void likeWhileDeleting() {
            Photo p = photo(anna, place(anna), PhotoVisibility.VISIBLE_TO_ALL);
            assertThat(parallel(8, i -> i == 0 ? MockMvcRequestBuilders.delete("/api/v1/photos/" + p.getId()).with(user(anna))
                    : MockMvcRequestBuilders.post("/api/v1/photos/" + p.getId() + "/toggle-like").with(user(newUserFor(i))))).allMatch(x -> x < 500);
        }

        @RepeatedTest(3)
        void guessPassword() {
            UUID place = place(anna, x -> {
                x.setAccessType(PlaceAccessType.PASSWORD);
                x.setAccessKey("x");
            }).getId();
            List<Integer> s = parallel(16, i -> json(HttpMethod.POST, URL + "/" + place + "/access", "{\"accessKey\":\"falsch\"}", ben));
            assertThat(s).containsOnly(403, 429);
            assertThat(s.stream().filter(x -> x == 403).count()).isEqualTo(5);
        }

        @RepeatedTest(3)
        void signUp() {
            FirebaseToken token = mock(FirebaseToken.class);
            when(token.getUid()).thenReturn("neu");
            when(token.getClaims()).thenReturn(Map.of("phone_number", "+41790000000"));
            when(firebase.verify("Bearer x")).thenReturn(token);
            List<Integer> s = parallel(8, i -> MockMvcRequestBuilders.post("/api/v1/users/signup").header("Authorization", "Bearer x")
                    .contentType("application/json").content("{\"username\":\"dora\",\"firstname\":\"V\",\"lastname\":\"N\"}"));
            assertThat(s).containsOnly(201, 409).containsOnlyOnce(201);
        }

        @RepeatedTest(3)
        void sameUsername() {
            List<Integer> s = parallel(2, i -> json(HttpMethod.PATCH, "/api/v1/users/me", "{\"username\":\"dora\"}", i == 0 ? anna : ben));
            assertThat(s).containsExactlyInAnyOrder(200, 409);
        }

        @RepeatedTest(3)
        void fcmTokenOfTheSamePhone() {
            assertThat(parallel(8, i -> json(HttpMethod.PUT, "/api/v1/users/me/fcm-token", "{\"token\":\"handy\"}", i % 2 == 0 ? anna : ben)))
                    .allMatch(x -> x == 200 || x == 409);
        }

        private User newUserFor(int i) {
            return i % 2 == 0 ? ben : cleo;
        }
    }

    /** db/*.sql muss aus dem alten Stand genau das machen, was der Code erwartet, und doppelt ausführbar sein. */
    @Test
    void databaseScriptsProduceTheExpectedSchema() throws Exception {
        List<Path> scripts;
        try (var files = Files.list(Path.of("db"))) {
            scripts = files.filter(f -> f.toString().endsWith(".sql")).sorted().toList();
        }
        assertThat(scripts).isNotEmpty();
        tx.executeWithoutResult(status -> {
            String schema = """
                    SELECT table_name || '.' || column_name || ' ' || udt_name || ' ' || is_nullable FROM information_schema.columns
                    WHERE table_schema = 'public' ORDER BY 1""";
            List<String> expected = jdbc.queryForList(schema, String.class);
            jdbc.execute("""
                    DROP TABLE custom_place_access, user_blocks, photo_recipients, photo_like_notifications, google_area_fetches;
                    ALTER TABLE users DROP COLUMN location_sharing;
                    ALTER TABLE photos DROP COLUMN recipients_only;
                    ALTER TABLE users ALTER COLUMN email SET NOT NULL""");
            for (int run = 0; run < 2; run++) {
                for (Path script : scripts) {
                    try {
                        jdbc.execute(Files.readString(script));
                    } catch (java.io.IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                }
            }
            assertThat(jdbc.queryForList(schema, String.class)).containsExactlyElementsOf(expected);
            status.setRollbackOnly();
        });
    }

    // --- Helfer ---

    private interface Request {
        MockHttpServletRequestBuilder create(int i);
    }

    private List<Integer> parallel(int n, Request request) {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CyclicBarrier start = new CyclicBarrier(n);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int nr = i;
                results.add(pool.submit(() -> {
                    start.await();
                    return status(request.create(nr));
                }));
            }
            List<Integer> codes = new ArrayList<>();
            for (Future<Integer> f : results) codes.add(f.get(30, TimeUnit.SECONDS));
            return codes;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            pool.shutdownNow();
        }
    }

    /** Unbehandelte Fehler zählen wie in echt als 500. */
    private int status(MockHttpServletRequestBuilder request) {
        try {
            return mvc.perform(request).andReturn().getResponse().getStatus();
        } catch (Exception e) {
            System.err.println("STATUS500 " + NestedExceptionUtils.getMostSpecificCause(e) + " " + Arrays.toString(NestedExceptionUtils.getMostSpecificCause(e).getStackTrace()));
            return 500;
        }
    }

    private static MockHttpServletRequestBuilder request(HttpMethod method, String path) {
        return MockMvcRequestBuilders.request(method, path);
    }

    private static MockHttpServletRequestBuilder json(HttpMethod method, String path, String body, User as) {
        return request(method, path).contentType("application/json").content(body).with(user(as));
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }
}
