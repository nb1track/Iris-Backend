package com.iris.backend.service;

import com.iris.backend.dto.UserDTO;
import com.iris.backend.model.CustomPlace;
import com.iris.backend.model.User;
import com.iris.backend.model.enums.PlaceAccessType;
import com.iris.backend.model.enums.SpotAccessStatus;
import com.iris.backend.repository.CustomPlaceAccessRepository;
import com.iris.backend.repository.CustomPlaceRepository;
import org.locationtech.jts.geom.Point;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Wer darf was an einem Iris Spot? Alle Prüfungen laufen hier durch. */
@Service
public class SpotAccessService {

    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder();
    private static final double EARTH_RADIUS_METERS = 6_371_000;
    /** Kreis um den User; steht als 50 auch in den SQL-Abfragen. */
    static final double USER_RADIUS_METERS = 50;

    private final CustomPlaceRepository placeRepository;
    private final CustomPlaceAccessRepository accessRepository;
    private final UserService userService;

    public SpotAccessService(CustomPlaceRepository placeRepository,
                             CustomPlaceAccessRepository accessRepository,
                             UserService userService) {
        this.placeRepository = placeRepository;
        this.accessRepository = accessRepository;
        this.userService = userService;
    }

    // --- Prüfungen ---

    public CustomPlace requireOwner(UUID placeId, User user) {
        CustomPlace place = getPlace(placeId);
        if (!isOwner(place, user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the owner may do this.");
        }
        return place;
    }

    public CustomPlace requireAccess(UUID placeId, User user) {
        CustomPlace place = getPlace(placeId);
        requireAccess(place, user);
        return place;
    }

    public void requireAccess(CustomPlace place, User user) {
        if (!hasAccess(place, user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "No access to this spot.");
        }
    }

    public boolean hasAccess(CustomPlace place, User user) {
        return getStatus(place, user) == SpotAccessStatus.GRANTED;
    }

    public void requireRunning(CustomPlace place) {
        if (!place.isLiveNow() || !place.getExpiresAt().isAfter(OffsetDateTime.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Spot is not live.");
        }
    }

    /** Hochladen darf, wer Zugang hat und vor Ort ist, solange der Spot läuft. */
    public CustomPlace requireUpload(UUID placeId, User user, Point photoLocation) {
        CustomPlace place = requireAccess(placeId, user);
        requireRunning(place);
        requireOnSite(place.getLocation(), place.getRadiusMeters(), photoLocation);
        return place;
    }

    /** Der Kreis des Orts (je nach Ort verschieden gross) und der kleine Kreis um den User müssen sich überschneiden. */
    static void requireOnSite(Point place, double radiusMeters, Point user) {
        if (distanceMeters(place, user) > radiusMeters + USER_RADIUS_METERS) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You must be at the spot to upload a photo.");
        }
    }

    // --- Zugang erhalten und verwalten ---

    public SpotAccessStatus getStatus(UUID placeId, User user) {
        return getStatus(getPlace(placeId), user);
    }

    // Bewusst ohne @Transactional: der gezählte Fehlversuch darf beim 403 nicht zurückgerollt werden.
    public SpotAccessStatus enter(UUID placeId, String accessKey, User user) {
        CustomPlace place = getPlace(placeId);
        SpotAccessStatus current = getStatus(place, user);
        if (current == SpotAccessStatus.GRANTED) {
            return current;
        }
        if (place.getAccessType() == PlaceAccessType.ON_REQUEST) {
            return setStatus(placeId, user, SpotAccessStatus.PENDING);
        }
        if (accessRepository.registerAttempt(placeId, user.getId()) == 0) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many attempts. Try again in 15 minutes.");
        }
        if (accessKey == null || place.getAccessKey() == null || !ENCODER.matches(accessKey, place.getAccessKey())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Wrong access key.");
        }
        return setStatus(placeId, user, SpotAccessStatus.GRANTED);
    }

    public List<UserDTO> getRequests(UUID placeId, User owner) {
        requireOwner(placeId, owner);
        return accessRepository.findRequesters(placeId).stream().map(userService::getUserProfile).toList();
    }

    public void acceptRequest(UUID placeId, UUID userId, User owner) {
        requireOwner(placeId, owner);
        if (accessRepository.acceptRequest(placeId, userId) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No pending request from this user.");
        }
    }

    /** Lehnt eine Anfrage ab oder entzieht einen bestehenden Zugang. */
    public void revoke(UUID placeId, UUID userId, User owner) {
        requireOwner(placeId, owner);
        accessRepository.revoke(placeId, userId);
    }

    static String hash(String accessKey) {
        return ENCODER.encode(accessKey);
    }

    // --- Helfer ---

    private CustomPlace getPlace(UUID placeId) {
        return placeRepository.findById(placeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Spot not found."));
    }

    private static boolean isOwner(CustomPlace place, User user) {
        return place.getOwner().getId().equals(user.getId());
    }

    private SpotAccessStatus getStatus(CustomPlace place, User user) {
        if (place.getAccessType() == PlaceAccessType.PUBLIC || isOwner(place, user)) {
            return SpotAccessStatus.GRANTED;
        }
        return accessRepository.findStatus(place.getId(), user.getId()).orElse(SpotAccessStatus.NONE);
    }

    private SpotAccessStatus setStatus(UUID placeId, User user, SpotAccessStatus status) {
        accessRepository.setStatus(placeId, user.getId(), status.name());
        return status;
    }

    /** Haversine. Point.distance() von JTS rechnet in Grad, nicht in Metern. */
    static double distanceMeters(Point a, Point b) {
        return distanceMeters(a.getY(), a.getX(), b.getY(), b.getX());
    }

    static double distanceMeters(double latA, double lonA, double latB, double lonB) {
        double lat1 = Math.toRadians(latA), lat2 = Math.toRadians(latB);
        double sinLat = Math.sin((lat2 - lat1) / 2);
        double sinLon = Math.sin(Math.toRadians(lonB - lonA) / 2);
        double h = sinLat * sinLat + Math.cos(lat1) * Math.cos(lat2) * sinLon * sinLon;
        return 2 * EARTH_RADIUS_METERS * Math.asin(Math.min(1, Math.sqrt(h)));
    }
}
