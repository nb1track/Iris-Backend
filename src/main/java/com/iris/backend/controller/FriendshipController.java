package com.iris.backend.controller;

import com.iris.backend.dto.*;
import com.iris.backend.model.User;
import com.iris.backend.service.FriendshipService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/friends")
public class FriendshipController {

    private final FriendshipService friendshipService;
    private final GeometryFactory geometryFactory;

    public FriendshipController(FriendshipService friendshipService, GeometryFactory geometryFactory) {
        this.friendshipService = friendshipService;
        this.geometryFactory = geometryFactory;
    }

    // --- Freundesliste ---

    @GetMapping
    public List<UserDTO> getFriends(@AuthenticationPrincipal User user) {
        return friendshipService.getFriends(user);
    }

    /** Für den Teilen-Screen; gleiche Reihenfolge wie die Freundesliste. */
    @GetMapping("/share-list")
    public List<UserDTO> getFriendsForShareScreen(@AuthenticationPrincipal User user) {
        return friendshipService.getFriends(user);
    }

    @DeleteMapping("/{friendId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeFriend(@AuthenticationPrincipal User user, @PathVariable UUID friendId) {
        friendshipService.removeFriend(user, friendId);
    }

    // --- Anfragen ---

    /** status in der Antwort: PENDING, oder ACCEPTED, wenn der andere schon angefragt hatte. */
    @PostMapping("/request")
    public FriendRequestResultDTO sendFriendRequest(@AuthenticationPrincipal User user, @RequestBody @Valid FriendRequestDTO request) {
        return friendshipService.sendFriendRequest(user, request.addresseeId());
    }

    @PostMapping("/accept")
    public void acceptFriendRequest(@AuthenticationPrincipal User user, @RequestBody @Valid FriendshipActionDTO request) {
        friendshipService.acceptFriendRequest(request.friendshipId(), user);
    }

    @PostMapping("/reject")
    public void rejectFriendRequest(@AuthenticationPrincipal User user, @RequestBody @Valid FriendshipActionDTO request) {
        friendshipService.rejectFriendRequest(request.friendshipId(), user);
    }

    @GetMapping("/requests/pending")
    public List<PendingRequestDTO> getPendingRequests(@AuthenticationPrincipal User user) {
        return friendshipService.getPendingRequests(user);
    }

    @GetMapping("/requests/sent")
    public List<SentRequestDTO> getSentRequests(@AuthenticationPrincipal User user) {
        return friendshipService.getSentRequests(user);
    }

    /** Eigene Anfrage zurückziehen. */
    @DeleteMapping("/requests/{friendshipId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelFriendRequest(@AuthenticationPrincipal User user, @PathVariable UUID friendshipId) {
        friendshipService.cancelFriendRequest(friendshipId, user);
    }

    // --- Blockieren ---

    @GetMapping("/blocks")
    public List<UserDTO> getBlocked(@AuthenticationPrincipal User user) {
        return friendshipService.getBlocked(user);
    }

    @PutMapping("/blocks/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void block(@AuthenticationPrincipal User user, @PathVariable UUID userId) {
        friendshipService.block(user, userId);
    }

    @DeleteMapping("/blocks/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unblock(@AuthenticationPrincipal User user, @PathVariable UUID userId) {
        friendshipService.unblock(user, userId);
    }

    // --- Standort ---

    @GetMapping("/location-sharing")
    public LocationSharingDTO getLocationSharing(@AuthenticationPrincipal User user) {
        return new LocationSharingDTO(friendshipService.isLocationSharing(user));
    }

    @PutMapping("/location-sharing")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setLocationSharing(@AuthenticationPrincipal User user, @RequestBody @Valid LocationSharingDTO request) {
        friendshipService.setLocationSharing(user, request.enabled());
    }

    /** Alle Orte, an denen gerade Freunde sind. */
    @GetMapping("/at-spots")
    public List<FriendAtSpotDTO> getFriendsAtSpots(@AuthenticationPrincipal User user) {
        return friendshipService.getFriendsAtSpots(user);
    }

    /** Freunde an einem bestimmten Ort; genau eine der beiden IDs angeben. */
    @GetMapping("/at-place")
    public List<UserDTO> getFriendsAtPlace(@AuthenticationPrincipal User user,
                                           @RequestParam(required = false) Long googlePlaceId,
                                           @RequestParam(required = false) UUID customPlaceId) {
        return friendshipService.getFriendsAtPlace(user, googlePlaceId, customPlaceId);
    }

    @GetMapping("/nearby")
    public List<UserDTO> getNearbyFriends(@AuthenticationPrincipal User user,
                                          @RequestParam @DecimalMin("-90") @DecimalMax("90") double latitude,
                                          @RequestParam @DecimalMin("-180") @DecimalMax("180") double longitude) {
        return friendshipService.getNearbyFriends(user, geometryFactory.createPoint(new Coordinate(longitude, latitude)));
    }

    /** Schickt allen Freunden die stille Push-Nachricht REQUEST_LOCATION mit meiner requesterId. */
    @PostMapping("/refresh-locations")
    public void refreshFriendLocations(@AuthenticationPrincipal User user) {
        friendshipService.requestFriendLocationRefresh(user);
    }

    /** Antwort der App auf REQUEST_LOCATION. */
    @PostMapping("/report-location")
    public void reportLocation(@AuthenticationPrincipal User user, @RequestBody @Valid LocationReportDTO report) {
        friendshipService.reportLocation(user, report);
    }

    @PostMapping("/ping")
    public void pingFriend(@AuthenticationPrincipal User user, @RequestBody @Valid PingRequestDTO request) {
        friendshipService.pingFriend(user, request.targetUserId());
    }
}
