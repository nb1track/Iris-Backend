package com.iris.backend.service;

import com.google.firebase.auth.FirebaseToken;
import com.iris.backend.dto.*;
import com.iris.backend.model.User;
import com.iris.backend.repository.BlockedNumberRepository;
import com.iris.backend.repository.FriendshipRepository;
import com.iris.backend.repository.PhotoRepository;
import com.iris.backend.repository.UserRepository;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.PrecisionModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Service
public class UserService {

    private static final Logger logger = LoggerFactory.getLogger(UserService.class);
    private static final int MAX_PAGE_SIZE = 50;

    private final UserRepository userRepository;
    private final PhotoRepository photoRepository;
    private final FriendshipRepository friendshipRepository;
    private final BlockedNumberRepository blockedNumberRepository;
    private final GcsStorageService gcsStorageService;
    private final TransactionTemplate tx;
    private final GeometryFactory geometryFactory = new GeometryFactory(new PrecisionModel(), 4326);
    private final String photosBucketName;
    private final String profileImagesBucketName;

    public UserService(UserRepository userRepository,
                       PhotoRepository photoRepository,
                       FriendshipRepository friendshipRepository,
                       BlockedNumberRepository blockedNumberRepository,
                       GcsStorageService gcsStorageService,
                       TransactionTemplate tx,
                       @Value("${gcs.bucket.photos.name}") String photosBucketName,
                       @Value("${gcs.bucket.profile-images.name}") String profileImagesBucketName) {
        this.userRepository = userRepository;
        this.photoRepository = photoRepository;
        this.friendshipRepository = friendshipRepository;
        this.blockedNumberRepository = blockedNumberRepository;
        this.gcsStorageService = gcsStorageService;
        this.tx = tx;
        this.photosBucketName = photosBucketName;
        this.profileImagesBucketName = profileImagesBucketName;
    }

    // --- Registrieren ---

    public boolean checkAllowed(String phoneNumber) {
        return phoneNumber != null && !phoneNumber.isBlank() && !blockedNumberRepository.existsByPhoneNumber(phoneNumber);
    }

    // Bewusst ohne @Transactional, damit sich der Konflikt bei gleichzeitigen Registrierungen abfangen lässt.
    public UserDTO register(FirebaseToken token, SignUpRequestDTO request) {
        // Nur die von Firebase per SMS bestätigte Nummer zählt, sonst liesse sich die Sperrliste umgehen
        if (!(token.getClaims().get("phone_number") instanceof String phoneNumber) || phoneNumber.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Phone number is not verified.");
        }
        if (!checkAllowed(phoneNumber)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This phone number is blocked.");
        }
        if (userRepository.findByFirebaseUid(token.getUid()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "User already exists.");
        }
        requireFreeUsername(request.username());

        User user = new User();
        user.setFirebaseUid(token.getUid());
        user.setEmail(token.getEmail());
        user.setPhoneNumber(phoneNumber);
        user.setUsername(request.username());
        user.setFirstname(request.firstname().strip());
        user.setLastname(request.lastname().strip());
        user.setProfileImageUrl(uploadSignUpImage(request.base64Image()));
        try {
            return getUserProfile(userRepository.saveAndFlush(user));
        } catch (DataIntegrityViolationException e) {
            gcsStorageService.deleteFile(profileImagesBucketName, user.getProfileImageUrl());
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Username or email is already taken.");
        }
    }

    /** An einem kaputten Bild soll die Registrierung nicht scheitern. */
    private String uploadSignUpImage(String base64) {
        if (base64 == null || base64.isBlank()) {
            return null;
        }
        try {
            // Allenfalls mit Vorspann wie "data:image/png;base64,"
            return gcsStorageService.uploadProfileImage(Base64.getDecoder().decode(base64.substring(base64.indexOf(',') + 1)));
        } catch (IllegalArgumentException | ResponseStatusException e) {
            logger.warn("Ignoring invalid profile image on signup: {}", e.getMessage());
            return null;
        }
    }

    // --- Profil ---

    public UserDTO getUserProfile(User user) {
        return new UserDTO(user.getId(), user.getUsername(), signProfileImage(user));
    }

    public MyProfileDTO getMyProfile(User user) {
        return new MyProfileDTO(user.getId(), user.getUsername(), user.getFirstname(), user.getLastname(), signProfileImage(user));
    }

    public MyProfileDTO updateProfile(User currentUser, UpdateProfileRequestDTO request) {
        User user = userRepository.findById(currentUser.getId()).orElseThrow();
        if (request.username() != null) {
            // Nur Gross-/Kleinschreibung ändern ist immer erlaubt
            if (!request.username().equalsIgnoreCase(user.getUsername())) {
                requireFreeUsername(request.username());
            }
            user.setUsername(request.username());
        }
        if (request.firstname() != null) user.setFirstname(request.firstname().strip());
        if (request.lastname() != null) user.setLastname(request.lastname().strip());
        try {
            return getMyProfile(userRepository.saveAndFlush(user));
        } catch (DataIntegrityViolationException e) {
            throw usernameTaken();
        }
    }

    /** Erst das neue Bild hochladen, dann das alte löschen. */
    public UserDTO updateProfileImage(User user, byte[] image) {
        String oldName = user.getProfileImageUrl();
        String newName = gcsStorageService.uploadProfileImage(image);
        tx.executeWithoutResult(status -> userRepository.setProfileImage(user.getId(), newName));
        gcsStorageService.deleteFile(profileImagesBucketName, oldName);
        user.setProfileImageUrl(newName);
        return getUserProfile(user);
    }

    @Transactional
    public void updateFcmToken(User user, String token) {
        // Meldet sich auf demselben Handy jemand anderes an, soll der Vorgänger dort keine Pushs mehr bekommen
        userRepository.removeFcmTokenFromOthers(user.getId(), token);
        userRepository.setFcmToken(user.getId(), token);
    }

    @Transactional(readOnly = true)
    public UserDataExportDTO exportUserData(User user) {
        Point location = user.getLastLocation();
        return new UserDataExportDTO(
                user.getId(), user.getUsername(), user.getFirstname(), user.getLastname(), user.getEmail(), user.getPhoneNumber(),
                user.getCreatedAt(),
                location == null ? null : location.getY(),
                location == null ? null : location.getX(),
                user.getLastLocationUpdatedAt(),
                photoRepository.findAllByUploader(user).stream().map(p -> new ExportedPhotoDTO(
                        p.getId(),
                        gcsStorageService.generateSignedUrl(photosBucketName, p.getStorageUrl(), 60, TimeUnit.MINUTES),
                        p.getVisibility(), p.getUploadedAt(), p.getLocation().getY(), p.getLocation().getX())).toList(),
                friendshipRepository.findFriends(user.getId()).stream()
                        .map(friend -> new ExportedFriendshipDTO(friend.getId(), friend.getUsername())).toList());
    }

    // --- Andere finden ---

    @Transactional
    public void updateUserLocation(User user, LocationUpdateRequestDTO request) {
        Point location = geometryFactory.createPoint(new Coordinate(request.longitude(), request.latitude()));
        userRepository.setLocation(user.getId(), location, OffsetDateTime.now());
    }

    /** Fremde in der Nähe des zuletzt gemeldeten eigenen Standorts. */
    public List<UserDTO> getNearbyUsers(User user) {
        return userRepository.findStrangersNearby(user.getId()).stream().map(this::getUserProfile).toList();
    }

    public Page<UserDTO> searchUsers(String query, User currentUser, int page, int size) {
        String escaped = query.strip().replace("!", "!!").replace("%", "!%").replace("_", "!_");
        return userRepository.searchUsers(escaped, currentUser.getId(), PageRequest.of(page, Math.min(size, MAX_PAGE_SIZE)))
                .map(this::getUserProfile);
    }

    // --- Helfer ---

    private String signProfileImage(User user) {
        String objectName = user.getProfileImageUrl();
        return objectName == null || objectName.isBlank() ? null
                : gcsStorageService.generateSignedUrl(profileImagesBucketName, objectName, 15, TimeUnit.MINUTES);
    }

    private void requireFreeUsername(String username) {
        if (userRepository.isUsernameTaken(username)) {
            throw usernameTaken();
        }
    }

    private static ResponseStatusException usernameTaken() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Username is already taken.");
    }
}
