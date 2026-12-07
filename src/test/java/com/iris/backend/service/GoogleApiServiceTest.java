package com.iris.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.maps.GeoApiContext;
import com.google.maps.NearbySearchRequest;
import com.google.maps.PlacesApi;
import com.google.maps.model.Geometry;
import com.google.maps.model.LatLng;
import com.google.maps.model.PlacesSearchResponse;
import com.google.maps.model.PlacesSearchResult;
import com.iris.backend.model.User;
import com.iris.backend.repository.GooglePlaceRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class GoogleApiServiceTest {

    private final GeoApiContext context = mock(GeoApiContext.class);
    private final GooglePlaceRepository repository = mock(GooglePlaceRepository.class);
    private final GoogleApiService service = spy(new GoogleApiService(context, repository, null, null, null, new RateLimiter(),
            new ObjectMapper(), new TransactionTemplate(mock(PlatformTransactionManager.class))));
    private final User user = new User();

    /** Je nach Art des Orts ein anderer Radius. Bei mehreren Arten gilt die erste bekannte. */
    @ParameterizedTest
    @CsvSource({"restaurant, 50, 9", "cafe, 40, 8", "bar, 60, 8", "store, 70, 7", "shopping_mall, 200, 7", "park, 300, 5", "tourist_attraction, 150, 6",
            "museum, 100, 6", "train_station, 250, 4", "airport, 1000, 3", "unbekannt, 100, 0", "unbekannt|park|cafe, 300, 5"})
    void radiusPerType(String types, int radius, int importance) throws Exception {
        JsonNode row = refresh(types.split("\\|")).get(0);
        assertThat(row.get("radius").asInt()).isEqualTo(radius);
        assertThat(row.get("importance").asInt()).isEqualTo(importance);
    }

    @ParameterizedTest
    @CsvSource({"street_address", "route", "intersection", "political", "country", "administrative_area_level_1", "administrative_area_level_2",
            "locality", "sublocality", "postal_code", "plus_code", "doctor"})
    void uninterestingPlacesAreSkipped(String type) throws Exception {
        assertThat(refresh("cafe", type)).isEmpty();
    }

    @Test
    void interruptionIsPassedOn() throws Exception {
        user.setId(UUID.randomUUID());
        doThrow(new InterruptedException()).when(service).search(anyDouble(), anyDouble());
        service.refreshArea(1, 2, user);
        assertThat(Thread.interrupted()).isTrue();
        verify(repository, never()).markFetched(anyDouble(), anyDouble());
    }

    @Test
    void searchesWithin75Metres() throws Exception {
        NearbySearchRequest request = mock(NearbySearchRequest.class);
        PlacesSearchResponse response = new PlacesSearchResponse();
        response.results = new PlacesSearchResult[1];
        when(request.radius(75)).thenReturn(request);
        when(request.await()).thenReturn(response);
        try (MockedStatic<PlacesApi> api = mockStatic(PlacesApi.class)) {
            api.when(() -> PlacesApi.nearbySearchQuery(eq(context), any(LatLng.class))).thenReturn(request);
            assertThat(service.search(1, 2)).isSameAs(response.results);
            api.verify(() -> PlacesApi.nearbySearchQuery(context, new LatLng(1, 2)));
        }
    }

    private JsonNode refresh(String... types) throws Exception {
        user.setId(UUID.randomUUID());
        PlacesSearchResult r = new PlacesSearchResult();
        r.placeId = "id";
        r.name = "Name";
        r.types = types;
        r.geometry = new Geometry();
        r.geometry.location = new LatLng(1, 2);
        doReturn(new PlacesSearchResult[]{r}).when(service).search(anyDouble(), anyDouble());
        service.refreshArea(1, 2, user);
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(repository).upsertAll(json.capture());
        verify(repository).markFetched(1, 2);
        return new ObjectMapper().readTree(json.getValue());
    }
}
