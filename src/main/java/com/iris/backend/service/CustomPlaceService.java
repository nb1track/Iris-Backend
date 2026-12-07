package com.iris.backend.service;

import com.iris.backend.dto.CreateCustomPlaceRequestDTO;
import com.iris.backend.dto.ParticipantDTO;
import com.iris.backend.dto.UpdateCustomPlaceRequestDTO;
import com.iris.backend.model.CustomPlace;
import com.iris.backend.model.User;
import com.iris.backend.model.enums.PlaceAccessType;
import com.iris.backend.repository.CustomPlaceAccessRepository;
import com.iris.backend.repository.CustomPlaceRepository;
import com.iris.backend.repository.FriendshipRepository;
import com.iris.backend.repository.PhotoRepository;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
public class CustomPlaceService {

    private static final double MAX_CREATE_DISTANCE_METERS = 200;
    private static final int MIN_ACCESS_KEY_LENGTH = 4;

    private final CustomPlaceRepository customPlaceRepository;
    private final PhotoRepository photoRepository;
    private final FriendshipRepository friendshipRepository;
    private final GcsStorageService gcsStorageService;
    private final SpotAccessService spotAccessService;
    private final ChallengeService challengeService;
    private final CustomPlaceAccessRepository customPlaceAccessRepository;
    private final GeometryFactory geometryFactory;
    private final String photosBucketName;
    private final String profileImagesBucketName;

    public CustomPlaceService(
            CustomPlaceRepository customPlaceRepository,
            PhotoRepository photoRepository,
            FriendshipRepository friendshipRepository,
            GcsStorageService gcsStorageService,
            SpotAccessService spotAccessService,
            ChallengeService challengeService,
            CustomPlaceAccessRepository customPlaceAccessRepository,
            GeometryFactory geometryFactory,
            @Value("${gcs.bucket.photos.name}") String photosBucketName,
            @Value("${gcs.bucket.profile-images.name}") String profileImagesBucketName
    ) {
        this.customPlaceRepository = customPlaceRepository;
        this.photoRepository = photoRepository;
        this.friendshipRepository = friendshipRepository;
        this.gcsStorageService = gcsStorageService;
        this.spotAccessService = spotAccessService;
        this.challengeService = challengeService;
        this.customPlaceAccessRepository = customPlaceAccessRepository;
        this.geometryFactory = geometryFactory;
        this.photosBucketName = photosBucketName;
        this.profileImagesBucketName = profileImagesBucketName;
    }

    // Bewusst ohne @Transactional: der Upload soll keine DB-Verbindung blockieren.
    public CustomPlace createCustomPlace(CreateCustomPlaceRequestDTO request, MultipartFile coverImage, User creator) throws IOException {
        Point location = geometryFactory.createPoint(new Coordinate(request.longitude(), request.latitude()));
        if (creator.getLastLocation() == null
                || SpotAccessService.distanceMeters(creator.getLastLocation(), location) > MAX_CREATE_DISTANCE_METERS) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You must be near the location to create a spot.");
        }
        if (coverImage.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cover image is empty.");
        }

        CustomPlace place = new CustomPlace();
        place.setCreator(creator);
        place.setOwner(creator);
        place.setName(request.name());
        place.setLocation(location);
        place.setRadiusMeters(request.radiusMeters());
        setAccess(place, request.accessType(), request.accessKey());
        place.setTrending(Boolean.TRUE.equals(request.isTrending()));
        place.setChallengesActivated(Boolean.TRUE.equals(request.challengesActivated()));
        // Ohne Termin geht der Spot sofort live
        place.setLive(request.isLive() || request.scheduledLiveAt() == null);
        place.setScheduledLiveAt(place.isLive() ? null : request.scheduledLiveAt());
        OffsetDateTime start = place.isLiveNow() ? OffsetDateTime.now() : place.getScheduledLiveAt();
        place.setExpiresAt(start.plusDays(request.durationDays()));

        place.setCoverImageUrl(gcsStorageService.uploadPhoto(coverImage));
        return saveOrDeleteUpload(place, place.getCoverImageUrl());
    }

    // Bewusst ohne @Transactional: siehe oben. Das alte Cover wird erst nach dem Speichern gelöscht.
    public CustomPlace updateCustomPlace(UUID placeId, UpdateCustomPlaceRequestDTO request, MultipartFile coverImage, User currentUser) throws IOException {
        CustomPlace place = spotAccessService.requireOwner(placeId, currentUser);

        // Radius und Dauer sind bezahlt: verkleinern ja, gratis vergrössern nein
        if (request.radiusMeters() != null
                && SpotPricing.radiusPrice(request.radiusMeters()) > SpotPricing.radiusPrice(place.getRadiusMeters())
                || request.expiresAt() != null && request.expiresAt().isAfter(place.getExpiresAt())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A larger radius or longer duration must be paid for.");
        }

        if (request.name() != null) place.setName(request.name());
        if (request.radiusMeters() != null) place.setRadiusMeters(request.radiusMeters());
        setAccess(place, request.accessType(), request.accessKey());
        if (request.expiresAt() != null) place.setExpiresAt(request.expiresAt());
        if (request.challengesActivated() != null) place.setChallengesActivated(request.challengesActivated());

        if (Boolean.TRUE.equals(request.isLive())) {
            place.setLive(true);
            place.setScheduledLiveAt(null);
        } else if (request.scheduledLiveAt() != null) {
            place.setLive(false);
            place.setScheduledLiveAt(request.scheduledLiveAt());
        } else if (Boolean.FALSE.equals(request.isLive())) {
            // Ein bereits verstrichener Termin würde den Spot sofort wieder live schalten
            if (place.isLiveNow()) place.setScheduledLiveAt(null);
            place.setLive(false);
        }
        requireScheduleBeforeExpiry(place);

        if (coverImage == null || coverImage.isEmpty()) {
            return customPlaceRepository.save(place);
        }
        String oldCover = place.getCoverImageUrl();
        String newCover = gcsStorageService.uploadPhoto(coverImage);
        place.setCoverImageUrl(newCover);
        CustomPlace saved = saveOrDeleteUpload(place, newCover);
        gcsStorageService.deleteFile(photosBucketName, oldCover);
        return saved;
    }

    @Transactional(readOnly = true)
    public List<ParticipantDTO> getParticipants(UUID placeId, User currentUser) {
        spotAccessService.requireOwner(placeId, currentUser);
        List<User> participants = photoRepository.findUploadersByCustomPlaceId(placeId);
        Set<UUID> friendIds = friendshipRepository.findFriendIds(currentUser.getId());

        return participants.stream()
                .map(user -> new ParticipantDTO(
                        user.getId(),
                        user.getUsername(),
                        user.getProfileImageUrl() == null ? null : gcsStorageService.generateSignedUrl(
                                profileImagesBucketName, user.getProfileImageUrl(), 15, TimeUnit.MINUTES),
                        friendIds.contains(user.getId())))
                .toList();
    }

    /** Löscht den Spot samt Challenges und Zugängen. Die Fotos bleiben bei ihren Uploadern. */
    @Transactional
    public void deleteCustomPlace(UUID placeId, User currentUser) {
        CustomPlace place = spotAccessService.requireOwner(placeId, currentUser);
        deleteRows(placeId);
        gcsStorageService.deleteFile(photosBucketName, place.getCoverImageUrl());
    }

    /** Nur die Datenbank, ohne Prüfung und ohne Cover-Datei. */
    @Transactional
    public void deleteRows(UUID placeId) {
        challengeService.deleteAllOfPlace(placeId);
        customPlaceAccessRepository.deleteByPlace(placeId);
        photoRepository.detachFromCustomPlace(placeId);
        customPlaceRepository.deleteById(placeId);
        customPlaceRepository.flush();
    }

    private static void setAccess(CustomPlace place, PlaceAccessType type, String accessKey) {
        if (type != null) place.setAccessType(type);
        boolean needsKey = place.getAccessType() == PlaceAccessType.PASSWORD || place.getAccessType() == PlaceAccessType.QR_CODE;
        if (!needsKey) {
            return;
        }
        if (accessKey != null ? accessKey.length() < MIN_ACCESS_KEY_LENGTH : place.getAccessKey() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "accessKey with at least " + MIN_ACCESS_KEY_LENGTH + " characters required.");
        }
        if (accessKey != null) place.setAccessKey(SpotAccessService.hash(accessKey));
    }

    private CustomPlace saveOrDeleteUpload(CustomPlace place, String uploadedObject) {
        try {
            return customPlaceRepository.save(place);
        } catch (RuntimeException e) {
            gcsStorageService.deleteFile(photosBucketName, uploadedObject);
            throw e;
        }
    }

    private static void requireScheduleBeforeExpiry(CustomPlace place) {
        OffsetDateTime start = place.getScheduledLiveAt();
        if (start != null && !start.isBefore(place.getExpiresAt())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "scheduledLiveAt must be before expiresAt.");
        }
    }
}
