package com.iris.backend.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iris.backend.dto.HistoricalPointDTO;
import com.iris.backend.dto.PhotoResponseDTO;
import com.iris.backend.dto.PhotoUploadRequestDTO;
import com.iris.backend.dto.feed.GalleryPlaceType;
import com.iris.backend.model.*;
import com.iris.backend.model.enums.PhotoVisibility;
import com.iris.backend.repository.*;
import jakarta.validation.Validator;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.PrecisionModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class PhotoService {

    private static final int MAX_UPLOADS = 10;
    private static final int MAX_BATCH = 200;
    private static final int DEFAULT_RADIUS_METERS = 100;

    private final PhotoRepository photoRepository;
    private final GooglePlaceRepository googlePlaceRepository;
    private final GcsStorageService gcsStorageService;
    private final UserRepository userRepository;
    private final SpotAccessService spotAccessService;
    private final LocationHistoryService locationHistoryService;
    private final PhotoLikeRepository photoLikeRepository;
    private final FriendshipRepository friendshipRepository;
    private final FcmService fcmService;
    private final ObjectMapper objectMapper;
    private final Validator validator;
    private final TransactionTemplate tx;
    private final ChallengeCompletionRepository challengeCompletionRepository;
    private final CustomPlaceChallengeRepository challengeRepository;
    private final GeometryFactory geometryFactory = new GeometryFactory(new PrecisionModel(), 4326);
    private final String photosBucketName;
    private final String profileImagesBucketName;

    public PhotoService(
            PhotoRepository photoRepository,
            GooglePlaceRepository googlePlaceRepository,
            GcsStorageService gcsStorageService,
            UserRepository userRepository,
            SpotAccessService spotAccessService,
            LocationHistoryService locationHistoryService,
            PhotoLikeRepository photoLikeRepository,
            FriendshipRepository friendshipRepository,
            FcmService fcmService,
            ObjectMapper objectMapper,
            Validator validator,
            TransactionTemplate tx,
            ChallengeCompletionRepository challengeCompletionRepository,
            CustomPlaceChallengeRepository challengeRepository,
            @Value("${gcs.bucket.photos.name}") String photosBucketName,
            @Value("${gcs.bucket.profile-images.name}") String profileImagesBucketName
    ) {
        this.photoRepository = photoRepository;
        this.googlePlaceRepository = googlePlaceRepository;
        this.gcsStorageService = gcsStorageService;
        this.userRepository = userRepository;
        this.spotAccessService = spotAccessService;
        this.locationHistoryService = locationHistoryService;
        this.photoLikeRepository = photoLikeRepository;
        this.friendshipRepository = friendshipRepository;
        this.fcmService = fcmService;
        this.objectMapper = objectMapper;
        this.validator = validator;
        this.tx = tx;
        this.challengeCompletionRepository = challengeCompletionRepository;
        this.challengeRepository = challengeRepository;
        this.photosBucketName = photosBucketName;
        this.profileImagesBucketName = profileImagesBucketName;
    }

    // --- Hochladen ---

    private record Draft(Photo photo, CustomPlaceChallenge challenge) {}

    /**
     * Lädt alle Fotos hoch oder keines. Erst alles prüfen, dann hochladen, dann speichern.
     * Bewusst ohne @Transactional: der Upload soll keine Transaktion offen halten.
     */
    public List<UUID> upload(List<MultipartFile> files, List<PhotoUploadRequestDTO> requests, User uploader) throws IOException {
        if (requests == null || files.isEmpty() || files.size() > MAX_UPLOADS || files.size() != requests.size()) {
            throw badRequest("1 to " + MAX_UPLOADS + " files with one metadata entry each are required.");
        }
        Set<UUID> friendIds = friendshipRepository.findFriendIds(uploader.getId());
        List<Draft> drafts = requests.stream().map(request -> prepare(request, uploader, friendIds)).toList();

        List<String> uploaded = new ArrayList<>();
        try {
            for (int i = 0; i < drafts.size(); i++) {
                uploaded.add(gcsStorageService.uploadPhoto(files.get(i)));
                drafts.get(i).photo().setStorageUrl(uploaded.get(i));
            }
            tx.executeWithoutResult(status -> drafts.forEach(draft -> save(draft, uploader)));
        } catch (IOException | RuntimeException e) {
            uploaded.forEach(name -> gcsStorageService.deleteFile(photosBucketName, name));
            throw e;
        }
        notifyFriends(drafts, friendIds);
        return drafts.stream().map(draft -> draft.photo().getId()).toList();
    }

    private Draft prepare(PhotoUploadRequestDTO request, User uploader, Set<UUID> friendIds) {
        if (request == null || !validator.validate(request).isEmpty()) {
            throw badRequest("Invalid metadata.");
        }
        if (request.googlePlaceId() != null && request.customPlaceId() != null) {
            throw badRequest("A photo can only be linked to a Google Place or a Custom Place, not both.");
        }
        Photo photo = new Photo();
        photo.setUploader(uploader);
        photo.setVisibility(request.visibility());
        photo.setLocation(geometryFactory.createPoint(new Coordinate(request.longitude(), request.latitude())));

        if (request.googlePlaceId() != null) {
            GooglePlace place = googlePlaceRepository.findById(request.googlePlaceId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Place not found."));
            int radius = place.getRadiusMeters() == null ? DEFAULT_RADIUS_METERS : place.getRadiusMeters();
            SpotAccessService.requireOnSite(place.getLocation(), radius, photo.getLocation());
            photo.setGooglePlace(place);
        } else if (request.customPlaceId() != null) {
            photo.setCustomPlace(spotAccessService.requireUpload(request.customPlaceId(), uploader, photo.getLocation()));
        }

        OffsetDateTime now = OffsetDateTime.now();
        photo.setExpiresAt(request.visibility() == PhotoVisibility.PUBLIC ? now.plusHours(48) : now.plusDays(7));
        CustomPlaceChallenge challenge = null;
        if (request.challengeId() != null) {
            challenge = challengeRepository.findByIdAndCustomPlaceChallengesActivatedTrue(request.challengeId())
                    .filter(c -> c.getCustomPlace().getId().equals(request.customPlaceId()))
                    .orElseThrow(() -> badRequest("Challenge does not belong to this spot."));
            // Challenge-Fotos bleiben in der Rangliste, bis der Spot abläuft
            if (challenge.getCustomPlace().getExpiresAt().isAfter(photo.getExpiresAt())) {
                photo.setExpiresAt(challenge.getCustomPlace().getExpiresAt());
            }
        }

        if (isForFriends(photo) && request.friendIds() != null && !request.friendIds().isEmpty()) {
            photo.setRecipientsOnly(true);
            photo.getRecipientIds().addAll(request.friendIds());
            photo.getRecipientIds().retainAll(friendIds);
        }
        return new Draft(photo, challenge);
    }

    private void save(Draft draft, User uploader) {
        Photo photo = photoRepository.save(draft.photo());
        if (draft.challenge() != null) {
            ChallengeCompletion completion = new ChallengeCompletion();
            completion.setChallenge(draft.challenge());
            completion.setUser(uploader);
            completion.setPhoto(photo);
            challengeCompletionRepository.save(completion);
        }
        if (!photo.getRecipientIds().isEmpty()) {
            friendshipRepository.addInteractions(uploader.getId(), photo.getRecipientIds(), OffsetDateTime.now());
        }
    }

    private void notifyFriends(List<Draft> drafts, Set<UUID> friendIds) {
        if (drafts.stream().noneMatch(draft -> isForFriends(draft.photo()))) {
            return;
        }
        List<User> friends = userRepository.findAllById(friendIds);
        for (Draft draft : drafts) {
            Photo photo = draft.photo();
            List<String> tokens = friends.stream()
                    .filter(friend -> !photo.isRecipientsOnly() || photo.getRecipientIds().contains(friend.getId()))
                    .map(User::getFcmToken)
                    .filter(token -> token != null && !token.isBlank())
                    .toList();
            if (isForFriends(photo) && !tokens.isEmpty()) {
                fcmService.sendNewPhotoNotification(tokens, photo);
            }
        }
    }

    private static boolean isForFriends(Photo photo) {
        return photo.getVisibility() != PhotoVisibility.PUBLIC;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    // --- Löschen ---

    /** Erst die Datenbank, dann die Datei: eine verwaiste Datei ist harmloser als ein kaputtes Foto. */
    public void deletePhoto(UUID photoId, User currentUser) {
        Photo photo = photoRepository.findById(photoId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Photo not found."));
        if (!photo.getUploader().getId().equals(currentUser.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the uploader may delete a photo.");
        }
        tx.executeWithoutResult(status -> {
            photoLikeRepository.deleteByPhoto(photoId);
            challengeCompletionRepository.deleteByPhoto(photoId);
            photoRepository.deleteById(photoId);
        });
        gcsStorageService.deleteFile(photosBucketName, photo.getStorageUrl());
    }

    // --- Lesen ---

    /** In der Reihenfolge der IDs; was man nicht sehen darf, fehlt. */
    @Transactional(readOnly = true)
    public List<PhotoResponseDTO> getPhotoDTOsByIds(List<UUID> photoIds, User currentUser) {
        List<UUID> ids = photoIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.size() > MAX_BATCH) {
            throw badRequest("At most " + MAX_BATCH + " photos per request.");
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<UUID, Photo> visible = photoRepository.findVisible(ids, currentUser.getId(), OffsetDateTime.now()).stream()
                .collect(Collectors.toMap(Photo::getId, Function.identity()));
        return toPhotoResponseDTOs(ids.stream().map(visible::get).filter(Objects::nonNull).toList());
    }

    private List<PhotoResponseDTO> toPhotoResponseDTOs(List<Photo> photos) {
        if (photos.isEmpty()) {
            return List.of();
        }
        Map<UUID, Integer> likes = photoLikeRepository.countByPhotoIds(photos.stream().map(Photo::getId).toList()).stream()
                .collect(Collectors.toMap(PhotoLikeRepository.LikeCount::getPhotoId, PhotoLikeRepository.LikeCount::getLikes));
        return photos.stream().map(photo -> toPhotoResponseDTO(photo, likes.getOrDefault(photo.getId(), 0))).toList();
    }

    // === GOOGLE PLACES ===

    /**
     * Holt Fotos von ANDEREN (Public).
     */
    @Transactional(readOnly = true)
    public List<PhotoResponseDTO> findHistoricalPhotosForGooglePlaceFromOthers(Long googlePlaceId, List<HistoricalPointDTO> history, User currentUser) {
        history = locationHistoryService.check(history, currentUser);
        if (history.isEmpty()) return List.of();
        try {
            String historyJson = objectMapper.writeValueAsString(history);
            // Ruft die neue Repo-Methode mit excludeUserId auf
            List<Photo> photos = photoRepository.findPhotosForGooglePlaceMatchingHistoricalBatchFromOthers(
                    googlePlaceId, historyJson, currentUser.getId()
            );
            return toPhotoResponseDTOs(photos);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Error processing historical photo data", e);
        }
    }

    /**
     * Holt NUR MEINE Fotos.
     */
    @Transactional(readOnly = true)
    public List<PhotoResponseDTO> findHistoricalPhotosForGooglePlaceFromUser(Long googlePlaceId, List<HistoricalPointDTO> history, User currentUser) {
        if (history == null || history.isEmpty()) return List.of();
        try {
            String historyJson = objectMapper.writeValueAsString(history);
            // Ruft die neue Repo-Methode mit targetUserId auf
            List<Photo> photos = photoRepository.findPhotosForGooglePlaceMatchingHistoricalBatchFromUser(
                    googlePlaceId, historyJson, currentUser.getId()
            );
            return toPhotoResponseDTOs(photos);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Error processing historical photo data", e);
        }
    }


    // === CUSTOM PLACES ===

    /**
     * Holt Fotos von ANDEREN (Public) für Custom Places.
     */
    @Transactional(readOnly = true)
    public List<PhotoResponseDTO> findHistoricalPhotosForCustomPlaceFromOthers(UUID customPlaceId, List<HistoricalPointDTO> history, User currentUser) {
        spotAccessService.requireAccess(customPlaceId, currentUser);
        history = locationHistoryService.check(history, currentUser);
        if (history.isEmpty()) return List.of();
        try {
            String historyJson = objectMapper.writeValueAsString(history);
            List<Photo> photos = photoRepository.findPhotosForCustomPlaceMatchingHistoricalBatchFromOthers(
                    customPlaceId, historyJson, currentUser.getId()
            );
            return toPhotoResponseDTOs(photos);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Error processing historical photo data", e);
        }
    }

    /**
     * Holt NUR MEINE Fotos für Custom Places.
     */
    @Transactional(readOnly = true)
    public List<PhotoResponseDTO> findHistoricalPhotosForCustomPlaceFromUser(UUID customPlaceId, List<HistoricalPointDTO> history, User currentUser) {
        if (history == null || history.isEmpty()) return List.of();
        try {
            String historyJson = objectMapper.writeValueAsString(history);
            List<Photo> photos = photoRepository.findPhotosForCustomPlaceMatchingHistoricalBatchFromUser(
                    customPlaceId, historyJson, currentUser.getId()
            );
            return toPhotoResponseDTOs(photos);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Error processing historical photo data", e);
        }
    }

    /**
     * Wandelt eine Photo-Entity in das (jetzt saubere) PhotoResponseDTO um.
     * Diese Methode befüllt die neuen polymorphen Place-Felder korrekt.
     *
     * @param photo the photo entity to be converted into a PhotoResponseDTO
     * @return a PhotoResponseDTO containing detailed information about the photo, including signed URLs,
     * uploader details, place information (polymorphic), and dynamically loaded like count
     */
    public PhotoResponseDTO toPhotoResponseDTO(Photo photo, int currentLikeCount) {
        User uploader = photo.getUploader();

        // 1. Signierte URLs generieren
        String signedPhotoUrl = gcsStorageService.generateSignedUrl(
                photosBucketName,
                photo.getStorageUrl(),
                15,
                TimeUnit.MINUTES
        );
        String signedProfileImageUrl = gcsStorageService.generateSignedUrl(
                profileImagesBucketName,
                uploader.getProfileImageUrl(),
                15,
                TimeUnit.MINUTES
        );

        // 2. NEUE Logik: Polymorphe Place-Informationen bestimmen
        GalleryPlaceType placeType = null;
        Long googlePlaceId = null;
        UUID customPlaceId = null;
        String placeName = "Friends Feed"; // Standard, falls weder POI noch Spot

        if (photo.getGooglePlace() != null) {
            placeType = GalleryPlaceType.GOOGLE_POI;
            googlePlaceId = photo.getGooglePlace().getId();
            placeName = photo.getGooglePlace().getName();
        } else if (photo.getCustomPlace() != null) {
            placeType = GalleryPlaceType.IRIS_SPOT;
            customPlaceId = photo.getCustomPlace().getId();
            placeName = photo.getCustomPlace().getName();
        }
        // (Wenn beide null sind, war es ein "FRIENDS" Upload ohne Ort -> placeName bleibt "Friends Feed")

        // 3. Das NEUE DTO zurückgeben
        return new PhotoResponseDTO(
                photo.getId(),
                signedPhotoUrl,
                photo.getUploadedAt(),
                placeType,
                googlePlaceId,
                customPlaceId,
                placeName,
                uploader.getId(),
                uploader.getUsername(),
                signedProfileImageUrl,
                currentLikeCount
        );
    }

    /**
     * Uploads photos with associated metadata and returns a list of responses containing
     * the IDs of the uploaded photos. Each photo is uploaded based on the information
     * provided in the corresponding request DTO.
     *
     * @param files       an array of {@code MultipartFile} representing the photos to be uploaded.
     * @param requests    a list of {@code PhotoUploadRequestDTO} containing metadata for each photo,
     *                    such as location and visibility settings.
     * @param currentUser the {@code User} who is uploading the photos.
     * @return a list of {@code PhotoUploadResponse} containing the IDs of the successfully uploaded photos.
     * @throws IOException if an error occurs during file processing.
     */
}
