package com.iris.backend.api;

import com.iris.backend.model.CustomPlace;
import com.iris.backend.model.GooglePlace;
import com.iris.backend.model.Photo;
import com.iris.backend.model.User;
import com.iris.backend.model.enums.PhotoVisibility;
import com.iris.backend.model.enums.PlaceAccessType;
import com.iris.backend.repository.GooglePlaceRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Grenzwerte und seltene Zustände. */
class EdgeCaseApiTest extends AbstractApiTest {

    @Autowired GooglePlaceRepository googlePlaces;

    // --- Spots ---

    @Test
    void spotWithoutScheduleIsAlwaysLive() throws Exception {
        create(json("\"isLive\":false")).andExpect(status().isCreated());
        assertThat(places.findAll().get(0).isLive()).isTrue();
    }

    @Test
    void switchingLiveCancelsTheSchedule() throws Exception {
        UUID id = place(anna, x -> {
            x.setLive(false);
            x.setScheduledLiveAt(OffsetDateTime.now().plusHours(1));
        }).getId();
        update(id, anna, "{\"isLive\":true,\"challengesActivated\":false}").andExpect(status().isOk());
        CustomPlace p = places.findById(id).orElseThrow();
        assertThat(p.isLive()).isTrue();
        assertThat(p.getScheduledLiveAt()).isNull();
        assertThat(p.isChallengesActivated()).isFalse();
    }

    @Test
    void switchingOffKeepsAFutureSchedule() throws Exception {
        UUID id = place(anna, x -> {
            x.setLive(false);
            x.setScheduledLiveAt(OffsetDateTime.now().plusHours(1));
        }).getId();
        update(id, anna, "{\"isLive\":false}").andExpect(status().isOk());
        assertThat(places.findById(id).orElseThrow().getScheduledLiveAt()).isNotNull();
    }

    @Test
    void emptyCoverOnUpdateKeepsTheOldOne() throws Exception {
        UUID id = place(anna).getId();
        mvc.perform(multipart(org.springframework.http.HttpMethod.PUT, URL + "/" + id)
                .file(new MockMultipartFile("image", "a.jpg", "image/jpeg", new byte[0])).with(user(anna))).andExpect(status().isOk());
        assertThat(places.findById(id).orElseThrow().getCoverImageUrl()).isEqualTo("cover.jpg");
        verify(gcs, never()).uploadPhoto(any());
    }

    @Test
    void passwordStaysWhenNotSentAndNewOneReplacesIt() throws Exception {
        UUID id = passwordSpot();
        update(id, anna, "{\"name\":\"Neu\"}").andExpect(status().isOk());
        enter(id, ben, "geheim").andExpect(status().isOk());
        update(id, anna, "{\"accessKey\":\"anders\"}").andExpect(status().isOk());
        enter(id, cleo, "geheim").andExpect(status().isForbidden());
        enter(id, cleo, "anders").andExpect(status().isOk());
    }

    @Test
    void oldPasswordSpotWithoutKeyStaysClosed() throws Exception {
        UUID id = place(anna, x -> x.setAccessType(PlaceAccessType.PASSWORD)).getId();
        enter(id, ben, null).andExpect(status().isForbidden());
        enter(id, ben, "").andExpect(status().isForbidden());
    }

    @ParameterizedTest
    @EnumSource(PlaceAccessType.class)
    void onlyPublicSpotsAreOpenToStrangers(PlaceAccessType type) throws Exception {
        UUID id = place(anna, x -> x.setAccessType(type)).getId();
        get_("/" + id + "/challenges", ben).andExpect(status().is(type == PlaceAccessType.PUBLIC ? 200 : 403));
        photosAt(id, ben).andExpect(status().is(type == PlaceAccessType.PUBLIC ? 200 : 403));
        get_("/" + id + "/challenges", anna).andExpect(status().isOk());
    }

    @Test
    void spotWithoutChallengesOrParticipants() throws Exception {
        UUID id = place(anna).getId();
        get_("/" + id + "/challenges", ben).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        get_("/" + id + "/participants", anna).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void participantWithoutProfileImage() throws Exception {
        ben.setProfileImageUrl(null);
        users.save(ben);
        CustomPlace p = place(anna);
        photo(ben, p, PhotoVisibility.PUBLIC);
        get_("/" + p.getId() + "/participants", anna).andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].profileImageUrl").value(nullValue()));
    }

    /** Spot-Radius 100 m + 50 m eigener Kreis. */
    @ParameterizedTest
    @CsvSource({"0, 201", "148, 201", "152, 403", "100000, 403"})
    void uploadDistance(double meters, int expected) throws Exception {
        int status = upload(place(anna).getId(), null, LAT + meters / 111_195, ben).andReturn().getResponse().getStatus();
        assertThat(status / 100).isEqualTo(expected / 100);
        assertThat(photos.count()).isEqualTo(expected == 201 ? 1 : 0);
    }

    // --- Google-Orte ---

    @Test
    void googlePlaceWithoutRadiusCountsAs100Metres() throws Exception {
        GooglePlace g = new GooglePlace();
        g.setGooglePlaceId("g");
        g.setName("g");
        g.setLocation(point());
        g = googlePlaces.save(g);
        jdbc.update("UPDATE google_places SET radius_meters = NULL");
        uploadAtGoogle(g, 148).andExpect(status().is2xxSuccessful());
        uploadAtGoogle(g, 152).andExpect(status().isForbidden());

        befriend(anna, ben);
        jdbc.update("UPDATE users SET last_location_updated_at = now()");
        mvc.perform(get("/api/v1/friends/at-place").param("googlePlaceId", g.getId().toString()).with(user(anna)))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
        mvc.perform(get("/api/v1/friends/at-place").param("googlePlaceId", g.getId().toString()).with(user(cleo)))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void withoutHistoryNoPhotos() throws Exception {
        UUID id = place(anna).getId();
        photo(ben, place(anna), PhotoVisibility.VISIBLE_TO_ALL);
        mvc.perform(post("/api/v1/places/custom-places/" + id + "/historical-photos").contentType("application/json")
                .content("{\"history\":[]}").with(user(anna))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
    }

    // --- Fotos: wer sieht was (Uploader ist anna, ben ist befreundet, cleo fremd) ---

    @ParameterizedTest
    @CsvSource({"FRIENDS, true, false", "VISIBLE_TO_ALL, true, false"})
    void visibilityWithoutBeingThere(PhotoVisibility visibility, boolean friend, boolean stranger) throws Exception {
        befriend(anna, ben);
        Photo p = photo(anna, null, visibility);
        batch(p, anna).andExpect(jsonPath("$", hasSize(1)));
        batch(p, ben).andExpect(jsonPath("$", hasSize(friend ? 1 : 0)));
        batch(p, cleo).andExpect(jsonPath("$", hasSize(stranger ? 1 : 0)));
    }

    @Test
    void foreignPhotosCannotBeDeleted() throws Exception {
        Photo p = photo(anna, null, PhotoVisibility.VISIBLE_TO_ALL);
        mvc.perform(delete("/api/v1/photos/" + p.getId()).with(user(ben))).andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/photos/" + UUID.randomUUID()).with(user(ben))).andExpect(status().isNotFound());
        assertThat(photos.count()).isEqualTo(1);
        verify(gcs, never()).deleteFile(any(), any());
    }

    // --- Konto ---

    @Test
    void exportWithoutLocation() throws Exception {
        User u = newUser("ohne");
        u.setLastLocation(null);
        u.setProfileImageUrl(" ");
        u = users.save(u);
        mvc.perform(get("/api/v1/users/me/export").with(user(u))).andExpect(status().isOk())
                .andExpect(jsonPath("$.lastLatitude").value(nullValue())).andExpect(jsonPath("$.lastLongitude").value(nullValue()));
        mvc.perform(get("/api/v1/users/me").with(user(u))).andExpect(jsonPath("$.profileImageUrl").value(nullValue()));
    }

    @Test
    void otherLoginMethodsAreIgnored() throws Exception {
        for (String header : new String[]{"Basic YW5uYTp4", "Bearer", "anna"}) {
            mvc.perform(get("/api/v1/users/me").header("Authorization", header)).andExpect(status().isForbidden());
        }
        verify(firebase, never()).verify(any());
    }

    @Test
    void deletingAnEmptyAccountWorks() throws Exception {
        mvc.perform(delete("/api/v1/users/me").with(user(cleo))).andExpect(status().isNoContent());
        assertThat(users.existsById(cleo.getId())).isFalse();
        assertThat(users.count()).isEqualTo(2);
    }

    private ResultActions uploadAtGoogle(GooglePlace g, double meters) throws Exception {
        String meta = "{\"latitude\":" + (LAT + meters / 111_195) + ",\"longitude\":" + LON + ",\"visibility\":\"TOSPOTS\",\"googlePlaceId\":" + g.getId() + "}";
        return mvc.perform(multipart("/api/v1/photos").file(new MockMultipartFile("file", "a.jpg", "image/jpeg", new byte[]{1}))
                .file(new MockMultipartFile("metadata", "", "application/json", meta.getBytes())).with(user(anna)));
    }
}
