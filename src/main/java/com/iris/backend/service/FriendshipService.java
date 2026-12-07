package com.iris.backend.service;

import com.iris.backend.dto.*;
import com.iris.backend.dto.feed.GalleryFeedItemDTO;
import com.iris.backend.model.CustomPlace;
import com.iris.backend.model.Friendship;
import com.iris.backend.model.GooglePlace;
import com.iris.backend.model.User;
import com.iris.backend.model.enums.FriendshipStatus;
import com.iris.backend.repository.*;
import com.iris.backend.repository.CustomPlaceRepository.UserAtSpot;
import com.iris.backend.repository.GooglePlaceRepository.UserAtGooglePlace;
import org.locationtech.jts.geom.Point;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static java.util.stream.Collectors.*;

@Service
public class FriendshipService {

    private static final int LOCATION_MAX_AGE_MINUTES = 5;
    private static final double NEARBY_METERS = 100;
    private static final int PINGS_PER_MINUTE_AND_FRIEND = 1;
    private static final int LOCATION_REFRESHES_PER_MINUTE = 6;

    private final UserRepository userRepository;
    private final FriendshipRepository friendshipRepository;
    private final UserBlockRepository userBlockRepository;
    private final GooglePlaceRepository googlePlaceRepository;
    private final CustomPlaceRepository customPlaceRepository;
    private final GalleryFeedService galleryFeedService;
    private final UserService userService;
    private final FcmService fcmService;
    private final RateLimiter rateLimiter;

    public FriendshipService(UserRepository userRepository,
                             FriendshipRepository friendshipRepository,
                             UserBlockRepository userBlockRepository,
                             GooglePlaceRepository googlePlaceRepository,
                             CustomPlaceRepository customPlaceRepository,
                             GalleryFeedService galleryFeedService,
                             UserService userService,
                             FcmService fcmService,
                             RateLimiter rateLimiter) {
        this.userRepository = userRepository;
        this.friendshipRepository = friendshipRepository;
        this.userBlockRepository = userBlockRepository;
        this.googlePlaceRepository = googlePlaceRepository;
        this.customPlaceRepository = customPlaceRepository;
        this.galleryFeedService = galleryFeedService;
        this.userService = userService;
        this.fcmService = fcmService;
        this.rateLimiter = rateLimiter;
    }

    // --- Freundesliste ---

    /** Die Freunde, mit denen man am meisten zu tun hat, zuerst. */
    public List<UserDTO> getFriends(User user) {
        return toDTOs(friendshipRepository.findFriends(user.getId()));
    }

    @Transactional
    public void removeFriend(User user, UUID friendId) {
        delete(requireFriendship(user, friendId, HttpStatus.NOT_FOUND));
    }

    // --- Anfragen ---

    // Bewusst ohne @Transactional, damit sich der Konflikt bei gleichzeitigen Anfragen abfangen lässt.
    public FriendRequestResultDTO sendFriendRequest(User requester, UUID addresseeId) {
        if (requester.getId().equals(addresseeId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "You cannot add yourself.");
        }
        // Blockierte sollen nicht merken, dass sie blockiert sind: gleiche Antwort wie "gibt es nicht"
        User addressee = userRepository.findById(addresseeId)
                .filter(u -> !userBlockRepository.existsBetween(requester.getId(), addresseeId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found."));

        Friendship existing = friendshipRepository.findBetween(requester.getId(), addresseeId).orElse(null);
        if (existing != null) {
            if (existing.getStatus() == FriendshipStatus.PENDING && isFrom(existing, addresseeId)) {
                return accept(existing, requester); // beide wollen -> sofort befreundet
            }
            throw alreadyExists();
        }

        // Sortierte Reihenfolge, damit der Unique-Constraint A->B und B->A als dasselbe erkennt
        boolean requesterFirst = requester.getId().compareTo(addresseeId) < 0;
        Friendship friendship = new Friendship();
        friendship.setUserOne(requesterFirst ? requester : addressee);
        friendship.setUserTwo(requesterFirst ? addressee : requester);
        friendship.setStatus(FriendshipStatus.PENDING);
        friendship.setActionUser(requester);
        try {
            friendshipRepository.saveAndFlush(friendship);
        } catch (DataIntegrityViolationException e) {
            throw alreadyExists();
        }
        fcmService.sendFriendNotification(addressee.getFcmToken(), "FRIEND_REQUEST", requester);
        return new FriendRequestResultDTO(friendship.getId(), FriendshipStatus.PENDING);
    }

    @Transactional
    public void acceptFriendRequest(UUID friendshipId, User acceptor) {
        accept(requireReceivedRequest(friendshipId, acceptor), acceptor);
    }

    @Transactional
    public void rejectFriendRequest(UUID friendshipId, User user) {
        delete(requireReceivedRequest(friendshipId, user));
    }

    @Transactional
    public void cancelFriendRequest(UUID friendshipId, User user) {
        Friendship request = requirePending(friendshipId, user);
        if (!isFrom(request, user.getId())) {
            throw requestNotFound();
        }
        delete(request);
    }

    @Transactional(readOnly = true)
    public List<PendingRequestDTO> getPendingRequests(User user) {
        return friendshipRepository.findReceivedRequests(user.getId()).stream().map(f -> {
            UserDTO sender = userService.getUserProfile(f.getActionUser());
            return new PendingRequestDTO(f.getId(), sender.username(), sender.profileImageUrl());
        }).toList();
    }

    @Transactional(readOnly = true)
    public List<SentRequestDTO> getSentRequests(User user) {
        return friendshipRepository.findSentRequests(user.getId()).stream()
                .map(f -> new SentRequestDTO(f.getId(), userService.getUserProfile(other(f, user))))
                .toList();
    }

    // --- Blockieren ---

    @Transactional
    public void block(User user, UUID targetId) {
        if (user.getId().equals(targetId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "You cannot block yourself.");
        }
        if (!userRepository.existsById(targetId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found.");
        }
        friendshipRepository.findBetween(user.getId(), targetId).ifPresent(this::delete);
        userBlockRepository.block(user.getId(), targetId);
    }

    @Transactional
    public void unblock(User user, UUID targetId) {
        userBlockRepository.unblock(user.getId(), targetId);
    }

    public List<UserDTO> getBlocked(User user) {
        return toDTOs(userBlockRepository.findBlockedBy(user.getId()));
    }

    // --- Standort ---

    public boolean isLocationSharing(User user) {
        return userRepository.isLocationSharing(user.getId());
    }

    @Transactional
    public void setLocationSharing(User user, boolean enabled) {
        userRepository.setLocationSharing(user.getId(), enabled);
    }

    /** Alle Orte (Google und Iris Spots), an denen gerade Freunde sind. */
    @Transactional(readOnly = true)
    public List<FriendAtSpotDTO> getFriendsAtSpots(User currentUser) {
        Map<UUID, User> friends = friendshipRepository.findFriends(currentUser.getId()).stream()
                .filter(FriendshipService::hasVisibleLocation)
                .collect(toMap(User::getId, Function.identity()));
        if (friends.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = List.copyOf(friends.keySet());
        Map<Long, List<UUID>> atGoogle = googlePlaceRepository.findUsersAtPlaces(ids).stream()
                .collect(groupingBy(UserAtGooglePlace::getPlaceId, mapping(UserAtGooglePlace::getUserId, toList())));
        Map<UUID, List<UUID>> atSpots = customPlaceRepository.findUsersAtSpots(ids).stream()
                .collect(groupingBy(UserAtSpot::getPlaceId, mapping(UserAtSpot::getUserId, toList())));

        List<FriendAtSpotDTO> result = new ArrayList<>();
        for (GalleryFeedItemDTO item : galleryFeedService.toGoogleItems(googlePlaceRepository.findAllById(atGoogle.keySet()))) {
            result.add(friendsAt(item, atGoogle.get(item.googlePlaceId()), friends));
        }
        for (GalleryFeedItemDTO item : galleryFeedService.toSpotItems(customPlaceRepository.findWithOwnerByIdIn(atSpots.keySet()))) {
            result.add(friendsAt(item, atSpots.get(item.customPlaceId()), friends));
        }
        result.sort(Comparator.comparing(dto -> dto.spotInfo().name()));
        return result;
    }

    @Transactional(readOnly = true)
    public List<UserDTO> getFriendsAtPlace(User currentUser, Long googlePlaceId, UUID customPlaceId) {
        if ((googlePlaceId == null) == (customPlaceId == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Exactly one of googlePlaceId and customPlaceId is required.");
        }
        if (googlePlaceId != null) {
            GooglePlace place = googlePlaceRepository.findById(googlePlaceId).orElseThrow(FriendshipService::placeNotFound);
            int radius = place.getRadiusMeters() == null ? 100 : place.getRadiusMeters();
            return getFriendsWithin(currentUser, place.getLocation(), radius + SpotAccessService.USER_RADIUS_METERS);
        }
        CustomPlace place = customPlaceRepository.findById(customPlaceId).orElseThrow(FriendshipService::placeNotFound);
        return getFriendsWithin(currentUser, place.getLocation(), place.getRadiusMeters() + SpotAccessService.USER_RADIUS_METERS);
    }

    public List<UserDTO> getNearbyFriends(User currentUser, Point location) {
        return getFriendsWithin(currentUser, location, NEARBY_METERS);
    }

    /** Bittet die Handys aller Freunde, ihren Standort zu melden. */
    public void requestFriendLocationRefresh(User currentUser) {
        requireToken(currentUser);
        rateLimiter.check("refresh:" + currentUser.getId(), LOCATION_REFRESHES_PER_MINUTE);
        List<String> tokens = friendshipRepository.findFriends(currentUser.getId()).stream()
                .filter(User::isLocationSharing)
                .map(User::getFcmToken)
                .filter(token -> token != null && !token.isBlank())
                .toList();
        if (!tokens.isEmpty()) {
            fcmService.sendLocationRefreshRequest(tokens, currentUser.getId());
        }
    }

    /** Antwort darauf: leitet den eigenen Standort an einen Freund weiter. */
    @Transactional(readOnly = true)
    public void reportLocation(User sender, LocationReportDTO report) {
        User target = requireFriend(sender, report.targetUserId());
        if (!isLocationSharing(sender)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Location sharing is off.");
        }
        requireToken(target);
        fcmService.sendLocationRefreshResponse(target.getFcmToken(), sender, report.latitude(), report.longitude(),
                userService.getUserProfile(sender).profileImageUrl());
    }

    @Transactional
    public void pingFriend(User sender, UUID targetUserId) {
        Friendship friendship = requireFriendship(sender, targetUserId, HttpStatus.FORBIDDEN);
        User target = other(friendship, sender);
        requireToken(target);
        rateLimiter.check("ping:" + sender.getId() + ":" + targetUserId, PINGS_PER_MINUTE_AND_FRIEND);

        fcmService.sendPingNotification(target.getFcmToken(), sender, userService.getUserProfile(sender).profileImageUrl());
        friendshipRepository.addInteraction(friendship.getId(), OffsetDateTime.now());
    }

    // --- Helfer ---

    private List<UserDTO> getFriendsWithin(User currentUser, Point location, double meters) {
        List<UUID> friendIds = List.copyOf(friendshipRepository.findFriendIds(currentUser.getId()));
        if (friendIds.isEmpty()) {
            return List.of();
        }
        return toDTOs(userRepository.findFriendsByIdsAndLocation(friendIds, location, meters).stream()
                .filter(FriendshipService::hasVisibleLocation).toList());
    }

    private static boolean hasVisibleLocation(User user) {
        return user.isLocationSharing()
                && user.getLastLocation() != null
                && user.getLastLocationUpdatedAt() != null
                && user.getLastLocationUpdatedAt().isAfter(OffsetDateTime.now().minusMinutes(LOCATION_MAX_AGE_MINUTES));
    }

    private FriendAtSpotDTO friendsAt(GalleryFeedItemDTO place, List<UUID> userIds, Map<UUID, User> friends) {
        return new FriendAtSpotDTO(place, toDTOs(userIds.stream().map(friends::get).toList()));
    }

    /** Im Gegensatz zu delete() kein Fehler, wenn ein gleichzeitiger Request schneller war. */
    private void delete(Friendship friendship) {
        friendshipRepository.deleteAllByIdInBatch(List.of(friendship.getId()));
    }

    private List<UserDTO> toDTOs(List<User> users) {
        return users.stream().map(userService::getUserProfile).toList();
    }

    private FriendRequestResultDTO accept(Friendship request, User acceptor) {
        User sender = request.getActionUser();
        request.setStatus(FriendshipStatus.ACCEPTED);
        request.setActionUser(acceptor); // letzter Akteur
        friendshipRepository.save(request);
        fcmService.sendFriendNotification(sender.getFcmToken(), "FRIEND_ACCEPTED", acceptor);
        return new FriendRequestResultDTO(request.getId(), FriendshipStatus.ACCEPTED);
    }

    private Friendship requireReceivedRequest(UUID friendshipId, User user) {
        Friendship request = requirePending(friendshipId, user);
        if (isFrom(request, user.getId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This is your own request.");
        }
        return request;
    }

    /** Fremde Anfragen werden wie nicht vorhandene behandelt. */
    private Friendship requirePending(UUID friendshipId, User user) {
        return friendshipRepository.findById(friendshipId)
                .filter(f -> f.getStatus() == FriendshipStatus.PENDING)
                .filter(f -> f.getUserOne().getId().equals(user.getId()) || f.getUserTwo().getId().equals(user.getId()))
                .orElseThrow(FriendshipService::requestNotFound);
    }

    private Friendship requireFriendship(User user, UUID friendId, HttpStatus otherwise) {
        return friendshipRepository.findBetween(user.getId(), friendId)
                .filter(f -> f.getStatus() == FriendshipStatus.ACCEPTED)
                .orElseThrow(() -> new ResponseStatusException(otherwise, "You are not friends."));
    }

    private User requireFriend(User user, UUID friendId) {
        return other(requireFriendship(user, friendId, HttpStatus.FORBIDDEN), user);
    }

    private static void requireToken(User user) {
        if (user.getFcmToken() == null || user.getFcmToken().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "User is not reachable by push.");
        }
    }

    private static User other(Friendship f, User me) {
        return f.getUserOne().getId().equals(me.getId()) ? f.getUserTwo() : f.getUserOne();
    }

    private static boolean isFrom(Friendship f, UUID userId) {
        return f.getActionUser().getId().equals(userId);
    }

    private static ResponseStatusException alreadyExists() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "A friendship or pending request already exists.");
    }

    private static ResponseStatusException requestNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Friend request not found.");
    }

    private static ResponseStatusException placeNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Place not found.");
    }
}
