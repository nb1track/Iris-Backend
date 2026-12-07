package com.iris.backend.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.maps.GeoApiContext;
import com.google.maps.PlacesApi;
import com.google.maps.model.LatLng;
import com.google.maps.model.PlacesSearchResult;
import com.iris.backend.dto.ParticipantDTO;
import com.iris.backend.dto.UserDTO;
import com.iris.backend.model.User;
import com.iris.backend.repository.FriendshipRepository;
import com.iris.backend.repository.GooglePlaceRepository;
import com.iris.backend.repository.PhotoRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.*;

@Service
public class GoogleApiService {

    private static final Logger logger = LoggerFactory.getLogger(GoogleApiService.class);
    private static final int SEARCH_RADIUS_METERS = 75; // 25 m Raster + 50 m Kreis um den User
    private static final int SEARCHES_PER_MINUTE_AND_USER = 5; // jede Suche kostet Geld

    private final GeoApiContext geoApiContext;
    private final GooglePlaceRepository googlePlaceRepository;
    private final PhotoRepository photoRepository;
    private final FriendshipRepository friendshipRepository;
    private final UserService userService;
    private final RateLimiter rateLimiter;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate tx;

    // --- NEU: Regelwerk für Ortstypen ---
    private record PlaceRule(int radius, int importance) {}

    private static final Map<String, PlaceRule> PLACE_RULES = new HashMap<>();
    static {
        // Hohe Wichtigkeit, kleiner Radius
        PLACE_RULES.put("restaurant", new PlaceRule(50, 9));
        PLACE_RULES.put("cafe", new PlaceRule(40, 8));
        PLACE_RULES.put("bar", new PlaceRule(60, 8));
        PLACE_RULES.put("store", new PlaceRule(70, 7));
        PLACE_RULES.put("shopping_mall", new PlaceRule(200, 7));

        // Mittlere Wichtigkeit, mittlerer/großer Radius
        PLACE_RULES.put("park", new PlaceRule(300, 5));
        PLACE_RULES.put("tourist_attraction", new PlaceRule(150, 6));
        PLACE_RULES.put("museum", new PlaceRule(100, 6));

        // Niedrige Wichtigkeit
        PLACE_RULES.put("train_station", new PlaceRule(250, 4));
        PLACE_RULES.put("airport", new PlaceRule(1000, 3));
    }
    private static final PlaceRule DEFAULT_RULE = new PlaceRule(100, 0); // Standard für alles andere
    // --- ENDE Regelwerk ---

    private static final Set<String> UNINTERESTING_PLACE_TYPES = Set.of(
            "street_address", "route", "intersection", "political", "country",
            "administrative_area_level_1", "administrative_area_level_2",
            "locality", "sublocality", "postal_code", "plus_code", "doctor"
    );

    public GoogleApiService(GeoApiContext geoApiContext,
                            GooglePlaceRepository googlePlaceRepository,
                            PhotoRepository photoRepository,
                            FriendshipRepository friendshipRepository,
                            UserService userService,
                            RateLimiter rateLimiter,
                            ObjectMapper objectMapper,
                            TransactionTemplate tx) {
        this.geoApiContext = geoApiContext;
        this.googlePlaceRepository = googlePlaceRepository;
        this.photoRepository = photoRepository;
        this.friendshipRepository = friendshipRepository;
        this.userService = userService;
        this.rateLimiter = rateLimiter;
        this.objectMapper = objectMapper;
        this.tx = tx;
    }

    /**
     * Holt die Orte dieser Gegend von Google, höchstens alle 30 Tage.
     * Klappt das nicht, arbeitet die App mit den gespeicherten Orten weiter.
     */
    public void refreshArea(double latitude, double longitude, User user) {
        if (googlePlaceRepository.wasFetchedRecently(latitude, longitude)
                || !rateLimiter.tryAcquire("google:" + user.getId(), SEARCHES_PER_MINUTE_AND_USER)) {
            return;
        }
        try {
            List<Map<String, Object>> places = Arrays.stream(search(latitude, longitude))
                    .filter(place -> Collections.disjoint(Arrays.asList(place.types), UNINTERESTING_PLACE_TYPES))
                    .map(GoogleApiService::toRow)
                    .toList();
            String json = objectMapper.writeValueAsString(places);
            tx.executeWithoutResult(status -> {
                googlePlaceRepository.upsertAll(json);
                googlePlaceRepository.markFetched(latitude, longitude);
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            logger.error("Refreshing Google places failed: {}", e.getMessage());
        }
    }

    /** Der eigentliche Aufruf bei Google; in Tests ersetzt. */
    public PlacesSearchResult[] search(double latitude, double longitude) throws Exception {
        return PlacesApi.nearbySearchQuery(geoApiContext, new LatLng(latitude, longitude))
                .radius(SEARCH_RADIUS_METERS)
                .await().results;
    }

    private static Map<String, Object> toRow(PlacesSearchResult place) {
        PlaceRule rule = Arrays.stream(place.types).map(PLACE_RULES::get).filter(Objects::nonNull).findFirst().orElse(DEFAULT_RULE);
        Map<String, Object> row = new HashMap<>(); // Map.of erlaubt keine null-Adresse
        row.put("id", place.placeId);
        row.put("name", place.name);
        row.put("address", place.vicinity);
        row.put("latitude", place.geometry.location.lat);
        row.put("longitude", place.geometry.location.lng);
        row.put("radius", rule.radius());
        row.put("importance", rule.importance());
        return row;
    }

    /** Wer hier ein Foto hat, das noch läuft und das ich sehen darf. */
    public List<ParticipantDTO> getParticipants(Long placeId, User currentUser) {
        if (!googlePlaceRepository.existsById(placeId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Place not found.");
        }
        Set<UUID> friendIds = friendshipRepository.findFriendIds(currentUser.getId());
        return photoRepository.findGooglePlaceParticipants(placeId, currentUser.getId(), OffsetDateTime.now()).stream().map(user -> {
            UserDTO profile = userService.getUserProfile(user);
            return new ParticipantDTO(user.getId(), profile.username(), profile.profileImageUrl(), friendIds.contains(user.getId()));
        }).toList();
    }
}
