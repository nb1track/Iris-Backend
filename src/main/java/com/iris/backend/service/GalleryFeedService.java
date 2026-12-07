package com.iris.backend.service;

import com.iris.backend.dto.UserDTO;
import com.iris.backend.dto.feed.GalleryFeedItemDTO;
import com.iris.backend.dto.feed.GalleryPlaceType;
import com.iris.backend.model.CustomPlace;
import com.iris.backend.model.GooglePlace;
import com.iris.backend.model.User;
import com.iris.backend.model.enums.PlaceAccessType;
import com.iris.backend.repository.CustomPlaceRepository;
import com.iris.backend.repository.GooglePlaceRepository;
import com.iris.backend.repository.PhotoRepository;
import com.iris.backend.repository.PhotoRepository.GooglePlaceStats;
import com.iris.backend.repository.PhotoRepository.PhotoStats;
import com.iris.backend.repository.PhotoRepository.SpotStats;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy; // <-- WICHTIG: Neuer Import!
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Neuer, zentraler Service zur Erstellung aller "Public Gallery" Feeds.
 */
@Service
@Transactional(readOnly = true)
public class GalleryFeedService {

    private static final Logger logger = LoggerFactory.getLogger(GalleryFeedService.class);
    private final CustomPlaceRepository customPlaceRepository;
    private final GooglePlaceRepository googlePlaceRepository;
    private final PhotoRepository photoRepository;
    private final GcsStorageService gcsStorageService;
    private final GoogleApiService googleApiService;

    // NEU: Kein @Value mehr hier oben! Das Feld ist jetzt final.
    private final String photosBucketName;
    private final String profileImagesBucketName;

    // NEU: Constructor Injection für ALLES
    public GalleryFeedService(CustomPlaceRepository customPlaceRepository,
                              GooglePlaceRepository googlePlaceRepository,
                              PhotoRepository photoRepository,
                              GcsStorageService gcsStorageService,
                              @Lazy GoogleApiService googleApiService, // <-- Bricht versteckte Zyklen auf!
                              @Value("${gcs.bucket.photos.name}") String photosBucketName,
                              @Value("${gcs.bucket.profile-images.name}") String profileImagesBucketName) {
        this.customPlaceRepository = customPlaceRepository;
        this.googlePlaceRepository = googlePlaceRepository;
        this.photoRepository = photoRepository;
        this.gcsStorageService = gcsStorageService;
        this.googleApiService = googleApiService;
        this.photosBucketName = photosBucketName;
        this.profileImagesBucketName = profileImagesBucketName;
    }

    @Transactional(readOnly = false)
    public List<GalleryFeedItemDTO> getTaggablePlaces(double latitude, double longitude) {
        List<CustomPlace> customPlaces = customPlaceRepository.findActivePlacesForUserLocation(latitude, longitude);
        List<GooglePlace> localGooglePlaces = googlePlaceRepository.findActivePlacesForUserLocation(latitude, longitude);
        List<GalleryFeedItemDTO> googlePlaceDTOs;

        if (localGooglePlaces.isEmpty()) {
            logger.info("Keine lokalen Google Places gefunden. Rufe Google API für lat={}, lon={}", latitude, longitude);
            googlePlaceDTOs = googleApiService.findNearbyPlaces(latitude, longitude);
        } else {
            googlePlaceDTOs = toGoogleItems(localGooglePlaces);
        }

        Stream<GalleryFeedItemDTO> combinedStream = Stream.concat(
                googlePlaceDTOs.stream(),
                toSpotItems(customPlaces).stream()
        );

        return combinedStream
                .sorted(Comparator.comparing(GalleryFeedItemDTO::name))
                .collect(Collectors.toList());
    }

    public List<GalleryFeedItemDTO> getTrendingSpots() {
        OffsetDateTime now = OffsetDateTime.now();
        return toSpotItems(customPlaceRepository.findTrending(now, now.minusHours(48)), false, true);
    }

    public List<GalleryFeedItemDTO> getMyCreatedSpots(User currentUser) {
        return toSpotItems(customPlaceRepository.findAllByOwnerOrderByCreatedAtDesc(currentUser), true, false);
    }

    public List<GalleryFeedItemDTO> toGoogleItems(List<GooglePlace> places) {
        if (places.isEmpty()) {
            return List.of();
        }
        Map<Long, GooglePlaceStats> stats = photoRepository
                .findGooglePlaceStats(places.stream().map(GooglePlace::getId).toList(), viewerId()).stream()
                .collect(Collectors.toMap(GooglePlaceStats::getPlaceId, Function.identity()));
        return places.stream().map(place -> toGoogleItem(place, stats.get(place.getId()))).toList();
    }

    private GalleryFeedItemDTO toGoogleItem(GooglePlace place, GooglePlaceStats stats) {
        return new GalleryFeedItemDTO(
                GalleryPlaceType.GOOGLE_POI,
                place.getName(),
                place.getLocation().getY(),
                place.getLocation().getX(),
                stats == null ? null : sign(photosBucketName, stats.getCoverObjectName()),
                stats == null ? 0 : stats.getPhotoCount(),
                newest(stats),
                place.getId(),
                null,
                place.getAddress(),
                place.getRadiusMeters(),
                null,
                false,
                true,
                null,
                stats == null ? 0L : stats.getParticipantCount(),
                null
        );
    }

    public List<GalleryFeedItemDTO> toSpotItems(List<CustomPlace> places) {
        return toSpotItems(places, false, false);
    }

    /** Der angemeldete User; Fotos von Blockierten zählen für ihn nicht. */
    private static UUID viewerId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof User user ? user.getId() : new UUID(0, 0);
    }

    private static OffsetDateTime newest(PhotoStats stats) {
        return stats == null || stats.getNewestPhotoTimestamp() == null
                ? null : stats.getNewestPhotoTimestamp().atOffset(ZoneOffset.UTC);
    }

    /** Lädt die Foto-Zahlen aller Spots in einer einzigen Abfrage. */
    private List<GalleryFeedItemDTO> toSpotItems(List<CustomPlace> places, boolean includePrivate, boolean trending) {
        if (places.isEmpty()) {
            return List.of();
        }
        Map<UUID, SpotStats> stats = photoRepository
                .findSpotStats(places.stream().map(CustomPlace::getId).toList(), includePrivate, viewerId()).stream()
                .collect(Collectors.toMap(SpotStats::getPlaceId, Function.identity()));
        return places.stream().map(place -> toSpotItem(place, stats.get(place.getId()), trending)).toList();
    }

    private GalleryFeedItemDTO toSpotItem(CustomPlace place, SpotStats stats, boolean trending) {
        String cover = place.getCoverImageUrl();
        // Geschützte Spots zeigen nie ein Nutzerfoto als Cover
        if ((cover == null || cover.isBlank()) && stats != null && place.getAccessType() == PlaceAccessType.PUBLIC) {
            cover = stats.getCoverObjectName();
        }
        User owner = place.getOwner();

        return new GalleryFeedItemDTO(
                GalleryPlaceType.IRIS_SPOT,
                place.getName(),
                place.getLocation().getY(),
                place.getLocation().getX(),
                sign(photosBucketName, cover),
                stats == null ? 0 : stats.getPhotoCount(),
                newest(stats),
                null,
                place.getId(),
                null,
                place.getRadiusMeters(),
                place.getAccessType().name(),
                trending || place.isTrending(),
                place.isLiveNow(),
                place.getExpiresAt(),
                stats == null ? 0 : stats.getParticipantCount(),
                new UserDTO(owner.getId(), owner.getUsername(), sign(profileImagesBucketName, owner.getProfileImageUrl()))
        );
    }

    private String sign(String bucket, String objectName) {
        return objectName == null ? null : gcsStorageService.generateSignedUrl(bucket, objectName, 60, TimeUnit.MINUTES);
    }

    public GalleryFeedItemDTO getFeedItemForPlace(CustomPlace place) {
        return toSpotItems(List.of(place), true, false).get(0);
    }
}
